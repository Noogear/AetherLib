package com.aether.hook.placeholder;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ModularPlaceholderBridgeInvalidationTest {

    @Test
    void targetedNamespaceInvalidationDoesNotEvictOtherNamespaces() {
        ModularPlaceholderBridge bridge = new ModularPlaceholderBridge("aethersky", "Aether", "2.0");
        bridge.setOutboundCacheTtlMs(10_000L);

        AtomicInteger bankCalls = new AtomicInteger();
        AtomicInteger islandCalls = new AtomicInteger();
        bridge.registerNamespace("bank", (p, key) -> "B" + bankCalls.incrementAndGet());
        bridge.registerNamespace("island", (p, key) -> "I" + islandCalls.incrementAndGet());

        assertEquals("B1", bridge.resolve(null, "bank_balance"));
        assertEquals("I1", bridge.resolve(null, "island_name"));
        // Cached hits
        assertEquals("B1", bridge.resolve(null, "bank_balance"));
        assertEquals("I1", bridge.resolve(null, "island_name"));

        // Invalidate only bank namespace
        bridge.invalidateGlobal("bank");
        assertEquals("B2", bridge.resolve(null, "bank_balance"));
        assertEquals("I1", bridge.resolve(null, "island_name"), "Unrelated namespace must stay cached");
    }
}
