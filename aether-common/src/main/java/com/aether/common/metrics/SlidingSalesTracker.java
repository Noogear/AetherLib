package com.aether.common.metrics;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Arrays;

/**
 * Zero-GC fixed-size 60-bucket ring buffer tracking recent sales revenue and sold item counts
 * over a configurable sliding time window (shared between AetherChests and AetherMinions).
 */
public final class SlidingSalesTracker {

    public static final int BUCKET_COUNT = 60;
    public static final long REVENUE_SCALE = 10_000L;
    private static final BigDecimal SCALE_DECIMAL = BigDecimal.valueOf(REVENUE_SCALE);
    private static final BigDecimal MAX_SAFE_DECIMAL = BigDecimal.valueOf(Long.MAX_VALUE / (BUCKET_COUNT * 2L));

    private final long[] epochs = new long[BUCKET_COUNT];
    private final long[] revenueScaled = new long[BUCKET_COUNT];
    private final long[] itemCounts = new long[BUCKET_COUNT];

    private long bucketDurationMs = -1L;

    public synchronized void record(long nowMs, long windowMillis, int soldItems, double revenue) {
        if (soldItems <= 0 || !Double.isFinite(revenue) || revenue <= 0.0) {
            return;
        }
        record(nowMs, windowMillis, soldItems, BigDecimal.valueOf(revenue));
    }

    public synchronized void record(long nowMs, long windowMillis, int soldItems, BigDecimal revenue) {
        if (soldItems <= 0 || revenue == null || revenue.signum() <= 0) {
            return;
        }
        long bucketMs = computeBucketDurationMs(windowMillis);
        if (this.bucketDurationMs != bucketMs) {
            Arrays.fill(epochs, 0L);
            Arrays.fill(revenueScaled, 0L);
            Arrays.fill(itemCounts, 0L);
            this.bucketDurationMs = bucketMs;
        }

        long epoch = Math.floorDiv(nowMs, bucketMs);
        int idx = (int) Math.floorMod(epoch, BUCKET_COUNT);
        if (epochs[idx] != epoch) {
            epochs[idx] = epoch;
            revenueScaled[idx] = 0L;
            itemCounts[idx] = 0L;
        }
        revenueScaled[idx] = saturatingAdd(revenueScaled[idx], toScaledRevenue(revenue));
        itemCounts[idx] = saturatingAdd(itemCounts[idx], soldItems);
    }

    public synchronized WindowStats snapshot(long nowMs, long windowMillis) {
        long bucketMs = computeBucketDurationMs(windowMillis);
        if (this.bucketDurationMs != bucketMs) {
            return WindowStats.EMPTY;
        }
        long currentEpoch = Math.floorDiv(nowMs, bucketMs);
        long minEpoch = currentEpoch - BUCKET_COUNT + 1L;
        long totalScaled = 0L;
        long totalItems = 0L;
        for (int i = 0; i < BUCKET_COUNT; i++) {
            long e = epochs[i];
            if (e >= minEpoch && e <= currentEpoch) {
                totalScaled = saturatingAdd(totalScaled, revenueScaled[i]);
                totalItems = saturatingAdd(totalItems, itemCounts[i]);
            }
        }
        BigDecimal totalRevenue = BigDecimal.valueOf(totalScaled).divide(SCALE_DECIMAL, 4, RoundingMode.HALF_UP);
        return new WindowStats(totalItems, totalRevenue);
    }

    public synchronized void reset() {
        Arrays.fill(epochs, 0L);
        Arrays.fill(revenueScaled, 0L);
        Arrays.fill(itemCounts, 0L);
        bucketDurationMs = -1L;
    }

    private static long computeBucketDurationMs(long windowMillis) {
        long clamped = Math.max(BUCKET_COUNT * 100L, windowMillis);
        return Math.max(1L, clamped / BUCKET_COUNT);
    }

    private static long toScaledRevenue(BigDecimal revenue) {
        BigDecimal scaled = revenue.multiply(SCALE_DECIMAL).setScale(0, RoundingMode.HALF_UP);
        if (scaled.compareTo(MAX_SAFE_DECIMAL) >= 0) {
            return MAX_SAFE_DECIMAL.longValue();
        }
        return Math.max(0L, scaled.longValue());
    }

    private static long saturatingAdd(long a, long b) {
        long r = a + b;
        if (((a ^ r) & (b ^ r)) < 0L) {
            return Long.MAX_VALUE;
        }
        return r;
    }

    public record WindowStats(long soldItems, BigDecimal revenue) {
        public static final WindowStats EMPTY = new WindowStats(0L, BigDecimal.ZERO);

        public double revenueDouble() {
            return revenue.doubleValue();
        }
    }
}
