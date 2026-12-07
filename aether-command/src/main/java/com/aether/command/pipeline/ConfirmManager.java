package com.aether.command.pipeline;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Expiry;
import org.jetbrains.annotations.Nullable;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ConcurrentMap;

/**
 * Lightweight, bounded confirmation state machine supporting repeat-command / clickable-button
 * confirmation windows with automatic Caffeine expiry eviction.
 */
public final class ConfirmManager {

    private static final UUID CONSOLE_UUID = new UUID(0L, 0L);
    private static final int MAX_PENDING = 8_192;

    private record ConfirmKey(String ownerId, UUID senderId, String command) {
    }

    private final Cache<ConfirmKey, Confirmation> cache = Caffeine.newBuilder()
            .maximumSize(MAX_PENDING)
            .expireAfter(Expiry.<ConfirmKey, Confirmation>writing((_, c) ->
                    Duration.ofNanos(Math.max(0L, c.expiresAt - System.nanoTime()))))
            .build();
    private final ConcurrentMap<ConfirmKey, Confirmation> pending = cache.asMap();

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
        return pending.compute(key, (_, existing) -> {
            if (existing != null) {
                existing.action = null;
            }
            return existing != null && existing.expiresAt > now
                    ? null : new Confirmation(key, now + Math.max(1, timeoutSeconds) * 1_000_000_000L);
        });
    }

    public Confirmation arm(String ownerId, UUID senderId, String commandInput, int timeoutSeconds, Runnable action) {
        var key = new ConfirmKey(ownerId, senderId, commandInput.strip());
        var token = new Confirmation(key, System.nanoTime() + Math.max(1, timeoutSeconds) * 1_000_000_000L);
        token.action = action;
        pending.compute(key, (_, previous) -> {
            if (previous != null) previous.action = null;
            return token;
        });
        return token;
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
