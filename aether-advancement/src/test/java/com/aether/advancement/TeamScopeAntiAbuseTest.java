package com.aether.advancement;

import com.aether.action.Action;
import com.aether.action.ActionResult;
import com.aether.action.ConditionExpr;
import com.aether.action.EvalContext;
import com.aether.action.ReactionPlan;
import com.aether.action.ReactionSpec;
import com.aether.runtime.TypedKey;
import com.aether.advancement.AdvancementService.NodeView;
import com.aether.advancement.config.AdvancementValidator;
import com.aether.action.delivery.DeliveryResult;
import com.aether.action.delivery.DeliveryRouter;
import com.aether.action.delivery.DisplayableReward;
import com.aether.action.delivery.RewardDisplay;
import com.aether.advancement.model.AdvancementNodeDef;
import com.aether.advancement.model.AdvancementNodeDef.ClaimMode;
import com.aether.advancement.model.AdvancementNodeDef.ClaimPolicy;
import com.aether.advancement.model.AdvancementNodeDef.RewardScope;
import com.aether.advancement.model.AdvancementNodeDef.SoloPolicy;
import com.aether.advancement.model.AdvancementNodeDef.Visibility;
import com.aether.advancement.model.ResetOptions;
import com.aether.objective.ObjectiveMode;
import com.aether.objective.ObjectiveSpec;
import com.aether.advancement.runtime.OwnerIndexSnapshot;
import com.aether.advancement.scope.TeamAdvancementPolicy;
import com.aether.advancement.scope.TeamPolicyRegistry;
import com.aether.advancement.storage.AdvancementStorage.Owner;
import com.aether.advancement.storage.AdvancementStorage.Profile;
import com.aether.advancement.storage.AdvancementStorage.Progress;
import com.aether.advancement.storage.RewardClaimService;
import com.aether.advancement.storage.SqlAdvancementStorage;
import com.aether.database.AetherDatabase;
import com.aether.database.DatabaseConfig;
import com.aether.packet.advancement.AdvancementFrame;
import com.aether.runtime.hub.AetherServiceHub;
import com.aether.trigger.filter.AntiAbusePolicy;
import com.aether.trigger.scope.ScopeProvider;
import com.aether.trigger.scope.ScopeRegistry;
import com.aether.trigger.scope.ScopeType;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.helpers.NOPLogger;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class TeamScopeAntiAbuseTest {
    @Test
    void enforcesJoinTimeLifetimeClaimTeamPermissionOverflowConcurrencyAndLazyEviction(@TempDir Path dir) throws Exception {
        Plugin plugin = (Plugin) Proxy.newProxyInstance(Plugin.class.getClassLoader(),
                new Class<?>[]{Plugin.class}, (_, method, _) -> switch (method.getName()) {
                    case "getName" -> "TestAdv";
                    case "getSLF4JLogger" -> NOPLogger.NOP_LOGGER;
                    case "hashCode" -> 202;
                    case "equals" -> false;
                    default -> null;
                });
        UUID leaderId = UUID.randomUUID();
        UUID memberId = UUID.randomUUID();
        UUID lateJoinerId = UUID.randomUUID();
        UUID coopId = UUID.randomUUID();
        UUID islandAId = UUID.randomUUID();
        UUID islandBId = UUID.randomUUID();
        Player leader = playerProxy(leaderId);
        Player member = playerProxy(memberId);
        Player lateJoiner = playerProxy(lateJoinerId);
        Player coop = playerProxy(coopId);

        Map<UUID, Object> membership = new HashMap<>(Map.of(
                leaderId, islandAId,
                memberId, islandAId,
                lateJoinerId, islandAId
        ));
        Map<String, Long> joinedAt = new HashMap<>(Map.of(
                islandAId + ":" + leaderId, 1000L,
                islandAId + ":" + memberId, 1100L,
                islandAId + ":" + lateJoinerId, 2000L
        ));
        var teams = new ScopeRegistry();
        var policies = new TeamPolicyRegistry();
        var router = new DeliveryRouter();
        var overflow = new AtomicBoolean(true);
        var executed = new AtomicInteger();
        var teamExecuted = new AtomicInteger();

        try (var db = AetherDatabase.builder(dir, DatabaseConfig.sqlite("adv.db", "")).build()) {
            db.initialize();
            teams.register(plugin, new ScopeProvider() {
                @Override public ScopeType scopeType() { return ScopeType.ISLAND; }
                @Override public Object resolveScopeKey(UUID playerId) { return membership.get(playerId); }
                @Override public Collection<UUID> onlineMembers(Object scopeKey) {
                    return membership.entrySet().stream().filter(e -> e.getValue().equals(scopeKey)).map(Map.Entry::getKey).toList();
                }
            });
            policies.register(plugin, new TeamAdvancementPolicy() {
                @Override public ScopeType scopeType() { return ScopeType.ISLAND; }
                @Override public boolean canClaimTeamReward(UUID playerId, Object scopeKey) {
                    return playerId.equals(leaderId) && islandAId.equals(scopeKey);
                }
                @Override public long memberJoinedAtMs(Object scopeKey, UUID playerId) {
                    return joinedAt.getOrDefault(scopeKey + ":" + playerId, 0L);
                }
            });
            router.register(plugin, "mail", (request, reserve) -> {
                if (overflow.get()) return DeliveryResult.OVERFLOW;
                if (!reserve.get()) return DeliveryResult.FAILED;
                return request.reactionPlan().execute(request.context()) instanceof ActionResult.Fail
                        ? DeliveryResult.FAILED : DeliveryResult.DELIVERED;
            });

            var actionRegistry = com.aether.action.ActionRegistry.createDefault();
            actionRegistry.register(com.aether.action.ActionType.reward(com.aether.action.ActionKeys.of("test", "count_player"), raw -> {
                class DisplayAction implements Action, DisplayableReward {
                    @Override public ActionResult execute(EvalContext ctx) {
                        assertEquals("bonus-42", ctx.expand(raw));
                        executed.incrementAndGet();
                        return ActionResult.CONTINUE;
                    }
                    @Override public RewardDisplay display(EvalContext ctx) {
                        return new RewardDisplay("custom", "bonus", "Bonus Reward");
                    }
                }
                return new DisplayAction();
            }));
            actionRegistry.register(com.aether.action.ActionType.reward(com.aether.action.ActionKeys.of("test", "count_team"), _ -> _ -> {
                teamExecuted.incrementAndGet();
                return ActionResult.CONTINUE;
            }));
            var playerReward = actionRegistry.compilePlan(ReactionSpec.parseObject(List.of("count_player: {var:bonus}")));
            var teamReward = actionRegistry.compilePlan(ReactionSpec.parseObject(List.of("count_team: 1")));
            var objective = new ObjectiveSpec("vanilla:block_place", ConditionExpr.ALWAYS_TRUE, 2, ObjectiveMode.INCREMENTAL, Map.of(), AntiAbusePolicy.DEFAULT);
            var node = new AdvancementNodeDef("sky:build", "aethersky", "sky:tab", Set.of("coop"), List.of(),
                    "Build", "Desc", "BRICKS", AdvancementFrame.TASK, Visibility.ALWAYS, false, "", null, 15,
                    ScopeType.ISLAND, SoloPolicy.LOCKED, RewardScope.BOTH, ClaimMode.MAIL, "claim_box",
                    ClaimPolicy.JOINED_BEFORE_COMPLETE, false, false, List.of(objective), playerReward, teamReward);

            var islandA = new Owner(ScopeType.ISLAND, islandAId);
            var islandB = new Owner(ScopeType.ISLAND, islandBId);
            try (var repo = new SqlAdvancementStorage(db)) {
                var service = new RewardClaimService(plugin, repo, teams, policies, router, base -> new EvalContext() {
                    @Override public Player player() { return base.player(); }
                    @Override public Plugin plugin() { return base.plugin(); }
                    @Override public Map<String, String> variables() { return base.variables(); }
                    @Override public <T> T attachment(TypedKey<T> key) { return base.attachment(key); }
                    @Override public Object rawVariable(String key) {
                        return key.equals("var:bonus") ? "bonus-42" : base.rawVariable(key);
                    }
                    @Override public String variable(String key) {
                        return key.equals("var:bonus") ? "bonus-42" : base.variable(key);
                    }
                });
                var progressA = repo.update(islandA, node.id(), _ -> new Progress(List.of(2d), 1500L, leaderId, 1));
                assertFalse(service.eligible(coopId, node, islandA, progressA, false));
                assertFalse(service.eligible(lateJoinerId, node, islandA, progressA, false));
                assertTrue(service.eligible(memberId, node, islandA, progressA, false));
                assertFalse(service.eligible(memberId, node, islandA, progressA, true));
                assertTrue(service.eligible(leaderId, node, islandA, progressA, true));
                assertEquals(DeliveryResult.FAILED, service.claim(lateJoiner, node, islandA, Component.text("Build"), false, true));
                assertEquals(DeliveryResult.FAILED, service.claim(coop, node, islandA, Component.text("Build"), false, true));

                // Overflow defers to default claim_box without writing ach_claims
                assertEquals(DeliveryResult.DEFERRED_CLAIM_BOX,
                        service.claim(member, node, islandA, Component.text("Build"), false, false));
                assertFalse(repo.claimed(RewardClaimService.key(memberId, islandA, node.id(), false)));
                assertEquals(0, executed.get());

                // Once space is available, concurrent double-claim runs reward exactly once
                overflow.set(false);
                var latch = new CountDownLatch(1);
                try (var pool = Executors.newFixedThreadPool(2)) {
                    var f1 = pool.submit(() -> {
                        latch.await();
                        return service.claim(member, node, islandA, Component.text("Build"), false, true);
                    });
                    var f2 = pool.submit(() -> {
                        latch.await();
                        return service.claim(member, node, islandA, Component.text("Build"), false, true);
                    });
                    latch.countDown();
                    assertEquals(1, List.of(f1.get(), f2.get()).stream().filter(r -> r == DeliveryResult.DELIVERED).count());
                }
                assertEquals(1, executed.get());

                // Only leader has permission to claim team reward
                assertEquals(DeliveryResult.FAILED, service.claim(member, node, islandA, Component.text("Build"), true, true));
                assertEquals(DeliveryResult.DELIVERED, service.claim(leader, node, islandA, Component.text("Build"), true, true));
                assertEquals(1, teamExecuted.get());

                // Custom persistent claim_box replacement receives overflow, reserves claim, prevents double-claim!
                overflow.set(true);
                var queuedBoxDisplays = new AtomicReference<List<RewardDisplay>>();
                try (var _ = router.replace(plugin, "claim_box", (req, reserve) -> {
                    if (!reserve.get()) return DeliveryResult.FAILED;
                    queuedBoxDisplays.set(req.displays());
                    return DeliveryResult.QUEUED_CLAIM_BOX;
                })) {
                    assertEquals(DeliveryResult.QUEUED_CLAIM_BOX,
                            service.claim(leader, node, islandA, Component.text("Build"), false, false));
                    assertTrue(repo.claimed(RewardClaimService.key(leaderId, islandA, node.id(), false)));
                    assertEquals(List.of(new RewardDisplay("custom", "bonus", "Bonus Reward")), queuedBoxDisplays.get());
                    // Second attempt must fail because reservation was kept!
                    assertEquals(DeliveryResult.FAILED,
                            service.claim(leader, node, islandA, Component.text("Build"), false, true));
                }

                // Moving member to island-b cannot re-claim lifetime personal reward
                membership.put(memberId, islandBId);
                joinedAt.put(islandBId + ":" + memberId, 2100L);
                repo.update(islandB, node.id(), _ -> new Progress(List.of(2d), 2500L, memberId, 1));
                assertEquals(DeliveryResult.FAILED, service.claim(member, node, islandB, Component.text("Build"), false, true));
                assertEquals(1, executed.get());

                // OwnerIndexSnapshot does not mark ineligible completed node as claimed and counts milestones
                var snapshot = OwnerIndexSnapshot.build(lateJoiner,
                        List.of(new NodeView(node, islandA, progressA, false, false, false)), null, null, 2);
                assertFalse(snapshot.nodes().get(node.id()).claimed());
                assertEquals(2, snapshot.global().unclaimed());

                // Resetting team clears team progress while preserving lifetime personal claim
                repo.reset(islandA, ResetOptions.all());
                assertNull(repo.progress(islandA, node.id()));
                assertTrue(repo.claimed(RewardClaimService.key(memberId, islandA, node.id(), false)));
                repo.profile(new Profile(memberId, "Member", 15, 1, null, Set.of(), false));
                repo.flush();
                repo.evictPlayer(memberId);
                repo.evictOwner(islandB);
                repo.flush();
                assertFalse(repo.isProfileLoaded(memberId));
                assertFalse(repo.isOwnerLoaded(islandB));
                assertEquals(15, repo.profile(memberId).points());
            }
        } finally {
            AetherServiceHub.closePluginScope(plugin);
        }
    }

    @Test
    void ordersStatefulTriggersForwardIncrementalReverseAndCountsOnlyAttemptedOverflows() {
        var s1 = node("test:s1", true);
        var s2 = node("test:s2", true);
        var c1 = node("test:c1", false);
        var c2 = node("test:c2", false);
        var ordered = AdvancementValidator.dispatchOrder(List.of(
                new AdvancementValidator.ObjectiveRef(s1, 0),
                new AdvancementValidator.ObjectiveRef(s2, 0),
                new AdvancementValidator.ObjectiveRef(c1, 0),
                new AdvancementValidator.ObjectiveRef(c2, 0)
        ));
        assertEquals(List.of("test:s1", "test:s2", "test:c2", "test:c1"),
                ordered.stream().map(ref -> ref.node().id()).toList());

        int[] passiveClaimMode = new int[2];
        AdvancementEngine.recordClaimResult(DeliveryResult.DEFERRED_CLAIM_BOX, false, ClaimMode.CLAIM, passiveClaimMode);
        assertArrayEquals(new int[]{0, 0}, passiveClaimMode);

        int[] autoOverflow = new int[2];
        AdvancementEngine.recordClaimResult(DeliveryResult.DEFERRED_CLAIM_BOX, false, ClaimMode.AUTO, autoOverflow);
        AdvancementEngine.recordClaimResult(DeliveryResult.QUEUED_CLAIM_BOX, false, ClaimMode.AUTO, autoOverflow);
        AdvancementEngine.recordClaimResult(DeliveryResult.DELIVERED, false, ClaimMode.AUTO, autoOverflow);
        assertArrayEquals(new int[]{1, 2}, autoOverflow);
    }

    private static AdvancementNodeDef node(String id, boolean stateful) {
        var obj = new ObjectiveSpec("test:ev", ConditionExpr.ALWAYS_TRUE, 1,
                stateful ? ObjectiveMode.STATEFUL_BOOL : ObjectiveMode.INCREMENTAL, Map.of(), AntiAbusePolicy.DEFAULT);
        return new AdvancementNodeDef(id, "test", "test:tab", Set.of(), List.of(), id, "", "BOOK",
                AdvancementFrame.TASK, Visibility.ALWAYS, false, "", null, 0, ScopeType.PLAYER,
                SoloPolicy.LOCKED, RewardScope.PER_PLAYER, ClaimMode.AUTO, "claim_box",
                ClaimPolicy.ANY_MEMBER, false, false, List.of(obj), ReactionPlan.EMPTY, ReactionPlan.EMPTY);
    }

    private static Player playerProxy(UUID id) {
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (_, method, _) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "isOnline" -> true;
                    case "getName" -> "Player-" + id.toString().substring(0, 4);
                    case "hashCode" -> id.hashCode();
                    case "equals" -> false;
                    default -> null;
                });
    }
}
