package com.aether.trigger.bus;

import com.aether.action.ConditionExpr;
import com.aether.trigger.action.TriggerActionLibrary;
import com.aether.trigger.builtin.VanillaTriggerChannels;
import com.aether.trigger.debug.TriggerDebugger;
import com.aether.trigger.scope.ScopeRegistry;
import com.aether.trigger.variable.VariableRegistry;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerJoinEvent;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

class TriggerBusTest {
    private static final class TestEvent extends Event implements Cancellable {
        private final HandlerList handlers = new HandlerList();
        private final String label;
        private boolean cancelled;

        TestEvent() { this("default"); }
        TestEvent(String label) { this.label = label; }
        String label() { return label; }
        @Override public HandlerList getHandlers() { return handlers; }
        @Override public boolean isCancelled() { return cancelled; }
        @Override public void setCancelled(boolean value) { cancelled = value; }
    }

    private static Player fakePlayer(UUID id, String name) {
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(),
                new Class<?>[]{Player.class}, (p, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "getName" -> name;
                    case "equals" -> p == args[0];
                    case "hashCode" -> id.hashCode();
                    default -> null;
                });
    }

    @Test
    void onlySynchronousNonMonitorSubscribersCanCancelAndSnapshotsDropTheCapability() {
        var bindings = new HashMap<TriggerBus.EventKey, Consumer<Event>>();
        var mutation = new AtomicReference<EventMutation>();
        try (var bus = new TriggerBus(null, null, (key, callback) -> {
            bindings.put(key, callback);
            return () -> bindings.remove(key);
        })) {
            bus.registerChannel("test:cancel", TestEvent.class, _ -> TriggerSignal.of("test:cancel", null, Map.of(), 0));
            var high = new TriggerBus.EventOptions(EventPriority.HIGH, true);
            var monitor = new TriggerBus.EventOptions(EventPriority.MONITOR, false);
            try (var one = bus.subscribe("test:cancel", high, signal -> {
                var capability = signal.attachment(EventMutation.KEY);
                assertNotNull(capability);
                mutation.set(capability);
                assertNull(signal.snapshot().attachments().get(EventMutation.KEY));
                assertTrue(capability.cancel());
            }); var two = bus.subscribe("test:cancel", monitor, signal ->
                    assertNull(signal.attachments().get(EventMutation.KEY)))) {
                assertEquals(2, bindings.size());
                var event = new TestEvent();
                bindings.get(new TriggerBus.EventKey(TestEvent.class, high)).accept(event);
                bindings.get(new TriggerBus.EventKey(TestEvent.class, monitor)).accept(event);
                assertTrue(event.isCancelled());
                assertFalse(mutation.get().cancel());
            }
            assertTrue(bindings.isEmpty());
        }
    }

    @Test
    void lazilyBindsOneListenerPerEventAndReleasesAtZeroDemand() {
        var bindings = new AtomicInteger();
        var received = new AtomicInteger();
        var demandTransitions = new ArrayList<Boolean>();
        try (var bus = new TriggerBus(null, null, (type, listener) -> {
            bindings.incrementAndGet();
            return bindings::decrementAndGet;
        })) {
            bus.watchDemand("test:first", demandTransitions::add);
            bus.registerChannel("test:first", PlayerJoinEvent.class, event -> null);
            bus.registerChannel("test:second", PlayerJoinEvent.class, event -> null);
            assertEquals(0, bindings.get());
            bus.publish("test:first", null, Map.of(), Double.NaN);
            try (var one = bus.subscribe("test:first", signal -> received.incrementAndGet());
                 var two = bus.subscribe("test:first", signal -> received.incrementAndGet())) {
                assertEquals(2, bus.demand("test:first"));
                assertEquals(2, bus.demand(bus.slotOf("test:first")));
                try (var three = bus.subscribe("test:second", signal -> received.incrementAndGet())) {
                    assertEquals(1, bindings.get());
                    bus.publish("test:first", null, Map.of(), 1);
                    assertEquals(2, received.get());
                    assertThrows(IllegalArgumentException.class, () -> bus.publish("test:first", null, Map.of(), Double.NaN));
                }
                assertEquals(1, bindings.get());
            }
            assertEquals(0, bus.demand("test:first"));
            assertEquals(0, bindings.get());
            assertEquals(List.of(true, false), demandTransitions);
        }
    }

    @Test
    void mutableSignalExtractsLazilyRespectsShortCircuitInterestIndexAndMaterializeKeys() {
        var bindings = new HashMap<TriggerBus.EventKey, Consumer<Event>>();
        var accessed = new CopyOnWriteArrayList<String>();
        FactExtractor<TestEvent> extractor = new FactExtractor<>() {
            @Override
            public Object raw(TestEvent event, MutableSignal signal, String key) {
                accessed.add(key);
                return switch (key) {
                    case "block" -> Material.STONE;
                    case "expensive_rhs" -> "boom";
                    case "cold_biome" -> "minecraft:plains";
                    case "label" -> event.label();
                    default -> null;
                };
            }

            @Override
            public Set<String> keys() {
                return Set.of("block", "expensive_rhs", "cold_biome", "label");
            }
        };
        UUID playerId = UUID.randomUUID();
        Player player = fakePlayer(playerId, "Alice");
        var interested = new AtomicBoolean(false);
        var high = new TriggerBus.EventOptions(EventPriority.HIGH, true);
        ConditionExpr expr = ConditionExpr.compile("{block} == minecraft:diamond_ore && {expensive_rhs} == 'boom'");

        try (var bus = new TriggerBus(null, null, (key, cb) -> {
            bindings.put(key, cb);
            return () -> bindings.remove(key);
        })) {
            int slot = bus.slotOf("test:lazy");
            bus.registerChannel("test:lazy", TestEvent.class, (ev, sink) -> sink.emit(player, null, 1.0), extractor);
            var snapshotRef = new AtomicReference<TriggerSignal>();
            try (var sub = bus.subscribeInternal("test:lazy", high, Set.of("label"),
                    (id, s) -> id.equals(playerId) && s == slot && interested.get(),
                    signal -> {
                        assertInstanceOf(MutableSignal.class, signal);
                        assertFalse(expr.test(signal));
                        assertNotNull(signal.attachment(EventMutation.KEY));
                        snapshotRef.set(signal.snapshot(Set.of("label")));
                    })) {
                var dispatch = bindings.get(new TriggerBus.EventKey(TestEvent.class, high));
                // Interest index returns false -> extractor untouched, callback skipped.
                dispatch.accept(new TestEvent("ignored"));
                assertTrue(accessed.isEmpty());
                assertNull(snapshotRef.get());

                // Interest index returns true -> short-circuits after 'block', materialize copies ONLY 'label'.
                interested.set(true);
                dispatch.accept(new TestEvent("kept"));
                assertEquals(List.of("block", "label"), accessed);
                assertNotNull(snapshotRef.get());
                assertEquals(Map.of("label", "kept"), snapshotRef.get().variables());
                assertNull(snapshotRef.get().attachment(EventMutation.KEY));
                assertFalse(accessed.contains("expensive_rhs"));
                assertFalse(accessed.contains("cold_biome"));
            }
        }
    }

    @Test
    void pooledSignalsSupportReentrancyDepthCapTargetForwardingAndMultiWatcherDebugger() {
        var bindings = new HashMap<TriggerBus.EventKey, Consumer<Event>>();
        var scopes = new ScopeRegistry();
        var variables = new VariableRegistry();
        UUID actorId = UUID.randomUUID();
        UUID targetId = UUID.randomUUID();
        Player actor = fakePlayer(actorId, "Attacker");
        Player victim = fakePlayer(targetId, "Victim");
        variables.register(null, "sky", (ctx, key) -> {
            if ("level".equals(key) && ctx.player() != null) {
                return ctx.player().equals(victim) ? "99" : "10";
            }
            return null;
        });
        var actions = new TriggerActionLibrary(null, null, scopes, () -> null, variables);

        try (var bus = new TriggerBus(null, null, (key, cb) -> {
            bindings.put(key, cb);
            return () -> bindings.remove(key);
        })) {
            bus.contextBridge(actions.contextBridge());
            FactExtractor<TestEvent> ext = new FactExtractor<>() {
                @Override public Object raw(TestEvent e, MutableSignal s, String k) { return "label".equals(k) ? e.label() : null; }
                @Override public Set<String> keys() { return Set.of("label"); }
            };
            bus.registerChannel("test:nested", TestEvent.class, (ev, sink) -> sink.emit(actor, victim, 1.0), ext);
            var seen = new ArrayList<String>();
            try (var sub = bus.subscribe("test:nested", signal -> {
                String label = signal.variable("label");
                seen.add("enter:" + label);
                assertEquals("Victim", signal.variable("target:player"));
                assertEquals(targetId.toString(), signal.variable("target:uuid"));
                assertEquals("99", signal.variable("target:SKY:level"));
                if ("outer".equals(label)) {
                    bindings.get(new TriggerBus.EventKey(TestEvent.class, TriggerBus.EventOptions.MONITOR))
                            .accept(new TestEvent("inner"));
                }
                // Outer pooled slot must still retain its own state after inner dispatch finishes.
                assertEquals(label, signal.variable("label"));
                seen.add("exit:" + label);
            })) {
                bindings.get(new TriggerBus.EventKey(TestEvent.class, TriggerBus.EventOptions.MONITOR))
                        .accept(new TestEvent("outer"));
            }
            assertEquals(List.of("enter:outer", "enter:inner", "exit:inner", "exit:outer"), seen);

            // Recursion depth cap of 16 synchronously and across pre-seeded FrozenSignal hops.
            var count = new AtomicInteger();
            try (var sub = bus.subscribe("test:loop", _ -> {
                count.incrementAndGet();
                bus.publish("test:loop", actor, Map.of(), 1.0);
            })) {
                bus.publish("test:loop", actor, Map.of(), 1.0);
                assertEquals(TriggerBus.MAX_DEPTH, count.get());

                count.set(0);
                var atLimit = new FrozenSignal("test:loop", bus.slotOf("test:loop"), actor, null,
                        Map.of(), Set.of(), Map.of(), 1.0, null, null, (byte) TriggerBus.MAX_DEPTH);
                bus.publish(atLimit);
                assertEquals(0, count.get());
            }

            // Multi-watcher debugger
            var consoleLines = new ArrayList<String>();
            var playerLines = new ArrayList<String>();
            assertFalse(bus.debugger().isActive());
            bus.debugger().watch(TriggerDebugger.CONSOLE, null, "*", consoleLines::add);
            bus.debugger().watch(actorId, actorId, "test:dbg", playerLines::add);
            assertTrue(bus.debugger().isActive());
            try (var sub = bus.subscribe("test:dbg", _ -> {})) {
                bus.publish("test:dbg", actor, Map.of("k", "v"), 1.0);
            }
            assertEquals(1, consoleLines.size());
            assertEquals(1, playerLines.size());
            assertTrue(bus.debugger().unwatch(TriggerDebugger.CONSOLE));
            assertTrue(bus.debugger().isActive());
            assertTrue(bus.debugger().unwatch(actorId));
            assertFalse(bus.debugger().isActive());
        }
    }

    @Test
    void registersAll47VanillaChannelsWithoutCropHarvestInteract() {
        assertEquals(47, VanillaTriggerChannels.ALL_IDS.size());
        assertFalse(VanillaTriggerChannels.ALL_IDS.contains("vanilla:crop_harvest_interact"));
        assertTrue(VanillaTriggerChannels.ALL_IDS.contains("vanilla:crop_harvest"));
        assertTrue(VanillaTriggerChannels.ALL_IDS.contains("vanilla:brew"));
        assertTrue(VanillaTriggerChannels.ALL_IDS.contains("vanilla:statistic"));
        try (var bus = new TriggerBus(null, null, (_, _) -> () -> {})) {
            VanillaTriggerChannels.register(bus.registrar(null), null);
            for (String id : VanillaTriggerChannels.ALL_IDS) {
                assertTrue(bus.isRegistered(id), "Missing channel: " + id);
            }
            assertFalse(bus.isRegistered("vanilla:crop_harvest_interact"));
        }
    }
}
