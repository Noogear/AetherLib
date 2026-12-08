package com.aether.common.math;

/**
 * High-speed precomputed 4096-entry sine/cosine lookup table for render-layer floating animations,
 * orbits, and particle swirls, avoiding repeated {@link Math#sin}/{@link Math#cos} overhead.
 */
public final class FastTrig {

    private static final int TABLE_BITS = 12;
    private static final int TABLE_SIZE = 1 << TABLE_BITS;
    private static final int TABLE_MASK = TABLE_SIZE - 1;
    private static final double TWO_PI = Math.PI * 2.0;
    private static final double RAD_TO_INDEX = TABLE_SIZE / TWO_PI;
    private static final int QUARTER_TURN = TABLE_SIZE >> 2;
    private static final double[] SIN_TABLE = new double[TABLE_SIZE];

    static {
        for (int i = 0; i < TABLE_SIZE; i++) {
            SIN_TABLE[i] = Math.sin((i * TWO_PI) / TABLE_SIZE);
        }
    }

    private FastTrig() {
    }

    public static double sin(double radians) {
        return SIN_TABLE[((int) Math.round(radians * RAD_TO_INDEX)) & TABLE_MASK];
    }

    public static double cos(double radians) {
        return SIN_TABLE[(((int) Math.round(radians * RAD_TO_INDEX)) + QUARTER_TURN) & TABLE_MASK];
    }
}
