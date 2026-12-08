package com.aether.common.metrics;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Arrays;

/**
 * Zero-GC fixed-size 60-bucket ring buffer tracking a generic integer count and 4-decimal
 * fixed-point aggregate value over a configurable sliding time window.
 */
public final class SlidingWindowCounter {

    public static final int BUCKET_COUNT = 60;
    public static final long VALUE_SCALE = 10_000L;
    private static final long MAX_SAFE_LONG = Long.MAX_VALUE / (BUCKET_COUNT * 2L);
    private static final BigDecimal SCALE_DECIMAL = BigDecimal.valueOf(VALUE_SCALE);
    private static final BigDecimal MAX_SAFE_DECIMAL = BigDecimal.valueOf(MAX_SAFE_LONG);

    private final long[] epochs = new long[BUCKET_COUNT];
    private final long[] scaledValues = new long[BUCKET_COUNT];
    private final long[] counts = new long[BUCKET_COUNT];

    private long bucketDurationMs = -1L;

    public synchronized void record(long nowMs, long windowMillis, long count, double value) {
        if (count <= 0L || !Double.isFinite(value) || value <= 0.0) {
            return;
        }
        double prod = value * VALUE_SCALE;
        long scaled = prod >= (double) MAX_SAFE_LONG ? MAX_SAFE_LONG : Math.max(0L, Math.round(prod));
        recordScaled(nowMs, windowMillis, count, scaled);
    }

    public synchronized void record(long nowMs, long windowMillis, long count, BigDecimal value) {
        if (count <= 0L || value == null || value.signum() <= 0) {
            return;
        }
        recordScaled(nowMs, windowMillis, count, toScaledValue(value));
    }

    private void recordScaled(long nowMs, long windowMillis, long count, long scaledValue) {
        long bucketMs = computeBucketDurationMs(windowMillis);
        if (this.bucketDurationMs != bucketMs) {
            Arrays.fill(epochs, 0L);
            Arrays.fill(scaledValues, 0L);
            Arrays.fill(counts, 0L);
            this.bucketDurationMs = bucketMs;
        }

        long epoch = Math.floorDiv(nowMs, bucketMs);
        int idx = (int) Math.floorMod(epoch, BUCKET_COUNT);
        if (epochs[idx] != epoch) {
            epochs[idx] = epoch;
            scaledValues[idx] = 0L;
            counts[idx] = 0L;
        }
        scaledValues[idx] = saturatingAdd(scaledValues[idx], scaledValue);
        counts[idx] = saturatingAdd(counts[idx], count);
    }

    /**
     * Zero-allocation window query writing {@code out[0] = scaledValue} and {@code out[1] = count}.
     */
    public synchronized void queryWindow(long nowMs, long windowMillis, long[] out) {
        long bucketMs = computeBucketDurationMs(windowMillis);
        if (this.bucketDurationMs <= 0L || this.bucketDurationMs != bucketMs) {
            out[0] = 0L;
            out[1] = 0L;
            return;
        }
        long currentEpoch = Math.floorDiv(nowMs, bucketMs);
        long minEpoch = currentEpoch - BUCKET_COUNT + 1L;
        long totalValue = 0L;
        long totalCount = 0L;
        for (int i = 0; i < BUCKET_COUNT; i++) {
            long e = epochs[i];
            if (e >= minEpoch && e <= currentEpoch) {
                totalValue = saturatingAdd(totalValue, scaledValues[i]);
                totalCount = saturatingAdd(totalCount, counts[i]);
            }
        }
        out[0] = totalValue;
        out[1] = totalCount;
    }

    public synchronized WindowStats snapshot(long nowMs, long windowMillis) {
        long[] out = new long[2];
        queryWindow(nowMs, windowMillis, out);
        if (out[0] == 0L && out[1] == 0L) {
            return WindowStats.EMPTY;
        }
        return new WindowStats(out[1], fromScaledValue(out[0]));
    }

    public synchronized void reset() {
        Arrays.fill(epochs, 0L);
        Arrays.fill(scaledValues, 0L);
        Arrays.fill(counts, 0L);
        bucketDurationMs = -1L;
    }

    public static BigDecimal fromScaledValue(long scaled) {
        if (scaled <= 0L) {
            return BigDecimal.ZERO;
        }
        return BigDecimal.valueOf(scaled, 4);
    }

    public static long toScaledValue(BigDecimal value) {
        if (value == null || value.signum() <= 0) {
            return 0L;
        }
        BigDecimal scaled = value.multiply(SCALE_DECIMAL).setScale(0, RoundingMode.HALF_UP);
        if (scaled.compareTo(MAX_SAFE_DECIMAL) >= 0) {
            return MAX_SAFE_DECIMAL.longValue();
        }
        return Math.max(0L, scaled.longValue());
    }

    private static long computeBucketDurationMs(long windowMillis) {
        long clamped = Math.max(BUCKET_COUNT * 100L, windowMillis);
        return Math.max(1L, clamped / BUCKET_COUNT);
    }

    private static long saturatingAdd(long a, long b) {
        long r = a + b;
        if (((a ^ r) & (b ^ r)) < 0L) {
            return Long.MAX_VALUE;
        }
        return r;
    }

    public record WindowStats(long count, BigDecimal value) {
        public static final WindowStats EMPTY = new WindowStats(0L, BigDecimal.ZERO);

        public double valueDouble() {
            return value.doubleValue();
        }
    }
}
