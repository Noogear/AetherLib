package com.aether.advancement;

import com.aether.action.ActionResult;
import com.aether.action.ConditionExpr;
import com.aether.action.EvalContext;
import com.aether.action.ReactionPlan;
import com.aether.action.ReactionSpec;
import com.aether.advancement.config.AdvancementPack;
import com.aether.advancement.config.DeclarativeAdvancementLoader;
import com.aether.action.delivery.DeliveryResult;
import com.aether.advancement.event.AdvancementCompleteEvent;
import com.aether.advancement.event.AdvancementFirstClearEvent;
import com.aether.advancement.event.AdvancementProgressEvent;
import com.aether.advancement.event.AdvancementResetEvent;
import com.aether.advancement.event.AdvancementRewardClaimEvent;
import com.aether.advancement.event.AdvancementTabCompleteEvent;
import com.aether.advancement.layout.TreeLayoutEngine.Position;
import com.aether.advancement.model.AdvancementNodeDef;
import com.aether.advancement.model.AdvancementNodeDef.ClaimMode;
import com.aether.advancement.model.AdvancementNodeDef.ClaimPolicy;
import com.aether.objective.ObjectiveGroup;
import com.aether.advancement.model.AdvancementNodeDef.RewardScope;
import com.aether.advancement.model.AdvancementNodeDef.SoloPolicy;
import com.aether.advancement.model.AdvancementNodeDef.Visibility;
import com.aether.advancement.model.AdvancementTabDef;
import com.aether.advancement.model.FirstClearRecord;
import com.aether.advancement.model.MemberLeavePolicy;
import com.aether.advancement.model.ResetOptions;
import com.aether.advancement.model.TeamDisbandPolicy;
import com.aether.objective.InteractiveTriggerChannel;
import com.aether.objective.ObjectiveMode;
import com.aether.objective.ObjectiveSpec;
import com.aether.objective.PapiObjective;
import com.aether.objective.SampleResult;
import com.aether.objective.SubmitOutcome;
import com.aether.advancement.scope.TeamAdvancementPolicy;
import com.aether.advancement.storage.AdvancementStorage.Owner;
import com.aether.advancement.storage.SqlAdvancementStorage;
import com.aether.database.AetherDatabase;
import com.aether.database.DatabaseConfig;
import com.aether.economy.ledger.AccountId;
import com.aether.economy.ledger.CurrencyId;
import com.aether.economy.ledger.CurrencyRegistry;
import com.aether.economy.ledger.CurrencySpec;
import com.aether.economy.ledger.EconomyLedgerService;
import com.aether.economy.ledger.LedgerLeg;
import com.aether.economy.ledger.MultiLegTransfer;
import com.aether.economy.ledger.TransferReceipt;
import com.aether.packet.advancement.AdvancementFrame;
import com.aether.runtime.hub.AetherServiceHub;
import com.aether.trigger.action.TriggerActionLibrary;
import com.aether.trigger.builtin.RepetitiveChannel;
import com.aether.trigger.bus.TriggerBus;
import com.aether.trigger.bus.TriggerSignal;
import com.aether.trigger.filter.AntiAbusePolicy;
import com.aether.trigger.scope.ScopeProvider;
import com.aether.trigger.scope.ScopeRegistry;
import com.aether.trigger.scope.ScopeType;
import com.aether.trigger.variable.VariableRegistry;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.ServicesManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.helpers.NOPLogger;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class AdvancementEngineFeaturesTest {

    private record Harness(
            Plugin plugin,
            AetherDatabase db,
            SqlAdvancementStorage storage,
            TriggerBus bus,
            ScopeRegistry scopes,
            TriggerActionLibrary actions,
            AdvancementEngine engine,
            AtomicLong playerCoins
    ) implements AutoCloseable {
        @Override
        public void close() throws Exception {
            engine.close();
            bus.close();
            db.close();
            AetherServiceHub.closePluginScope(plugin);
        }
    }

    private static Harness createHarness(Path dir) throws Exception {
        var playerCoins = new AtomicLong(500_00L); // 500.00 coins (scale=2)
        var coinsId = new CurrencyId(0, "coins");
        var coinsSpec = new CurrencySpec(coinsId, "Coins", "$", 2, 0, Long.MAX_VALUE, true, true, 0, true, "");
        var currencyRegistry = new CurrencyRegistry(List.of(coinsSpec));
        var ledger = (EconomyLedgerService) Proxy.newProxyInstance(
                EconomyLedgerService.class.getClassLoader(), new Class<?>[]{EconomyLedgerService.class},
                (_, method, args) -> switch (method.getName()) {
                    case "currencies" -> currencyRegistry;
                    case "balanceMinor" -> playerCoins.get();
                    case "executeAtomic" -> {
                        MultiLegTransfer tx = (MultiLegTransfer) args[0];
                        for (LedgerLeg leg : tx.legs()) {
                            if (leg.account().type() == com.aether.economy.ledger.AccountType.PLAYER) {
                                long next = playerCoins.get() + leg.deltaMinor();
                                if (next < 0) yield TransferReceipt.rejected(tx.txId(),
                                        com.aether.economy.ledger.EconomyError.INSUFFICIENT_FUNDS);
                                playerCoins.set(next);
                            }
                        }
                        yield TransferReceipt.ok(tx.txId(), new long[]{playerCoins.get()});
                    }
                    default -> null;
                });
        var services = (ServicesManager) Proxy.newProxyInstance(
                ServicesManager.class.getClassLoader(), new Class<?>[]{ServicesManager.class},
                (_, method, args) -> "load".equals(method.getName()) && args[0] == EconomyLedgerService.class ? ledger : null);
        var server = (Server) Proxy.newProxyInstance(
                Server.class.getClassLoader(), new Class<?>[]{Server.class},
                (_, method, _) -> "getServicesManager".equals(method.getName()) ? services : null);
        var plugin = (Plugin) Proxy.newProxyInstance(
                Plugin.class.getClassLoader(), new Class<?>[]{Plugin.class},
                (_, method, _) -> switch (method.getName()) {
                    case "getName" -> "TestEngineHost";
                    case "getSLF4JLogger" -> NOPLogger.NOP_LOGGER;
                    case "getServer" -> server;
                    case "isEnabled" -> true;
                    case "hashCode" -> 777;
                    case "equals" -> false;
                    default -> null;
                });

        var db = AetherDatabase.builder(dir, DatabaseConfig.sqlite("engine.db", "")).build();
        db.initialize();
        var storage = new SqlAdvancementStorage(db);
        var hub = AetherServiceHub.forPlugin(plugin);
        var bus = new TriggerBus(hub, plugin);
        var scopes = new ScopeRegistry();
        var variables = new VariableRegistry();
        var actions = new TriggerActionLibrary(plugin, bus, scopes, () -> null, variables);
        bus.contextBridge(actions.contextBridge());
        var reg = bus.registrar(plugin);
        reg.declare("vanilla:block_break");
        reg.declare("vanilla:entity_kill");
        reg.declare("sky:island_level");
        reg.declare("sky:has_island");
        reg.declare(RepetitiveChannel.PLAYER);
        var engine = new AdvancementEngine(plugin, storage, null, bus, scopes, actions, null);
        return new Harness(plugin, db, storage, bus, scopes, actions, engine, playerCoins);
    }

    private static Player playerProxy(UUID id, String name, AtomicInteger expPoints, AtomicInteger levels) {
        return playerProxy(id, name, expPoints, levels, null);
    }

    private static Player playerProxy(UUID id, String name, AtomicInteger expPoints, AtomicInteger levels,
                                      @org.jetbrains.annotations.Nullable Location location) {
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (_, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "getName" -> name;
                    case "isOnline" -> true;
                    case "hasPermission" -> true;
                    case "getLocation" -> location;
                    case "calculateTotalExperiencePoints" -> expPoints.get();
                    case "setExperienceLevelAndProgress" -> {
                        expPoints.set((int) args[0]);
                        yield null;
                    }
                    case "getLevel" -> levels.get();
                    case "setLevel" -> {
                        levels.set((int) args[0]);
                        yield null;
                    }
                    case "hashCode" -> id.hashCode();
                    case "equals" -> args[0] instanceof Player p && p.getUniqueId().equals(id);
                    default -> null;
                });
    }

    @Test
    void statefulValueContinuousProgressStatefulBoolZeroGuardAndPapiRepetitiveDemand(@TempDir Path dir) throws Exception {
        try (var h = createHarness(dir)) {
            var playerId = UUID.randomUUID();
            var player = playerProxy(playerId, "Alice", new AtomicInteger(0), new AtomicInteger(0));
            var tab = new AdvancementTabDef("t:main", "t", "Main", "book", "stone", 0, false,
                    ScopeType.PLAYER, Visibility.ALWAYS, new Position(1, 1), "", true, "",
                    ConditionExpr.ALWAYS_TRUE, ReactionPlan.EMPTY);
            var levelNode = new AdvancementNodeDef("t:level", "t", "t:main", Set.of(), List.of(), "Level", "", "book",
                    AdvancementFrame.TASK, Visibility.ALWAYS, false, "", null, 10, ScopeType.PLAYER,
                    SoloPolicy.LOCKED, RewardScope.PER_PLAYER, ClaimMode.AUTO, "claim_box",
                    ClaimPolicy.ANY_MEMBER, false, false,
                    List.of(new ObjectiveSpec("sky:island_level", ConditionExpr.ALWAYS_TRUE, 100,
                            ObjectiveMode.STATEFUL_VALUE, Map.of("value-var", "level"), AntiAbusePolicy.DEFAULT)),
                    ReactionPlan.EMPTY, ReactionPlan.EMPTY);
            var boolNode = new AdvancementNodeDef("t:has_island", "t", "t:main", Set.of(), List.of(), "HasIsland", "", "book",
                    AdvancementFrame.TASK, Visibility.ALWAYS, false, "", null, 5, ScopeType.PLAYER,
                    SoloPolicy.LOCKED, RewardScope.PER_PLAYER, ClaimMode.AUTO, "claim_box",
                    ClaimPolicy.ANY_MEMBER, false, false,
                    List.of(new ObjectiveSpec("sky:has_island", ConditionExpr.ALWAYS_TRUE, 1,
                            ObjectiveMode.STATEFUL_BOOL, Map.of(), AntiAbusePolicy.DEFAULT)),
                    ReactionPlan.EMPTY, ReactionPlan.EMPTY);
            var papiNode = new AdvancementNodeDef("t:papi_node", "t", "t:main", Set.of(), List.of(), "Papi", "", "book",
                    AdvancementFrame.TASK, Visibility.ALWAYS, false, "", null, 5, ScopeType.PLAYER,
                    SoloPolicy.LOCKED, RewardScope.PER_PLAYER, ClaimMode.AUTO, "claim_box",
                    ClaimPolicy.ANY_MEMBER, false, false,
                    List.of(new ObjectiveSpec(PapiObjective.ID, ConditionExpr.ALWAYS_TRUE, 50,
                            ObjectiveMode.STATEFUL_VALUE, Map.of("placeholder", "%test_val%"), AntiAbusePolicy.DEFAULT)),
                    ReactionPlan.EMPTY, ReactionPlan.EMPTY);

            // Idle: demand on repetitive:player must be 0
            assertEquals(0, h.bus().demand(RepetitiveChannel.PLAYER));

            var handle = h.engine().registerPack(h.plugin(), "main",
                    new AdvancementPack(List.of(tab), List.of(levelNode, boolNode, papiNode), List.of()),
                    DeclarativeAdvancementLoader.Settings.DEFAULT);
            // Active builtin:papi objective raises demand on repetitive:player
            assertTrue(h.bus().demand(RepetitiveChannel.PLAYER) > 0);

            // Disabling the builtin:papi node via override drops demand back to 0!
            h.engine().setEnabledOverride("t:papi_node", false);
            assertEquals(0, h.bus().demand(RepetitiveChannel.PLAYER));
            h.engine().setEnabledOverride("t:papi_node", null);
            assertTrue(h.bus().demand(RepetitiveChannel.PLAYER) > 0);

            // STATEFUL_BOOL sampler returning 0 MUST NOT complete objective!
            var hasIsland = new AtomicBoolean(false);
            var islandLevel = new AtomicInteger(42);
            h.engine().objectives().registerStateful(h.plugin(), "sky:has_island",
                    (_, _) -> new SampleResult(hasIsland.get() ? 1.0 : 0.0, Map.of()));
            h.engine().objectives().registerStateful(h.plugin(), "sky:island_level",
                    (_, _) -> new SampleResult(islandLevel.get(), Map.of("level", Integer.toString(islandLevel.get()))));

            h.engine().scan(player);
            assertFalse(h.engine().done(playerId, "t:has_island"));
            assertEquals(42.0, h.engine().view(playerId, "t:level").current());
            assertFalse(h.engine().done(playerId, "t:level"));

            // Also verify direct signal with amount=0 does NOT complete STATEFUL_BOOL
            h.bus().publish("sky:has_island", player, Map.of(), 0.0);
            assertFalse(h.engine().done(playerId, "t:has_island"));

            // Now satisfy both
            hasIsland.set(true);
            islandLevel.set(100);
            h.engine().scan(player);
            assertTrue(h.engine().done(playerId, "t:has_island"));
            assertTrue(h.engine().done(playerId, "t:level"));
            assertEquals(100.0, h.engine().view(playerId, "t:level").current());

            handle.close();
            assertEquals(0, h.bus().demand(RepetitiveChannel.PLAYER));
        }
    }

    @Test
    void atomicSubmitOnDenyMinParentsObjectiveModesAndEnabledOverrides(@TempDir Path dir) throws Exception {
        try (var h = createHarness(dir)) {
            var playerId = UUID.randomUUID();
            var exp = new AtomicInteger(100);
            var scannedBlockType = new java.util.concurrent.atomic.AtomicReference<>(Material.STONE);
            World mockWorld = (World) Proxy.newProxyInstance(World.class.getClassLoader(), new Class<?>[]{World.class},
                    (w, method, args) -> switch (method.getName()) {
                        case "getName" -> "world";
                        case "getMinHeight" -> 0;
                        case "getMaxHeight" -> 16;
                        case "isChunkLoaded" -> true;
                        case "getBlockAt" -> {
                            int bx = (int) args[0];
                            int by = (int) args[1];
                            int bz = (int) args[2];
                            Material mat = (bx == 2 && by == 4 && bz == 2) ? scannedBlockType.get() : Material.AIR;
                            yield (Block) Proxy.newProxyInstance(Block.class.getClassLoader(), new Class<?>[]{Block.class},
                                    (b, bm, _) -> switch (bm.getName()) {
                                        case "getType" -> mat;
                                        case "getX" -> bx;
                                        case "getY" -> by;
                                        case "getZ" -> bz;
                                        case "getWorld" -> w;
                                        case "equals" -> false;
                                        case "hashCode" -> bx * 31 + by * 17 + bz;
                                        default -> null;
                                    });
                        }
                        default -> null;
                    });
            var player = playerProxy(playerId, "Bob", exp, new AtomicInteger(5), new Location(mockWorld, 2, 4, 2));
            var denyCount = new AtomicInteger();
            h.actions().registry().register(com.aether.action.ActionType.custom(com.aether.action.ActionKeys.of("test", "count_deny"), _ -> _ -> {
                denyCount.incrementAndGet();
                return ActionResult.CONTINUE;
            }));

            var tab = new AdvancementTabDef("t:main", "t", "Main", "book", "stone", 0, false,
                    ScopeType.PLAYER, Visibility.ALWAYS, new Position(1, 1), "", true, "",
                    ConditionExpr.ALWAYS_TRUE, ReactionPlan.EMPTY);
            var p1 = simpleNode("t:p1", List.of(), 0, ObjectiveGroup.ALL, 1, true, ReactionPlan.EMPTY,
                    List.of(new ObjectiveSpec("vanilla:block_break", ConditionExpr.ALWAYS_TRUE, 1,
                            ObjectiveMode.INCREMENTAL, Map.of(), AntiAbusePolicy.DEFAULT)));
            var p2 = simpleNode("t:p2", List.of(), 0, ObjectiveGroup.ALL, 1, true, ReactionPlan.EMPTY,
                    List.of(new ObjectiveSpec("vanilla:block_break", ConditionExpr.ALWAYS_TRUE, 1,
                            ObjectiveMode.INCREMENTAL, Map.of(), AntiAbusePolicy.DEFAULT)));
            // Requires min-parents=1 (out of 2) and objective-mode=ANY (1 of 2 objectives)
            var childAny = simpleNode("t:child_any", List.of("t:p1", "t:p2"), 1, ObjectiveGroup.ANY, 1, true, ReactionPlan.EMPTY,
                    List.of(
                            new ObjectiveSpec("vanilla:block_break", ConditionExpr.ALWAYS_TRUE, 5,
                                    ObjectiveMode.INCREMENTAL, Map.of(), AntiAbusePolicy.DEFAULT),
                            new ObjectiveSpec("vanilla:entity_kill", ConditionExpr.ALWAYS_TRUE, 1,
                                    ObjectiveMode.INCREMENTAL, Map.of(), AntiAbusePolicy.DEFAULT)
                    ));
            // Atomic submit combining currency + exp + real nearby_scan
            var atomicNode = new AdvancementNodeDef("t:atomic", "t", "t:main", Set.of(), List.of(), "t:atomic", "", "book",
                    AdvancementFrame.TASK, Visibility.ALWAYS, false, "", null, 10, ScopeType.PLAYER,
                    SoloPolicy.LOCKED, RewardScope.PER_PLAYER, ClaimMode.AUTO, "claim_box",
                    ClaimPolicy.ANY_MEMBER, false, false,
                    List.of(
                            new ObjectiveSpec(InteractiveTriggerChannel.SUBMIT_CURRENCY, ConditionExpr.ALWAYS_TRUE, 100.0,
                                    ObjectiveMode.INCREMENTAL, Map.of("currency", "coins", "amount", 100.0), AntiAbusePolicy.DEFAULT),
                            new ObjectiveSpec(InteractiveTriggerChannel.SUBMIT_EXP, ConditionExpr.ALWAYS_TRUE, 40.0,
                                    ObjectiveMode.INCREMENTAL, Map.of("amount", 40), AntiAbusePolicy.DEFAULT),
                            new ObjectiveSpec(InteractiveTriggerChannel.NEARBY_SCAN, ConditionExpr.ALWAYS_TRUE, 1.0,
                                    ObjectiveMode.INCREMENTAL, Map.of("radius", 2, "blocks", Map.of("minecraft:diamond_block", 1)), AntiAbusePolicy.DEFAULT)
                    ), ReactionPlan.EMPTY, ReactionPlan.EMPTY, Map.of(),
                    new AdvancementNodeDef.Rules(true, 0, ObjectiveGroup.ALL, 1, ConditionExpr.ALWAYS_TRUE,
                            ReactionPlan.EMPTY, ReactionPlan.EMPTY, ReactionPlan.EMPTY,
                            h.actions().registry().compilePlan(ReactionSpec.parseObject(List.of("count_deny: 1"))),
                            MemberLeavePolicy.KEEP, TeamDisbandPolicy.RESET, false, 0.0, 0.0, true));
            // Disabled by default in YAML, toggled on via override later
            var disabledNode = simpleNode("t:off", List.of(), 0, ObjectiveGroup.ALL, 1, false, ReactionPlan.EMPTY,
                    List.of(new ObjectiveSpec("vanilla:entity_kill", ConditionExpr.ALWAYS_TRUE, 1,
                            ObjectiveMode.INCREMENTAL, Map.of(), AntiAbusePolicy.DEFAULT)));
            // objective-mode=MIN (2 of 3 objectives required)
            var minNode = simpleNode("t:min2", List.of(), 0, ObjectiveGroup.MIN, 2, true, ReactionPlan.EMPTY,
                    List.of(
                            new ObjectiveSpec(InteractiveTriggerChannel.CHECKMARK, ConditionExpr.ALWAYS_TRUE, 1,
                                    ObjectiveMode.INCREMENTAL, Map.of(), AntiAbusePolicy.DEFAULT),
                            new ObjectiveSpec(InteractiveTriggerChannel.CHECKMARK, ConditionExpr.ALWAYS_TRUE, 1,
                                    ObjectiveMode.INCREMENTAL, Map.of(), AntiAbusePolicy.DEFAULT),
                            new ObjectiveSpec(InteractiveTriggerChannel.CHECKMARK, ConditionExpr.ALWAYS_TRUE, 1,
                                    ObjectiveMode.INCREMENTAL, Map.of(), AntiAbusePolicy.DEFAULT)
                    ));

            h.engine().registerPack(h.plugin(), "main",
                    new AdvancementPack(List.of(tab), List.of(p1, p2, childAny, atomicNode, disabledNode, minNode), List.of()),
                    DeclarativeAdvancementLoader.Settings.DEFAULT);

            // Verify objective-mode=MIN (2 of 3) via unified submit(player, nodeId, index)
            var minFirst = h.engine().submit(player, "t:min2", 0);
            assertTrue(minFirst.success());
            assertTrue(minFirst.progressed());
            assertEquals(SubmitOutcome.REASON_PROGRESSED, minFirst.reason());
            assertFalse(h.engine().done(playerId, "t:min2"));
            var minSecond = h.engine().submit(player, "t:min2", 2);
            assertTrue(minSecond.success());
            assertEquals(SubmitOutcome.REASON_OK, minSecond.reason());
            assertTrue(h.engine().done(playerId, "t:min2"));

            // Atomic submit fails when nearby_scan fails -> ZERO currency & ZERO exp deducted + on-deny runs!
            var atomicFail = h.engine().submit(player, "t:atomic");
            assertFalse(atomicFail.success());
            assertEquals(SubmitOutcome.REASON_INSUFFICIENT, atomicFail.reason());
            assertEquals(500_00L, h.playerCoins().get());
            assertEquals(100, exp.get());
            assertEquals(1, denyCount.get());
            assertFalse(h.engine().done(playerId, "t:atomic"));

            // Now place diamond_block -> ALL deducted atomically & completed via unified submit!
            scannedBlockType.set(Material.DIAMOND_BLOCK);
            var atomicOk = h.engine().submit(player, "t:atomic");
            assertTrue(atomicOk.success());
            assertEquals(SubmitOutcome.REASON_OK, atomicOk.reason());
            assertEquals(400_00L, h.playerCoins().get());
            assertEquals(60, exp.get());
            assertTrue(h.engine().done(playerId, "t:atomic"));

            // Disabled node ignores signals until overridden enabled
            h.bus().publish("vanilla:entity_kill", player, Map.of(), 1.0);
            assertFalse(h.engine().done(playerId, "t:off"));
            h.engine().setEnabledOverride("t:off", true);
            h.bus().publish("vanilla:entity_kill", player, Map.of(), 1.0);
            assertTrue(h.engine().done(playerId, "t:off"));

            // min-parents=1: childAny stays locked until 1 parent completes, then objective-mode=ANY finishes on 1 kill!
            assertFalse(h.engine().done(playerId, "t:child_any"));
            h.engine().refresh(player, false);
            assertFalse(h.engine().isPlayerInterested(playerId, "vanilla:entity_kill"));
            assertTrue(h.engine().grant(playerId, "t:p1"));
            // Refresh updates PlayerInterestIndex (now interested in vanilla:entity_kill for childAny!)
            h.engine().refresh(player, false);
            assertTrue(h.engine().isPlayerInterested(playerId, "vanilla:entity_kill"));
            h.bus().publish("vanilla:entity_kill", player, Map.of(), 1.0);
            assertTrue(h.engine().done(playerId, "t:child_any"));

            // Once ALL vanilla:entity_kill nodes are done, PlayerInterestIndex stops firing callback for that player!
            h.engine().refresh(player, false);
            assertFalse(h.engine().isPlayerInterested(playerId, "vanilla:entity_kill"));
            assertFalse(h.engine().done(playerId, "t:p2"));
        }
    }

    @Test
    void teamPoliciesContributionsTabRewardScopeLeaveDisbandAndActionWords(@TempDir Path dir) throws Exception {
        try (var h = createHarness(dir)) {
            var leaderId = UUID.randomUUID();
            var memberId = UUID.randomUUID();
            var slackId = UUID.randomUUID();
            var offlineId = UUID.randomUUID();
            var islandId = UUID.randomUUID();
            var leader = playerProxy(leaderId, "Leader", new AtomicInteger(0), new AtomicInteger(0));
            var member = playerProxy(memberId, "Member", new AtomicInteger(0), new AtomicInteger(0));
            var slacker = playerProxy(slackId, "Slacker", new AtomicInteger(0), new AtomicInteger(0));

            var membership = new HashMap<UUID, Object>(Map.of(
                    leaderId, islandId, memberId, islandId, slackId, islandId));
            var onlineRatio = new AtomicReference<>(0.3);
            var canContribMember = new AtomicBoolean(false);
            var tabRewardRuns = new AtomicInteger();
            var nodeRewardRuns = new AtomicInteger();

            h.actions().registry().register(com.aether.action.ActionType.reward(com.aether.action.ActionKeys.of("test", "tab_reward"), _ -> _ -> {
                tabRewardRuns.incrementAndGet();
                return ActionResult.CONTINUE;
            }));
            h.actions().registry().register(com.aether.action.ActionType.reward(com.aether.action.ActionKeys.of("test", "node_reward"), _ -> _ -> {
                nodeRewardRuns.incrementAndGet();
                return ActionResult.CONTINUE;
            }));

            h.scopes().register(h.plugin(), new ScopeProvider() {
                @Override public ScopeType scopeType() { return ScopeType.ISLAND; }
                @Override public Object resolveScopeKey(UUID playerId) { return membership.get(playerId); }
                @Override public Collection<UUID> onlineMembers(Object scopeKey) {
                    return membership.entrySet().stream().filter(e -> e.getValue().equals(scopeKey)).map(Map.Entry::getKey).toList();
                }
                @Override public String displayName(Object scopeKey) { return "SkyIsland"; }
            });
            h.engine().teamPolicies().register(h.plugin(), new TeamAdvancementPolicy() {
                @Override public ScopeType scopeType() { return ScopeType.ISLAND; }
                @Override public boolean canClaimTeamReward(UUID playerId, Object scopeKey) {
                    return leaderId.equals(playerId) && islandId.equals(scopeKey);
                }
                @Override public long memberJoinedAtMs(Object scopeKey, UUID playerId) { return 100L; }
                @Override public boolean canContribute(UUID playerId, Object scopeKey) {
                    return !memberId.equals(playerId) || canContribMember.get();
                }
                @Override public double onlineRatio(Object scopeKey) { return onlineRatio.get(); }
            });

            var tab = new AdvancementTabDef("sky:tab", "sky", "SkyTab", "book", "stone", 0, false,
                    ScopeType.ISLAND, Visibility.ALWAYS, new Position(1, 1), "", true, "",
                    ConditionExpr.ALWAYS_TRUE,
                    h.actions().registry().compilePlan(ReactionSpec.parseObject(List.of("tab_reward: 1"))));

            var contribNode = new AdvancementNodeDef("sky:contrib", "sky", "sky:tab", Set.of(), List.of(),
                    "Contrib", "", "book", AdvancementFrame.TASK, Visibility.ALWAYS, false, "", null, 20,
                    ScopeType.ISLAND, SoloPolicy.LOCKED, RewardScope.PER_PLAYER, ClaimMode.CLAIM, "claim_box",
                    ClaimPolicy.CONTRIBUTED_MIN, false, true,
                    List.of(new ObjectiveSpec("vanilla:block_break", ConditionExpr.ALWAYS_TRUE, 10,
                            ObjectiveMode.INCREMENTAL, Map.of(), AntiAbusePolicy.DEFAULT)),
                    h.actions().registry().compilePlan(ReactionSpec.parseObject(List.of("node_reward: 1"))),
                    ReactionPlan.EMPTY, Map.of(),
                    new AdvancementNodeDef.Rules(true, 0, ObjectiveGroup.ALL, 1, ConditionExpr.ALWAYS_TRUE,
                            ReactionPlan.EMPTY, ReactionPlan.EMPTY, ReactionPlan.EMPTY, ReactionPlan.EMPTY,
                            MemberLeavePolicy.KEEP, TeamDisbandPolicy.KEEP, true, 4.0, 0.5, false));

            var leaveResetNode = new AdvancementNodeDef("sky:fragile", "sky", "sky:tab", Set.of(), List.of(),
                    "Fragile", "", "book", AdvancementFrame.TASK, Visibility.ALWAYS, false, "", null, 5,
                    ScopeType.ISLAND, SoloPolicy.LOCKED, RewardScope.PER_PLAYER, ClaimMode.CLAIM, "claim_box",
                    ClaimPolicy.ANY_MEMBER, false, false,
                    List.of(new ObjectiveSpec("vanilla:entity_kill", ConditionExpr.ALWAYS_TRUE, 5,
                            ObjectiveMode.INCREMENTAL, Map.of(), AntiAbusePolicy.DEFAULT)),
                    ReactionPlan.EMPTY, ReactionPlan.EMPTY, Map.of(),
                    new AdvancementNodeDef.Rules(true, 0, ObjectiveGroup.ALL, 1, ConditionExpr.ALWAYS_TRUE,
                            ReactionPlan.EMPTY, ReactionPlan.EMPTY, ReactionPlan.EMPTY, ReactionPlan.EMPTY,
                            MemberLeavePolicy.RESET_IF_INCOMPLETE, TeamDisbandPolicy.RESET, false, 0.0, 0.0, false));

            var playerNode = simpleNode("sky:solo", List.of(), 0, ObjectiveGroup.ALL, 1, true, ReactionPlan.EMPTY,
                    List.of(new ObjectiveSpec("vanilla:block_break", ConditionExpr.ALWAYS_TRUE, 50,
                            ObjectiveMode.INCREMENTAL, Map.of(), AntiAbusePolicy.DEFAULT)));
            var playerTab = new AdvancementTabDef("t:main", "t", "SoloTab", "book", "stone", 1, false,
                    ScopeType.PLAYER, Visibility.ALWAYS, new Position(1, 1), "", true, "",
                    ConditionExpr.ALWAYS_TRUE, ReactionPlan.EMPTY);

            h.engine().registerPack(h.plugin(), "sky",
                    new AdvancementPack(List.of(tab, playerTab), List.of(contribNode, leaveResetNode, playerNode), List.of()),
                    DeclarativeAdvancementLoader.Settings.DEFAULT);

            // minOnlineRatio=0.5 blocks contribution when onlineRatio=0.3
            h.bus().publish("vanilla:block_break", leader, Map.of(), 5.0);
            assertEquals(0.0, h.engine().view(leaderId, "sky:contrib").current());

            // Raise onlineRatio to 0.75; member is still blocked by canContribute=false
            onlineRatio.set(0.75);
            h.bus().publish("vanilla:block_break", member, Map.of(), 5.0);
            assertEquals(0.0, h.engine().view(memberId, "sky:contrib").current());

            // Leader contributes 6, then allow member to contribute 4 -> completes (10/10)
            h.bus().publish("vanilla:block_break", leader, Map.of(), 6.0);
            canContribMember.set(true);
            h.bus().publish("vanilla:block_break", member, Map.of(), 4.0);
            assertTrue(h.engine().done(leaderId, "sky:contrib"));
            var islandOwner = new Owner(ScopeType.ISLAND, islandId);
            assertEquals(6.0, h.storage().contribution(islandOwner, "sky:contrib", leaderId));
            assertEquals(4.0, h.storage().contribution(islandOwner, "sky:contrib", memberId));
            assertEquals(0.0, h.storage().contribution(islandOwner, "sky:contrib", slackId));

            // ClaimPolicy.CONTRIBUTED_MIN (min=4.0): slacker cannot claim, leader & member can!
            assertEquals(0, h.engine().claimNode(slacker, "sky:contrib").claimed());
            assertEquals(1, h.engine().claimNode(member, "sky:contrib").claimed());
            assertEquals(1, h.engine().claimNode(leader, "sky:contrib").claimed());
            assertEquals(2, nodeRewardRuns.get());

            // Complete sky:fragile too so sky:tab is 100% done; ISLAND tab reward requires TeamAdvancementPolicy (leader only!)
            assertTrue(h.engine().grant(leaderId, "sky:fragile"));
            assertEquals(0, h.engine().claimNode(member, "sky:fragile").claimed());
            assertEquals(0, tabRewardRuns.get());
            assertEquals(1, h.engine().claimNode(leader, "sky:fragile").claimed());
            assertEquals(1, tabRewardRuns.get());
            // Claiming again does not double-grant ISLAND tab reward
            assertEquals(0, h.engine().claimNode(leader, "sky:fragile").claimed());
            assertEquals(1, tabRewardRuns.get());

            // Test leave-policy (RESET_IF_INCOMPLETE) and disband-policy (KEEP vs RESET)
            assertTrue(h.engine().revoke(leaderId, "sky:fragile"));
            assertTrue(h.engine().setProgress(leaderId, "sky:fragile", 0, 2.0, false));
            assertEquals(2.0, h.engine().view(leaderId, "sky:fragile").current());
            h.scopes().notifyMemberLeft(ScopeType.ISLAND, islandId, memberId);
            assertEquals(0.0, h.engine().view(leaderId, "sky:fragile").current());

            // Put progress back on fragile, then disband island -> fragile resets (RESET), contrib stays (KEEP)!
            assertTrue(h.engine().setProgress(leaderId, "sky:fragile", 0, 3.0, false));
            h.scopes().notifyScopeDeleted(ScopeType.ISLAND, islandId);
            assertEquals(0.0, h.engine().view(leaderId, "sky:fragile").current());
            assertTrue(h.engine().done(leaderId, "sky:contrib"));

            // Verify 5 registered advancement action/condition words (and absence of broadcast_team!)
            var reg = h.actions().registry();
            var cond = reg.compileCondition("adv_done: sky:solo");
            assertFalse(cond.test(EvalContext.of(h.plugin(), leader)));
            assertEquals(ActionResult.CONTINUE, reg.compile("grant_adv: sky:solo").execute(EvalContext.of(h.plugin(), leader)));
            assertTrue(cond.test(EvalContext.of(h.plugin(), leader)));
            assertEquals(ActionResult.CONTINUE, reg.compile("revoke_adv: sky:solo").execute(EvalContext.of(h.plugin(), leader)));
            assertFalse(cond.test(EvalContext.of(h.plugin(), leader)));
            assertEquals(ActionResult.CONTINUE, reg.compile("grant_adv: sky:solo").execute(EvalContext.of(h.plugin(), leader)));
            assertEquals(ActionResult.CONTINUE, reg.compile("reset_adv: sky:solo").execute(EvalContext.of(h.plugin(), leader)));
            assertFalse(cond.test(EvalContext.of(h.plugin(), leader)));
            // toast returns fail when bridge is null in unit harness (proves compiler is registered!)
            assertInstanceOf(ActionResult.Fail.class, reg.compile("toast: task|book|Hi|Desc").execute(EvalContext.of(h.plugin(), leader)));
            // broadcast_team MUST NOT be registered (falls through to Action.NOOP)
            assertSame(com.aether.action.Action.NOOP, reg.compile("broadcast_team: hello"));

            // Offline UUID operations: setProgress, grant, revoke, resetScope, resetClaims, clearFirstClear
            assertTrue(h.engine().setProgress(offlineId, "sky:solo", 0, 4.0, false));
            assertEquals(4.0, h.engine().view(offlineId, "sky:solo").current());
            assertTrue(h.engine().setProgress(offlineId, "sky:solo", 0, 3.0, true));
            assertEquals(7.0, h.engine().view(offlineId, "sky:solo").current());
            assertTrue(h.engine().grant(offlineId, "sky:solo"));
            assertTrue(h.engine().done(offlineId, "sky:solo"));
            h.engine().resetScope(ScopeType.PLAYER, offlineId, ResetOptions.allWithClaims()).join();
            assertFalse(h.engine().done(offlineId, "sky:solo"));
            h.engine().resetClaims("PLAYER", leaderId, "sky:contrib").join();
            assertTrue(h.engine().clearFirstClear("sky:contrib").join());
            assertTrue(h.engine().firstClear("sky:contrib").isEmpty());

            // Verify all 6 Bukkit lifecycle events instantiate cleanly with getters
            var fcRec = new FirstClearRecord("sky:contrib", ScopeType.ISLAND, islandId, "SkyIsland", 1234L);
            assertEquals(4.0, new AdvancementProgressEvent(leader, contribNode, ScopeType.ISLAND, islandId, 0, 0.0, 4.0, 10.0).newValue());
            assertTrue(new AdvancementCompleteEvent(leader, contribNode, ScopeType.ISLAND, islandId, true).firstClear());
            assertEquals(fcRec, new AdvancementFirstClearEvent(leader, contribNode, fcRec).record());
            assertEquals(DeliveryResult.DELIVERED,
                    new AdvancementRewardClaimEvent(leader, "sky:contrib", "PLAYER", leaderId, DeliveryResult.DELIVERED).deliveryResult());
            assertEquals(islandId, new AdvancementResetEvent(ScopeType.ISLAND, islandId, ResetOptions.all()).scopeKey());
            assertEquals(tab, new AdvancementTabCompleteEvent(leader, tab, ScopeType.ISLAND, islandId).tab());
        }
    }

    private static AdvancementNodeDef simpleNode(String id, List<String> parents, int minParents,
                                                 ObjectiveGroup group, int minObjectives, boolean enabled,
                                                 ReactionPlan onDeny, List<ObjectiveSpec> objectives) {
        return new AdvancementNodeDef(id, "t", "t:main", Set.of(), parents, id, "", "book",
                AdvancementFrame.TASK, Visibility.ALWAYS, false, "", null, 10, ScopeType.PLAYER,
                SoloPolicy.LOCKED, RewardScope.PER_PLAYER, ClaimMode.AUTO, "claim_box",
                ClaimPolicy.ANY_MEMBER, false, false, objectives, ReactionPlan.EMPTY, ReactionPlan.EMPTY,
                Map.of(), new AdvancementNodeDef.Rules(enabled, minParents, group, minObjectives,
                ConditionExpr.ALWAYS_TRUE, ReactionPlan.EMPTY, ReactionPlan.EMPTY, ReactionPlan.EMPTY,
                onDeny, MemberLeavePolicy.KEEP, TeamDisbandPolicy.RESET, false, 0.0, 0.0, false));
    }
}
