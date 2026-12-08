package com.aether.hook.skin;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.*;

class SkinSingleFlightTest {
    @Test
    void callersShareTheLoadAndCanCancelIndependently() {
        var pending = new ConcurrentHashMap<String, CompletableFuture<String>>();
        var load = new CompletableFuture<String>();
        var first = SkinService.singleFlight(pending, "player", () -> load);
        var second = SkinService.singleFlight(pending, "player", () -> fail("Duplicate profile lookup"));

        assertTrue(first.cancel(false));
        assertFalse(load.isCancelled());
        load.complete("skin");

        assertEquals("skin", second.join());
        assertTrue(pending.isEmpty());
        assertEquals("updated", SkinService.singleFlight(pending, "player",
                () -> CompletableFuture.completedFuture("updated")).join());
    }
}
