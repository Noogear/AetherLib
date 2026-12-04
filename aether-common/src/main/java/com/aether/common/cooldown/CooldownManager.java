package com.aether.common.cooldown;

import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Thread-safe per-(subject, actionKey) cooldown manager with atomic acquire/remaining inspection
 * and automatic lazy eviction to prevent unbounded growth on long-running servers.
 */
public final class CooldownManager {

    private static final int DEFAULT_MAX_ENTRIES = 8192;
    private static final int SWEEP_INTERVAL_MASK = 255;

    private record Key(UUID subject, String action) {
    }

    private final ConcurrentHashMap<Key, Long> expiries = new ConcurrentHashMap<>();
    private final AtomicInteger writeCounter = new AtomicInteger();
    private final int maxEntries;

    public CooldownManager() {
        this(DEFAULT_MAX_ENTRIES);
    }

    public CooldownManager(int maxEntries) {
        this.maxEntries = Math.max(64, maxEntries);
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
        long now = System.currentTimeMillis();
        maybeEvict(now);
        expiries.put(new Key(subject, action), now + durationMillis);
    }

    public boolean isOnCooldown(UUID subject, String action) {
        return remainingMillis(subject, action) > 0L;
    }

    public long remainingMillis(UUID subject, String action) {
        Objects.requireNonNull(subject, "subject");
        Objects.requireNonNull(action, "action");
        Key key = new Key(subject, action);
        Long expiry = expiries.get(key);
        if (expiry == null) {
            return 0L;
        }
        long remaining = expiry - System.currentTimeMillis();
        if (remaining <= 0L) {
            expiries.remove(key, expiry);
            return 0L;
        }
        return remaining;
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
        long now = System.currentTimeMillis();
        maybeEvict(now);
        long[] remaining = {0L};
        expiries.compute(key, (k, existing) -> {
            if (existing != null && existing > now) {
                remaining[0] = existing - now;
                return existing;
            }
            return now + durationMillis;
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
        long now = System.currentTimeMillis();
        int before = expiries.size();
        expiries.entrySet().removeIf(e -> e.getValue() <= now);
        return Math.max(0, before - expiries.size());
    }

    private void maybeEvict(long now) {
        if ((writeCounter.incrementAndGet() & SWEEP_INTERVAL_MASK) == 0 || expiries.size() >= maxEntries) {
            expiries.entrySet().removeIf(e -> e.getValue() <= now);
        }
    }
}
