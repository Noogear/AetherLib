package com.aether.trigger.filter;

import com.aether.common.metrics.SlidingWindowCounter;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.jetbrains.annotations.Nullable;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Sliding-window XP cap, pressure threshold decay, per-chunk diminishing returns,
 * stationary AFK damping, and per-target anti-abuse cooldown tracker.
 */
public final class PressureDecayTracker {

    private static final long ONE_MINUTE_MS = 60_000L;

    /** Pressure damping rule: once window volume reaches {@code threshold}, output scales by {@code multiplier}. */
    public record PressureRule(double threshold, long resetAfterMs, double multiplier) {
        public PressureRule {
            threshold = Math.max(1.0, threshold);
            resetAfterMs = Math.max(1_000L, resetAfterMs);
            multiplier = Math.max(0.0, Math.min(1.0, multiplier));
        }
    }

    private static final class LastPos {
        long chunkKey;
        int bx;
        int by;
        int bz;
        int consecutiveHits;
    }

    private record ChunkXpKey(UUID playerId, String bucketKey, long chunkKey) {}
    private record TargetCooldownKey(UUID playerId, String behaviorKey, UUID targetId) {}

    private final ConcurrentHashMap<UUID, ConcurrentHashMap<String, SlidingWindowCounter>> minuteXp = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, ConcurrentHashMap<String, SlidingWindowCounter>> pressureWindows = new ConcurrentHashMap<>();
    private final Cache<ChunkXpKey, SlidingWindowCounter> chunkXp = Caffeine.newBuilder()
            .maximumSize(16_384).expireAfterAccess(Duration.ofMinutes(5)).build();
    private final Cache<TargetCooldownKey, Long> targetCooldowns = Caffeine.newBuilder()
            .maximumSize(65_536).expireAfterWrite(Duration.ofMinutes(2)).build();
    private final ConcurrentHashMap<UUID, LastPos> lastPositions = new ConcurrentHashMap<>();

    private volatile double chunkSoftCapXp = 600.0;
    private volatile double chunkMinMultiplier = 0.25;
    private volatile int stationaryThreshold = 20;
    private volatile double stationaryMultiplier = 0.35;

    /** Computes a world-mixed packed chunk key suitable for {@link #filterXp}. */
    public static long chunkKey(@Nullable UUID worldId, int blockX, int blockZ) {
        long worldMix = 0L;
        if (worldId != null) {
            worldMix = worldId.getMostSignificantBits() ^ Long.rotateLeft(worldId.getLeastSignificantBits(), 17);
        }
        return worldMix ^ ((((long) (blockX >> 4)) << 32) | ((blockZ >> 4) & 0xFFFFFFFFL));
    }

    public void configure(double chunkSoftCapXp, double chunkMinMultiplier, int stationaryThreshold, double stationaryMultiplier) {
        this.chunkSoftCapXp = Math.max(0.0, chunkSoftCapXp);
        this.chunkMinMultiplier = Math.max(0.05, Math.min(1.0, chunkMinMultiplier));
        this.stationaryThreshold = Math.max(0, stationaryThreshold);
        this.stationaryMultiplier = Math.max(0.05, Math.min(1.0, stationaryMultiplier));
    }

    /** Checks and updates per-target anti-abuse cooldown; returns {@code true} if allowed. */
    public boolean tryTargetCooldown(UUID playerId, String behaviorKey, UUID targetId, long cooldownMs, long nowMs) {
        if (cooldownMs <= 0L) return true;
        TargetCooldownKey key = new TargetCooldownKey(playerId, behaviorKey, targetId);
        Long existing = targetCooldowns.getIfPresent(key);
        if (existing != null && nowMs - existing < cooldownMs) {
            return false;
        }
        boolean[] allowed = {false};
        targetCooldowns.asMap().compute(key, (_, prev) -> {
            if (prev != null && nowMs - prev < cooldownMs) {
                return prev;
            }
            allowed[0] = true;
            return nowMs;
        });
        return allowed[0];
    }

    /** Convenience overload without world location (disables chunk and stationary damping). */
    public double filterXp(
            UUID playerId,
            String bucketKey,
            double rawXp,
            double maxXpPerMinute,
            @Nullable PressureRule pressure,
            long nowMs
    ) {
        return filterXp(playerId, bucketKey, rawXp, maxXpPerMinute, pressure, false, 0L, 0, 0, 0, nowMs);
    }

