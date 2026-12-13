package com.aether.runtime;

import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

class PlayerSessionFenceTest {

    @Test
    void monotonicEpochAndQuitSaveBarrierPreventStaleLoad() {
        PlayerSessionFence fence = new PlayerSessionFence();
        UUID id = UUID.randomUUID();

        PlayerSessionFence.Claim c1 = fence.claim(id);
        assertTrue(fence.isCurrent(id, c1.epoch()));
        assertTrue(c1.waitBeforeLoad().isDone());

        CompletableFuture<Void> quitSave = new CompletableFuture<>();
        fence.release(id, c1.epoch(), quitSave);
        assertFalse(fence.isCurrent(id, c1.epoch()));
        assertEquals(1, fence.pendingSaveCount());

        PlayerSessionFence.Claim c2 = fence.claim(id);
        assertTrue(c2.epoch() > c1.epoch());
        assertTrue(fence.isCurrent(id, c2.epoch()));
        assertFalse(c2.waitBeforeLoad().isDone());

        quitSave.complete(null);
        assertTrue(c2.waitBeforeLoad().isDone());
        assertEquals(0, fence.pendingSaveCount());

        fence.invalidate(id, c2.epoch());
        assertFalse(fence.isCurrent(id, c2.epoch()));
    }
}
