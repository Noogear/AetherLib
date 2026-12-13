package com.aether.common.cooldown;

import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Expiry;
import java.util.concurrent.ConcurrentMap;

/**
 * Thread-safe per-(subject, actionKey) cooldown manager with atomic acquire/remaining inspection
 * and automatic lazy eviction to prevent unbounded growth on long-running servers.
 */
public final class CooldownManager {

    private static final int DEFAULT_MAX_ENTRIES = 8192;

    private record Key(UUID subject, String action) {
    }

    private final Cache<Key, Long> cache;
    private final ConcurrentMap<Key, Long> expiries;

    public CooldownManager() {
        this(DEFAULT_MAX_ENTRIES);
    }

    public CooldownManager(int maxEntries) {
        cache = Caffeine.newBuilder().maximumSize(Math.max(64, maxEntries))
                .expireAfter(Expiry.<Key, Long>writing((_, deadlineNanos) ->
                        Duration.ofNanos(Math.max(0L, deadlineNanos - System.nanoTime()))))
                .build();
        expiries = cache.asMap();
    }

    public void set(UUID subject, String action, Duration duration) {
        Objects.requireNonNull(duration, "duration");
        setMillis(subject, action, duration.toMillis());
    }

    public void setMillis(UUID subject, String action, long durationMillis) {
        Objects.requireNonNull(subject, "subject");
        Objects.requireNonNull(action, "action");
        if (durationMillis <= 0L) {
            expiries.remove(new Key(subject, action));
            return;
        }
        long deadlineNanos = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(durationMillis);
        expiries.put(new Key(subject, action), deadlineNanos);
    }

    public boolean isOnCooldown(UUID subject, String action) {
        return remainingMillis(subject, action) > 0L;
    }

    public long remainingMillis(UUID subject, String action) {
        Objects.requireNonNull(subject, "subject");
        Objects.requireNonNull(action, "action");
        Key key = new Key(subject, action);
        Long expiryNanos = expiries.get(key);
        if (expiryNanos == null) {
            return 0L;
        }
        long remainingNanos = expiryNanos - System.nanoTime();
        if (remainingNanos <= 0L) {
            expiries.remove(key, expiryNanos);
            return 0L;
        }
        return Math.max(1L, (remainingNanos + 999_999L) / 1_000_000L);
    }

    /**
     * Atomically checks cooldown and starts it if not currently active.
     *
     * @return {@code true} if acquired (not on cooldown), {@code false} if still cooling down
     */
    public boolean tryAcquire(UUID subject, String action, long durationMillis) {
        return tryAcquireRemainingMillis(subject, action, durationMillis) == 0L;
    }

    public boolean tryAcquire(UUID subject, String action, Duration duration) {
        Objects.requireNonNull(duration, "duration");
        return tryAcquireRemainingMillis(subject, action, duration.toMillis()) == 0L;
    }

    /**
     * Atomically checks cooldown and starts it if not currently active.
     *
     * @return {@code 0L} when acquired; otherwise the remaining cooldown in milliseconds ({@code > 0L})
     */
    public long tryAcquireRemainingMillis(UUID subject, String action, long durationMillis) {
        Objects.requireNonNull(subject, "subject");
        Objects.requireNonNull(action, "action");
        if (durationMillis <= 0L) {
            return 0L;
        }
        Key key = new Key(subject, action);
        long nowNanos = System.nanoTime();
        long durationNanos = java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(durationMillis);
        long[] remaining = {0L};
        expiries.compute(key, (_, existing) -> {
            if (existing != null) {
                long diff = existing - nowNanos;
                if (diff > 0L) {
                    remaining[0] = Math.max(1L, (diff + 999_999L) / 1_000_000L);
                    return existing;
                }
            }
            return nowNanos + durationNanos;
        });
        return remaining[0];
    }

    public void clear(UUID subject, String action) {
        Objects.requireNonNull(subject, "subject");
        Objects.requireNonNull(action, "action");
        expiries.remove(new Key(subject, action));
    }

    public void clearSubject(UUID subject) {
        Objects.requireNonNull(subject, "subject");
        expiries.keySet().removeIf(k -> k.subject.equals(subject));
    }

    public void clearAll() {
        expiries.clear();
    }

    public int size() {
        return expiries.size();
    }

    public int purgeExpired() {
        int before = expiries.size();
        cache.cleanUp();
        return Math.max(0, before - expiries.size());
    }
}