    /** Convenience overload accepting a {@link PressureRule} record. */
    public double filterXp(
            UUID playerId,
            String bucketKey,
            double rawXp,
            double maxXpPerMinute,
            @Nullable PressureRule pressure,
            boolean hasLocation,
            long chunkKey,
            int bx,
            int by,
            int bz,
            long nowMs
    ) {
        if (pressure != null) {
            return filterXp(playerId, bucketKey, rawXp, maxXpPerMinute,
                    pressure.threshold(), pressure.resetAfterMs(), pressure.multiplier(),
                    hasLocation, chunkKey, bx, by, bz, nowMs);
        }
        return filterXp(playerId, bucketKey, rawXp, maxXpPerMinute,
                0.0, 0L, 1.0, hasLocation, chunkKey, bx, by, bz, nowMs);
    }

    /**
     * Evaluates all applicable XP anti-abuse dampers and returns the effective XP award ({@code >= 0}).
     * Primitive location and pressure parameters avoid per-event array/wrapper allocations on hot paths.
     */
    public double filterXp(
            UUID playerId,
            String bucketKey,
            double rawXp,
            double maxXpPerMinute,
            double pressureThreshold,
            long pressureResetAfterMs,
            double pressureMultiplier,
            boolean hasLocation,
            long chunkKey,
            int bx,
            int by,
            int bz,
            long nowMs
    ) {
        if (rawXp <= 0.0) return 0.0;
        double effective = rawXp;

        // 1. Pressure threshold decay
        if (pressureThreshold > 0.0) {
            long winMs = Math.max(6_000L, pressureResetAfterMs);
            SlidingWindowCounter pw = pressureWindows
                    .computeIfAbsent(playerId, _ -> new ConcurrentHashMap<>())
                    .computeIfAbsent(bucketKey, _ -> new SlidingWindowCounter());
            double seen = pw.snapshot(nowMs, winMs).valueDouble();
            if (seen >= pressureThreshold) {
                effective *= Math.max(0.0, Math.min(1.0, pressureMultiplier));
            }
            pw.record(nowMs, winMs, 1L, rawXp);
        }

        // 2. Per-chunk diminishing returns
        if (hasLocation && chunkSoftCapXp > 0.0) {
            ChunkXpKey ck = new ChunkXpKey(playerId, bucketKey, chunkKey);
            SlidingWindowCounter cw = chunkXp.get(ck, _ -> new SlidingWindowCounter());
            double cSeen = cw.snapshot(nowMs, ONE_MINUTE_MS * 3).valueDouble();
            if (cSeen > chunkSoftCapXp) {
                double ratio = Math.max(chunkMinMultiplier, chunkSoftCapXp / cSeen);
                effective *= ratio;
            }
            if (effective > 0.0) cw.record(nowMs, ONE_MINUTE_MS * 3, 1L, effective);
        }

        // 3. Stationary AFK-farm damping
        if (hasLocation && stationaryThreshold > 0) {
            LastPos pos = lastPositions.computeIfAbsent(playerId, _ -> new LastPos());
            int hits;
            synchronized (pos) {
                if (pos.consecutiveHits > 0 && pos.chunkKey == chunkKey
                        && pos.bx == bx && pos.by == by && pos.bz == bz) {
                    hits = ++pos.consecutiveHits;
                } else {
                    pos.chunkKey = chunkKey;
                    pos.bx = bx;
                    pos.by = by;
                    pos.bz = bz;
                    hits = pos.consecutiveHits = 1;
                }
            }
            if (hits > stationaryThreshold) {
                effective *= stationaryMultiplier;
            }
        }

        // 4. Hard per-minute XP cap
        if (maxXpPerMinute > 0.0) {
            SlidingWindowCounter mw = minuteXp
                    .computeIfAbsent(playerId, _ -> new ConcurrentHashMap<>())
                    .computeIfAbsent(bucketKey, _ -> new SlidingWindowCounter());
            double used = mw.snapshot(nowMs, ONE_MINUTE_MS).valueDouble();
            double remaining = Math.max(0.0, maxXpPerMinute - used);
            if (remaining <= 0.0) return 0.0;
            effective = Math.min(effective, remaining);
            if (effective > 0.0) mw.record(nowMs, ONE_MINUTE_MS, 1L, effective);
        }

        return Math.max(0.0, effective);
    }

    public void clearPlayer(UUID playerId) {
        minuteXp.remove(playerId);
        pressureWindows.remove(playerId);
        lastPositions.remove(playerId);
    }

    public void clearAll() {
        minuteXp.clear();
        pressureWindows.clear();
        chunkXp.invalidateAll();
        targetCooldowns.invalidateAll();
        lastPositions.clear();
    }
}
