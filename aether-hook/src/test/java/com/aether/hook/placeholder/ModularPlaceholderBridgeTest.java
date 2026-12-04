package com.aether.hook.placeholder;

import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ModularPlaceholderBridgeTest {

    @Test
    void dispatchesNamespacesInO1FallsBackToRootAndSupportsMultiSegment() throws Exception {
        ModularPlaceholderBridge bridge = new ModularPlaceholderBridge("aethersky", "Aether", "1.0");
        bridge.setRootResolver((player, key) -> "root:" + key);

        AutoCloseable levelHandle = bridge.registerNamespace("level", (p, sub) -> "lvl-" + sub);
        assertEquals("lvl-value", bridge.resolve(null, "level_value"));
        assertEquals("root:island_name", bridge.resolve(null, "island_name"));

        AutoCloseable levelTopHandle = bridge.registerNamespace("level_top", (p, sub) -> "top-" + sub);
        assertEquals("lvl-value", bridge.resolve(null, "level_value"));
        assertEquals("top-1", bridge.resolve(null, "level_top_1"));

        levelHandle.close();
        assertEquals("root:level_value", bridge.resolve(null, "level_value"));
        assertEquals("top-1", bridge.resolve(null, "level_top_1"));

        levelTopHandle.close();
        assertTrue(bridge.registeredNamespaces().isEmpty());
    }

    @Test
    void supportsRelationalPlaceholdersOutboundCacheAndDocs() throws Exception {
        ModularPlaceholderBridge bridge = new ModularPlaceholderBridge("aethersky", "Aether", "1.0");
        bridge.registerPlaceholderDocs(List.of("%aethersky_level%", "%rel_aethersky_relation%"));
        assertEquals(2, bridge.registeredPlaceholderDocs().size());

        AtomicInteger calls = new AtomicInteger();
        bridge.registerCachedNamespace("heavy", 5_000L, (p, sub) -> "val-" + calls.incrementAndGet());

        Player alice = mockPlayer(UUID.randomUUID(), "Alice");
        Player bob = mockPlayer(UUID.randomUUID(), "Bob");

        assertEquals("val-1", bridge.resolve(alice, "heavy_stat"));
        assertEquals("val-1", bridge.resolve(alice, "heavy_stat"));
        assertEquals(1, calls.get());

        bridge.invalidatePlayerCache(alice.getUniqueId());
        assertEquals("val-2", bridge.resolve(alice, "heavy_stat"));
        assertEquals(2, calls.get());

        // Per-player cache isolation: overflowing Alice's bucket must never evict Bob's cached entries
        bridge.setOutboundCacheTtlMs(5_000L);
        AtomicInteger bobCalls = new AtomicInteger();
        bridge.registerNamespace("iso", (p, sub) -> p.getName() + ":" + sub + ":" + bobCalls.incrementAndGet());
        assertEquals("Bob:home:1", bridge.resolve(bob, "iso_home"));
        for (int i = 0; i < 160; i++) {
            bridge.resolve(alice, "iso_k" + i);
        }
        assertEquals("Bob:home:1", bridge.resolve(bob, "iso_home"));

        // Relational outbound caching & viewer invalidation
        AtomicInteger relCalls = new AtomicInteger();
        bridge.setRootRelationalResolver((v, t, k) -> v.getName() + ":" + t.getName() + ":" + k + ":" + relCalls.incrementAndGet());
        AutoCloseable relNs = bridge.registerRelationalNamespace("island", (v, t, sub) -> "island-" + sub);
        assertEquals("island-same", bridge.resolveRelational(alice, bob, "island_same"));
        assertEquals("Alice:Bob:role:1", bridge.resolveRelational(alice, bob, "role"));
        assertEquals("Alice:Bob:role:1", bridge.resolveRelational(alice, bob, " ROLE "));
        assertEquals(1, relCalls.get());
        bridge.invalidatePlayerCache(alice.getUniqueId());
        assertEquals("Alice:Bob:role:2", bridge.resolveRelational(alice, bob, "role"));
        assertEquals(2, relCalls.get());
        bridge.setRelationalCacheTtlMs(0L);
        assertEquals("Alice:Bob:role:3", bridge.resolveRelational(alice, bob, "role"));
        assertEquals("Alice:Bob:role:4", bridge.resolveRelational(alice, bob, "role"));
        relNs.close();

        assertFalse(LockFreePapiEngine.instance().isAvailable());
        assertEquals(0L, LockFreePapiEngine.instance().generation());
    }

    private static Player mockPlayer(UUID uuid, String name) {
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> uuid;
                    case "getName" -> name;
                    case "getPlayer" -> proxy;
                    case "isOnline" -> true;
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> uuid.hashCode();
                    default -> null;
                }
        );
    }
}
