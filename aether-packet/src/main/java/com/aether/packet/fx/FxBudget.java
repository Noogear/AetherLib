package com.aether.packet.fx;

import com.aether.runtime.hub.AetherServiceHub;
import com.aether.text.CuePriority;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 5-tier TPS-adaptive visual/audio cue budget protecting server/region MSPT during large fights.
 * Shared ecosystem-wide via {@link #sharedOrLocal(Plugin)} so multiple Aether plugins respect a
 * single per-tick particle packet budget.
 */
public final class FxBudget {

    public enum LoadTier {
        FULL(1.0, 240, 0),
        HIGH(0.85, 180, 0),
        BALANCED(0.65, 120, 1),
        LOW(0.40, 60, 2),
        CRITICAL(0.20, 20, 3);

        public final double pointScale;
        public final int packetsPerTick;
        public final int minPriorityOrdinal;

        LoadTier(double pointScale, int packetsPerTick, int minPriorityOrdinal) {
            this.pointScale = pointScale;
            this.packetsPerTick = packetsPerTick;
            this.minPriorityOrdinal = minPriorityOrdinal;
        }
    }

    private volatile LoadTier tier = LoadTier.FULL;
    private final AtomicLong currentBucketTick = new AtomicLong(Long.MIN_VALUE);
    private final AtomicInteger spentThisTick = new AtomicInteger(0);

    public static FxBudget sharedOrLocal(Plugin owner) {
        return AetherServiceHub.forPlugin(owner).engine(FxBudget.class, _ -> new FxBudget());
    }

    /** Refreshes the active load tier from Paper's current TPS or MSPT readings (safe off-thread). */
    public void refreshFromServerTps() {
        if (Bukkit.getServer() == null) return;
        try {
            double[] tps = Bukkit.getTPS();
            if (tps != null && tps.length > 0 && Double.isFinite(tps[0]) && tps[0] > 0.0) {
                updateFromTps(tps[0]);
                return;
            }
        } catch (UnsupportedOperationException | NoSuchMethodError ignored) {
        }
        try {
            double mspt = Bukkit.getAverageTickTime();
            if (Double.isFinite(mspt) && mspt > 0.0) {
                updateFromTps(Math.min(20.0, 1000.0 / mspt));
            }
        } catch (UnsupportedOperationException | NoSuchMethodError ignored) {
        }
    }

    public void updateFromTps(double tps) {
        if (tps >= 19.5) tier = LoadTier.FULL;
        else if (tps >= 18.0) tier = LoadTier.HIGH;
        else if (tps >= 16.0) tier = LoadTier.BALANCED;
        else if (tps >= 13.0) tier = LoadTier.LOW;
        else tier = LoadTier.CRITICAL;
    }

    public void setTier(LoadTier tier) {
        this.tier = tier != null ? tier : LoadTier.FULL;
    }

    public LoadTier tier() {
        return tier;
    }

    /** Unified monotonic 50ms server-wide tick bucket (safe across Folia regions). */
    public static long currentBucket() {
        return System.nanoTime() / 50_000_000L;
    }

    public int allocatePoints(CuePriority priority, int requestedPoints) {
        return allocatePoints(priority, requestedPoints, currentBucket());
    }

    /** Attempts to reserve particle packets for the current monotonic tick bucket; returns scaled point count (0 = skip). */
    public int allocatePoints(CuePriority priority, int requestedPoints, long tickStamp) {
        LoadTier active = this.tier;
        if (priority != CuePriority.ESSENTIAL && priority.ordinal() < active.minPriorityOrdinal) {
            return 0;
        }
        long prev = currentBucketTick.get();
        if (tickStamp > prev && currentBucketTick.compareAndSet(prev, tickStamp)) {
            spentThisTick.set(0);
        }
        int scaled = priority == CuePriority.ESSENTIAL
                ? Math.max(1, requestedPoints)
                : Math.max(1, (int) Math.round(requestedPoints * active.pointScale));
        if (priority == CuePriority.ESSENTIAL) {
            spentThisTick.addAndGet(scaled);
            return scaled;
        }
        int after = spentThisTick.addAndGet(scaled);
        if (after > active.packetsPerTick) {
            spentThisTick.addAndGet(-scaled);
            return 0;
        }
        return scaled;
    }
}
