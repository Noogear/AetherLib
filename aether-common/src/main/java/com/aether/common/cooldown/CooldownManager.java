package com.aether.common.cooldown;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe per-(subject, actionKey) cooldown manager with lazy expiration and periodic sweep.
 */
public final class CooldownManager {

    private record Key(UUID subject, String action) {
    }

    private final ConcurrentHashMap<Key, Long> expiries = new ConcurrentHashMap<>();

    public void set(UUID subject, String action, Duration duration) {
        setMillis(subject, action, duration.toMillis());
    }

    public void setMillis(UUID subject, String action, long durationMillis) {
        if (durationMillis <= 0L) {
            expiries.remove(new Key(subject, action));
            return;
        }
        expiries.put(new Key(subject, action), System.currentTimeMillis() + durationMillis);
    }

    public boolean isOnCooldown(UUID subject, String action) {
        return remainingMillis(subject, action) > 0L;
    }

    public long remainingMillis(UUID subject, String action) {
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
        if (durationMillis <= 0L) {
            return true;
        }
        Key key = new Key(subject, action);
        long now = System.currentTimeMillis();
        boolean[] acquired = {false};
        expiries.compute(key, (k, existing) -> {
            if (existing != null && existing > now) {
                return existing;
            }
            acquired[0] = true;
            return now + durationMillis;
        });
        return acquired[0];
    }

    public void clear(UUID subject, String action) {
        expiries.remove(new Key(subject, action));
    }

    public void clearSubject(UUID subject) {
        expiries.keySet().removeIf(k -> k.subject.equals(subject));
    }

    public int purgeExpired() {
        long now = System.currentTimeMillis();
        int before = expiries.size();
        expiries.entrySet().removeIf(e -> e.getValue() <= now);
        return Math.max(0, before - expiries.size());
    }
}
