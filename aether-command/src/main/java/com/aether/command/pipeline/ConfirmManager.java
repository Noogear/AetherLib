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

    private record ConfirmKey(String ownerId, UUID senderId, String command) {
    }

    private final ConcurrentHashMap<ConfirmKey, Confirmation> pending = new ConcurrentHashMap<>();
    private final AtomicInteger ops = new AtomicInteger();

    public final class Confirmation {
        private final ConfirmKey key;
        private final long expiresAt;
        private @Nullable Runnable action;

        private Confirmation(ConfirmKey key, long expiresAt) {
            this.key = key;
            this.expiresAt = expiresAt;
        }

        public void onConfirm(@Nullable Runnable action) {
            pending.computeIfPresent(key, (ignored, current) -> {
                if (current == this) {
                    this.action = action;
                }
                return current;
            });
        }

        public void expire() {
            remove(key, this);
        }

        public void run() {
            Runnable[] action = new Runnable[1];
            pending.computeIfPresent(key, (ignored, current) -> {
                if (current != this) {
                    return current;
                }
                action[0] = current.action;
                current.action = null;
                return null;
            });
            if (action[0] != null && expiresAt > System.nanoTime()) {
                action[0].run();
            }
        }
    }

    /**
     * Checks whether the sender has an active unexpired confirmation token for {@code commandInput}.
     * Returns {@code null} when a repeat command consumes the token, or the newly armed token
     * that a native dialog can consume exactly once.
     */
    public @Nullable Confirmation checkOrArm(String ownerId, UUID senderId, String commandInput, int timeoutSeconds) {
        UUID id = senderId != null ? senderId : CONSOLE_UUID;
        ConfirmKey key = new ConfirmKey(ownerId, id, commandInput != null ? commandInput.strip() : "");
        long now = System.nanoTime();
        if ((ops.incrementAndGet() & 127) == 0) {
            pending.forEach((pendingKey, confirmation) -> {
                if (confirmation.expiresAt <= now) {
                    remove(pendingKey, confirmation);
                }
            });
        }
        return pending.compute(key, (ignored, existing) -> {
            if (existing != null) {
                existing.action = null;
            }
            return existing != null && existing.expiresAt > now
                    ? null : new Confirmation(key, now + Math.max(1, timeoutSeconds) * 1_000_000_000L);
        });
    }

    private void remove(ConfirmKey key, Confirmation expected) {
        pending.computeIfPresent(key, (ignored, current) -> {
            if (current == expected) {
                current.action = null;
                return null;
            }
            return current;
        });
    }

    public void clearOwner(String ownerId) {
        pending.forEach((key, confirmation) -> {
            if (key.ownerId().equals(ownerId)) {
                remove(key, confirmation);
            }
        });
    }

    public void clear(UUID senderId) {
        if (senderId == null) {
            return;
        }
        pending.forEach((key, confirmation) -> {
            if (key.senderId().equals(senderId)) {
                remove(key, confirmation);
            }
        });
    }

    public void clearAll() {
        pending.forEach(this::remove);
    }
}
