package com.aether.trigger.filter;

import com.aether.action.Action;
import com.aether.action.ActionRegistry;
import com.aether.action.ActionResult;
import com.aether.action.EvalContext;
import com.aether.database.AetherDatabase;
import com.aether.database.DatabaseConfig;
import com.aether.economy.ledger.CurrencyId;
import com.aether.economy.ledger.CurrencyRegistry;
import com.aether.economy.ledger.CurrencySpec;
import com.aether.economy.ledger.EconomyLedgerService;
import com.aether.economy.ledger.MultiLegTransfer;
import com.aether.economy.ledger.TransferReceipt;
import com.aether.trigger.action.TriggerActionLibrary;
import com.aether.trigger.bus.TriggerSignal;
import com.aether.trigger.scope.ScopeRegistry;
import com.aether.trigger.scope.ScopeType;
import com.aether.trigger.state.ScopedStateStore;
import com.aether.trigger.target.TargetSelector;
import com.aether.trigger.variable.VariableRegistry;
import io.papermc.paper.world.MoonPhase;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.ServicesManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class TriggerFilterAndActionTest {

    @Test
    void filterCompilerUsesTypedEnumSetsRejectsInvalidKeysAndExposesPrimarySets() {
        var library = new TriggerActionLibrary(null, null, new ScopeRegistry(), () -> null, new VariableRegistry());
        var registry = library.registry();
        var compiled = TriggerFilterCompiler.compile(registry, "cause: ENTITY_ATTACK", Map.of(
                "blocks", List.of("minecraft:diamond_ore", "deepslate_diamond_ore"),
                "entities", List.of("minecraft:zombie")
        ));
        assertEquals(Set.of(Material.DIAMOND_ORE, Material.DEEPSLATE_DIAMOND_ORE), compiled.primaryMaterials());
        assertEquals(Set.of(EntityType.ZOMBIE), compiled.primaryEntities());

        var stringCalls = new AtomicInteger();
        var matchingCtx = new EvalContext() {
            @Override public Player player() { return null; }
            @Override public String variable(String key) { stringCalls.incrementAndGet(); return null; }
            @Override public Object rawVariable(String key) {
                return switch (key) {
                    case "block" -> Material.DIAMOND_ORE;
                    case "entity" -> EntityType.ZOMBIE;
                    case "cause" -> DamageCause.ENTITY_ATTACK;
                    default -> null;
                };
            }
        };
        assertTrue(compiled.test(matchingCtx));
        assertEquals(0, stringCalls.get());

        var wildcard = TriggerFilterCompiler.compile(registry, null, Map.of("blocks", "*", "entities", "ALL"));
        assertNull(wildcard.primaryMaterials());
        assertNull(wildcard.primaryEntities());

        var sharpness = stubEnchantment("sharpness");
        var enchCond = registry.compileCondition("enchants: sharpness");
        assertTrue(enchCond.test(new EvalContext() {
            @Override public Player player() { return null; }
            @Override public String variable(String key) { throw new AssertionError("must not stringify enchants"); }
            @Override public Object rawVariable(String key) { return "enchants".equals(key) ? Map.of(sharpness, 5) : null; }
        }));

        assertThrows(IllegalArgumentException.class, () -> TriggerFilterCompiler.compile(registry, null, Map.of("blocks", "minecraft:foo:bar")));
        assertThrows(IllegalArgumentException.class, () -> TriggerFilterCompiler.compile(registry, null, Map.of("entities", "#minecraft:bad:tag")));
        assertThrows(IllegalArgumentException.class, () -> TriggerFilterCompiler.compile(registry, null, Map.of("items", "unknown:bad:key")));
        assertDoesNotThrow(() -> TriggerFilterCompiler.compile(registry, null, Map.of("items", "ce:custom:ruby")));

        var policy = new AntiAbusePolicy(Set.of(GameMode.CREATIVE), true, true, true, 0);
        assertFalse(policy.allows(TriggerSignal.of("vanilla:block_break", null, Map.of("silk_touch", "true"), 1)));
        assertFalse(policy.allows(TriggerSignal.of("vanilla:block_break", null, Map.of("player_placed", "true"), 1)));
        assertTrue(policy.allows(TriggerSignal.of("vanilla:block_break", null, Map.of("world", "ok"), 1)));

        var fishTrigger = com.aether.trigger.meta.TriggerType.builder("vanilla:fish_catch", "mobs").build();
        var fishPolicy = AntiAbusePolicy.forTrigger(fishTrigger, Map.of("ignore-placed-blocks", true), Set.of(GameMode.CREATIVE));
        assertFalse(fishPolicy.ignorePlacedBlocks());
        assertFalse(fishPolicy.ignoreSpawner());
        assertTrue(fishPolicy.allows(TriggerSignal.of("vanilla:fish_catch", null, Map.of("player_placed", "true"), 1)));

        var breakTrigger = com.aether.trigger.meta.TriggerType.builder("vanilla:block_break", "mining")
                .antiAbuse(AntiAbuseGuard.PLACED_BLOCK.defaultOn(), AntiAbuseGuard.SILK_TOUCH.defaultOff())
                .build();
        var breakPolicy = AntiAbusePolicy.forTrigger(breakTrigger, Map.of(), Set.of(GameMode.CREATIVE));
        assertTrue(breakPolicy.ignorePlacedBlocks());
        assertFalse(breakPolicy.ignoreSilkTouch());
    }

    @Test
    void triggerActionLibraryCoversMultiCurrencyConditionsClearSemanticsTtlAndNullState(@TempDir Path dir) throws Exception {
        var coins = new CurrencySpec(new CurrencyId(0, "coins"), "Coins", "$", 2, 0, 1_000_000_00L, true, true, 0, true, null);
        var gems = new CurrencySpec(new CurrencyId(1, "gems"), "Gems", "G", 0, 0, 1_000_000L, false, true, 0, true, null);
        var currencies = new CurrencyRegistry(List.of(coins, gems));
        var transfers = new ArrayList<MultiLegTransfer>();
        var ledger = (EconomyLedgerService) Proxy.newProxyInstance(EconomyLedgerService.class.getClassLoader(),
                new Class<?>[]{EconomyLedgerService.class}, (_, method, args) -> switch (method.getName()) {
                    case "currencies" -> currencies;
                    case "balanceMinor" -> args[1].equals(coins.id()) ? 50_00L : 10L;
                    case "executeAtomic" -> {
                        var tx = (MultiLegTransfer) args[0];
                        transfers.add(tx);
                        yield TransferReceipt.ok(tx.txId(), new long[]{100L});
                    }
                    default -> null;
                });
        var services = (ServicesManager) Proxy.newProxyInstance(ServicesManager.class.getClassLoader(),
                new Class<?>[]{ServicesManager.class}, (_, method, args) ->
                        "load".equals(method.getName()) && args[0] == EconomyLedgerService.class ? ledger : null);
        var server = (Server) Proxy.newProxyInstance(Server.class.getClassLoader(),
                new Class<?>[]{Server.class}, (_, method, _) -> "getServicesManager".equals(method.getName()) ? services : null);
        var plugin = (Plugin) Proxy.newProxyInstance(Plugin.class.getClassLoader(),
                new Class<?>[]{Plugin.class}, (_, method, _) -> switch (method.getName()) {
                    case "getServer" -> server;
                    case "getName" -> "TestPlugin";
                    default -> null;
                });

        var worldTime = new AtomicReference<>(6_000L);
        var moonPhase = new AtomicReference<>(MoonPhase.FULL_MOON);
        var world = (World) Proxy.newProxyInstance(World.class.getClassLoader(),
                new Class<?>[]{World.class}, (_, method, _) -> switch (method.getName()) {
                    case "getTime" -> worldTime.get();
                    case "getMoonPhase" -> moonPhase.get();
                    case "getName" -> "world";
                    default -> null;
                });
        var horse = (Entity) Proxy.newProxyInstance(Entity.class.getClassLoader(),
                new Class<?>[]{Entity.class}, (_, method, _) -> "getType".equals(method.getName()) ? EntityType.HORSE : null);
        var vehicleRef = new AtomicReference<Entity>(horse);
        UUID playerId = UUID.randomUUID();
        var player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(),
                new Class<?>[]{Player.class}, (_, method, _) -> switch (method.getName()) {
                    case "getUniqueId" -> playerId;
                    case "getWorld" -> world;
                    case "getY" -> 64.0;
                    case "getHealth" -> 12.5;
                    case "getFoodLevel" -> 16;
                    case "getVehicle" -> vehicleRef.get();
                    default -> null;
                });

        var storeRef = new AtomicReference<ScopedStateStore>(null);
        var scopes = new ScopeRegistry();
        var library = new TriggerActionLibrary(plugin, null, scopes, storeRef::get, new VariableRegistry());
        var reg = library.registry();
        var ctx = EvalContext.of(plugin, player);

        // Multi-currency money_gte & money
        assertTrue(reg.compileCondition("money_gte: 50").test(ctx));
        assertFalse(reg.compileCondition("money_gte: 51").test(ctx));
        assertTrue(reg.compileCondition("money_gte: gems 10").test(ctx));
        assertFalse(reg.compileCondition("money_gte: gems 11").test(ctx));
        assertFalse(reg.compileCondition("money_gte: unknown 1").test(ctx));
        assertEquals(ActionResult.CONTINUE, reg.compile("money: 2.5").execute(ctx));
        assertEquals(ActionResult.CONTINUE, reg.compile("money: gems 5").execute(ctx));
        assertEquals(ActionResult.fail("UNKNOWN_CURRENCY", null), reg.compile("money: bogus 5").execute(ctx));
        assertEquals(2, transfers.size());
        assertEquals(coins.id(), transfers.get(0).legs().getFirst().currency());
        assertEquals(250L, transfers.get(0).legs().getFirst().deltaMinor());
        assertEquals(gems.id(), transfers.get(1).legs().getFirst().currency());
        assertEquals(5L, transfers.get(1).legs().getFirst().deltaMinor());

        // Time, height, health, hunger, moon_phase, riding, vanilla_adv
        assertTrue(reg.compileCondition("time: day").test(ctx));
        assertTrue(reg.compileCondition("time: 1000..7000").test(ctx));
        assertTrue(reg.compileCondition("time: >=6000").test(ctx));
        assertFalse(reg.compileCondition("time: <6000").test(ctx));
        worldTime.set(23_000L);
        assertTrue(reg.compileCondition("time: 22000..2000").test(ctx));

        assertTrue(reg.compileCondition("height: 64").test(ctx));
        assertTrue(reg.compileCondition("height: 60..70").test(ctx));
        assertFalse(reg.compileCondition("height: >64").test(ctx));
        assertTrue(reg.compileCondition("health: 10..15").test(ctx));
        assertTrue(reg.compileCondition("health: <=12.5").test(ctx));
        assertTrue(reg.compileCondition("hunger: 12..18").test(ctx));
        assertFalse(reg.compileCondition("hunger: >18").test(ctx));

        assertTrue(reg.compileCondition("moon_phase: 0").test(ctx));
        assertTrue(reg.compileCondition("moon_phase: full_moon").test(ctx));
        assertFalse(reg.compileCondition("moon_phase: 4").test(ctx));

        assertTrue(reg.compileCondition("riding").test(ctx));
        assertTrue(reg.compileCondition("riding: horse").test(ctx));
        assertTrue(reg.compileCondition("riding: minecraft:horse").test(ctx));
        assertFalse(reg.compileCondition("riding: pig").test(ctx));
        vehicleRef.set(null);
        assertFalse(reg.compileCondition("riding").test(ctx));

        // Safe when Bukkit server is null in unit tests
        assertFalse(reg.compileCondition("vanilla_adv: minecraft:story/mine_diamond").test(ctx));

        // ttlMillis supports tick suffix 't'
        assertEquals(50L, TriggerActionLibrary.ttlMillis("1t"));
        assertEquals(1_000L, TriggerActionLibrary.ttlMillis("20t"));
        assertEquals(6_000L, TriggerActionLibrary.ttlMillis("6s"));

        // state == null safe fallback
        assertFalse(reg.compileCondition("flag: done").test(ctx));
        assertFalse(reg.compileCondition("var: score").test(ctx));
        assertEquals(ActionResult.fail("STATE_UNAVAILABLE", null), reg.compile("set_flag: done").execute(ctx));
        assertEquals(ActionResult.fail("STATE_UNAVAILABLE", null), reg.compile("clear_flag: done").execute(ctx));
        assertEquals(ActionResult.fail("STATE_UNAVAILABLE", null), reg.compile("set_var: score 10").execute(ctx));
        assertEquals(ActionResult.fail("STATE_UNAVAILABLE", null), reg.compile("clear_var: score").execute(ctx));

        // clear_flag clears only FLAG; clear_var clears only NUMBER/STRING
        try (var db = AetherDatabase.builder(dir, DatabaseConfig.sqlite("actions.db", "")).build()) {
            db.initialize();
            try (var store = new ScopedStateStore(db, Clock.systemUTC())) {
                storeRef.set(store);
                assertEquals(ActionResult.CONTINUE, reg.compile("set_flag: my_flag true 20t").execute(ctx));
                assertEquals(ActionResult.CONTINUE, reg.compile("set_var: my_num 15").execute(ctx));
                // Cross-kind clears leave the other entry intact
                reg.compile("clear_var: my_flag").execute(ctx);
                reg.compile("clear_flag: my_num").execute(ctx);
                assertTrue(reg.compileCondition("flag: my_flag").test(ctx));
                assertEquals(15.0, store.getNumber(new ScopedStateStore.Address(ScopeType.PLAYER, playerId, "my_num")));
                // Same-kind clears remove cleanly
                reg.compile("clear_flag: my_flag").execute(ctx);
                reg.compile("clear_var: my_num").execute(ctx);
                assertFalse(reg.compileCondition("flag: my_flag").test(ctx));
                assertFalse(reg.compileCondition("var: my_num").test(ctx));
            }
        }

        // TargetSelector returns INVALID_TARGET instead of throwing for invalid values
        var selector = new TargetSelector(plugin, scopes, library);
        assertEquals(ActionResult.fail("INVALID_TARGET", null), selector.dispatchResult("range:abc", ctx, _ -> {}));
        assertEquals(ActionResult.fail("INVALID_TARGET", null), selector.dispatchResult("range:-5", ctx, _ -> {}));
        assertEquals(ActionResult.fail("INVALID_TARGET", null), selector.dispatchResult("range:10,maybe", ctx, _ -> {}));
        assertEquals(ActionResult.fail("INVALID_TARGET", null), selector.dispatchResult("unknown:x", ctx, _ -> {}));
        assertEquals(ActionResult.CONTINUE, selector.dispatchResult("self", ctx, _ -> {}));

        // ItemReward and PreparedReward removed from TriggerActionLibrary
        assertThrows(ClassNotFoundException.class, () -> Class.forName("com.aether.trigger.action.TriggerActionLibrary$ItemReward"));
        assertThrows(ClassNotFoundException.class, () -> Class.forName("com.aether.trigger.action.TriggerActionLibrary$PreparedReward"));
    }

    @Test
    void phase4SandboxAndNumericActionsCompileAndExecute() {
        var highlighted = new AtomicInteger[4];
        var tempPlaced = new AtomicInteger[5];
        var lastDamage = new java.util.concurrent.atomic.AtomicReference<Double>();
        var lastVelocity = new java.util.concurrent.atomic.AtomicReference<org.bukkit.util.Vector>();
        var playerPitch = new java.util.concurrent.atomic.AtomicReference<>(0.0f);
        var playerYaw = new java.util.concurrent.atomic.AtomicReference<>(0.0f);
        var activeHighlightBridge = new java.util.concurrent.atomic.AtomicReference<com.aether.runtime.sandbox.BlockHighlightBridge>();
        var activeTempBridge = new java.util.concurrent.atomic.AtomicReference<com.aether.runtime.sandbox.TempBlockBridge>();

        var highlightBridge = (com.aether.runtime.sandbox.BlockHighlightBridge) (viewer, x, y, z, ticks) -> {
            highlighted[0] = new AtomicInteger(x);
            highlighted[1] = new AtomicInteger(y);
            highlighted[2] = new AtomicInteger(z);
            highlighted[3] = new AtomicInteger((int) ticks);
        };
        var tempBridge = (com.aether.runtime.sandbox.TempBlockBridge) (actor, location, material, ticks, applyPhysics) -> {
            tempPlaced[0] = new AtomicInteger(location.getBlockX());
            tempPlaced[1] = new AtomicInteger(location.getBlockY());
            tempPlaced[2] = new AtomicInteger(location.getBlockZ());
            tempPlaced[3] = new AtomicInteger(material.ordinal());
            tempPlaced[4] = new AtomicInteger((int) ticks);
            return true;
        };
        var services = (ServicesManager) Proxy.newProxyInstance(ServicesManager.class.getClassLoader(),
                new Class<?>[]{ServicesManager.class}, (_, method, args) ->
                        "load".equals(method.getName())
                                ? (args[0] == com.aether.runtime.sandbox.BlockHighlightBridge.class ? activeHighlightBridge.get()
                                : args[0] == com.aether.runtime.sandbox.TempBlockBridge.class ? activeTempBridge.get() : null)
                                : null);
        var world = (World) Proxy.newProxyInstance(World.class.getClassLoader(),
                new Class<?>[]{World.class}, (_, method, _) -> switch (method.getName()) {
                    case "getName" -> "world";
                    default -> null;
                });
        var server = (Server) Proxy.newProxyInstance(Server.class.getClassLoader(),
                new Class<?>[]{Server.class}, (_, method, _) -> "getServicesManager".equals(method.getName()) ? services : null);
        var plugin = (Plugin) Proxy.newProxyInstance(Plugin.class.getClassLoader(),
                new Class<?>[]{Plugin.class}, (_, method, _) -> switch (method.getName()) {
                    case "getServer" -> server;
                    case "getName" -> "TestPlugin";
                    default -> null;
                });
        var player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(),
                new Class<?>[]{Player.class}, (_, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> UUID.randomUUID();
                    case "getWorld" -> world;
                    case "getLocation" -> new org.bukkit.Location(world, 0, 64, 0, playerYaw.get(), playerPitch.get());
                    case "isOnline" -> true;
                    case "damage" -> {
                        lastDamage.set(((Number) args[0]).doubleValue());
                        yield null;
                    }
                    case "setVelocity" -> {
                        lastVelocity.set((org.bukkit.util.Vector) args[0]);
                        yield null;
                    }
                    default -> null;
                });
        var library = new TriggerActionLibrary(plugin, null, new ScopeRegistry(), () -> null, new VariableRegistry());
        var reg = library.registry();
        var ctx = EvalContext.of(plugin, player);

        // Compile BEFORE bridges are registered -> fails unavailable at runtime, then succeeds after dynamic registration!
        var compiledHighlight = reg.compile("highlight_block: 10 64 -5 40");
        var compiledTemp = reg.compile("temp_block: stone 1 65 2 30");
        assertEquals(ActionResult.fail("BLOCK_HIGHLIGHT_UNAVAILABLE", null), compiledHighlight.execute(ctx));
        assertEquals(ActionResult.fail("TEMP_BLOCK_UNAVAILABLE", null), compiledTemp.execute(ctx));

        activeHighlightBridge.set(highlightBridge);
        activeTempBridge.set(tempBridge);

        assertEquals(ActionResult.CONTINUE, compiledHighlight.execute(ctx));
        assertEquals(10, highlighted[0].get());
        assertEquals(64, highlighted[1].get());
        assertEquals(-5, highlighted[2].get());
        assertEquals(40, highlighted[3].get());

        assertEquals(ActionResult.CONTINUE, compiledTemp.execute(ctx));
        assertEquals(1, tempPlaced[0].get());
        assertEquals(65, tempPlaced[1].get());
        assertEquals(2, tempPlaced[2].get());
        assertEquals(Material.STONE.ordinal(), tempPlaced[3].get());
        assertEquals(30, tempPlaced[4].get());

        // Malformed args rejected cleanly
        assertEquals(ActionResult.fail("INVALID_ACTION_ARGUMENT", null),
                reg.compile("temp_block: not_a_block 1 65 2 30").execute(ctx));
        assertEquals(ActionResult.fail("INVALID_ACTION_ARGUMENT", null),
                reg.compile("temp_block: stone 1 65 2 0").execute(ctx));
        assertEquals(ActionResult.fail("INVALID_ACTION_ARGUMENT", null),
                reg.compile("highlight_block: 1 2").execute(ctx));

        // Unregistering bridges immediately reflects on already-compiled actions
        activeHighlightBridge.set(null);
        activeTempBridge.set(null);
        assertEquals(ActionResult.fail("BLOCK_HIGHLIGHT_UNAVAILABLE", null), compiledHighlight.execute(ctx));
        assertEquals(ActionResult.fail("TEMP_BLOCK_UNAVAILABLE", null), compiledTemp.execute(ctx));

        // damage / velocity / launch (pitch-independent horizontal speed & pitch=90 zero-vector NaN guard)
        assertEquals(ActionResult.CONTINUE, reg.compile("damage: 4.5").execute(ctx));
        assertEquals(4.5, lastDamage.get(), 1e-9);
        assertEquals(ActionResult.fail("INVALID_ACTION_ARGUMENT", null), reg.compile("damage: -1").execute(ctx));

        assertEquals(ActionResult.CONTINUE, reg.compile("velocity: 1.5 2.0 -0.5").execute(ctx));
        assertEquals(1.5, lastVelocity.get().getX(), 1e-9);
        assertEquals(2.0, lastVelocity.get().getY(), 1e-9);
        assertEquals(-0.5, lastVelocity.get().getZ(), 1e-9);

        playerYaw.set(0.0f);
        playerPitch.set(-45.0f);
        assertEquals(ActionResult.CONTINUE, reg.compile("launch: 2.0 0.8").execute(ctx));
        assertEquals(2.0, Math.hypot(lastVelocity.get().getX(), lastVelocity.get().getZ()), 1e-6);
        assertEquals(0.8, lastVelocity.get().getY(), 1e-9);

        playerPitch.set(90.0f);
        assertEquals(ActionResult.CONTINUE, reg.compile("launch: 2.0 0.5").execute(ctx));
        assertTrue(Double.isFinite(lastVelocity.get().getX()) && Double.isFinite(lastVelocity.get().getZ()));
        assertEquals(0.0, lastVelocity.get().getX(), 1e-9);
        assertEquals(0.0, lastVelocity.get().getZ(), 1e-9);
        assertEquals(0.5, lastVelocity.get().getY(), 1e-9);

        // GiveItem.display fallback preserves item kind & expanded payload on unresolvable item
        var fallbackDisplay = com.aether.action.delivery.RewardDisplay.describe(
                reg.compile("give_item: custom:unresolved_gem 3"), ctx);
        assertEquals(new com.aether.action.delivery.RewardDisplay("item", "custom:unresolved_gem 3", "custom:unresolved_gem 3"),
                fallbackDisplay);
    }

    private static org.bukkit.Keyed stubEnchantment(String key) {
        var nk = NamespacedKey.minecraft(key);
        return (org.bukkit.Keyed) Proxy.newProxyInstance(
                org.bukkit.Keyed.class.getClassLoader(),
                new Class<?>[]{org.bukkit.Keyed.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getKey" -> nk;
                    case "equals" -> p == a[0];
                    case "hashCode" -> System.identityHashCode(p);
                    default -> null;
                });
    }
}
