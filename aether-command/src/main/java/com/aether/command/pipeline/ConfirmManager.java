package com.aether.command.pipeline;

import org.jetbrains.annotations.Nullable;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Lightweight, bounded confirmation state machine supporting repeat-command / clickable-button
 * confirmation windows with automatic expiry eviction.
 */
public final class ConfirmManager {

    private static final UUID CONSOLE_UUID = new UUID(0L, 0L);

    private record ConfirmKey(UUID senderId, String command) {
    }

    private final ConcurrentHashMap<ConfirmKey, Confirmation> pending = new ConcurrentHashMap<>();
    private final AtomicInteger ops = new AtomicInteger();

    public final class Confirmation {
        private final ConfirmKey key;
        private final long expiresAt;

        private Confirmation(ConfirmKey key, long expiresAt) {
            this.key = key;
            this.expiresAt = expiresAt;
        }

        public boolean consume() {
            return pending.remove(key, this) && expiresAt > System.nanoTime();
        }
    }

    /**
     * Checks whether the sender has an active unexpired confirmation token for {@code commandInput}.
     * Returns {@code null} when a repeat command consumes the token, or the newly armed token
     * that a native dialog can consume exactly once.
     */
    public @Nullable Confirmation checkOrArm(UUID senderId, String commandInput, int timeoutSeconds) {
        UUID id = senderId != null ? senderId : CONSOLE_UUID;
        ConfirmKey key = new ConfirmKey(id, commandInput != null ? commandInput.strip() : "");
        long now = System.nanoTime();
        if ((ops.incrementAndGet() & 127) == 0) {
            pending.entrySet().removeIf(e -> e.getValue().expiresAt <= now);
        }
        return pending.compute(key, (ignored, existing) -> existing != null && existing.expiresAt > now
                ? null : new Confirmation(key, now + Math.max(1, timeoutSeconds) * 1_000_000_000L));
    }

    public void clear(UUID senderId) {
        if (senderId == null) {
            return;
        }
        pending.keySet().removeIf(k -> k.senderId.equals(senderId));
    }

    public void clearAll() {
        pending.clear();
    }
}
