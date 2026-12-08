package com.aether.economy;

import java.util.Objects;

/**
 * Exact fixed-point 128-bit integer math in minor currency units.
 * Zero {@code BigDecimal} allocation on hot paths.
 */
public final class MoneyMath128 {
    public static final int ONE = 1_000_000;
    public static final int BPS_ONE = 10_000;
    private static final long[] POW10 = {
            1L, 10L, 100L, 1_000L, 10_000L, 100_000L,
            1_000_000L, 10_000_000L, 100_000_000L, 1_000_000_000L
    };

    public enum Rounding { FLOOR, CEIL, HALF_UP }

    private MoneyMath128() {}

    public static long pow10(int scale) {
        if (scale < 0 || scale >= POW10.length) {
            throw new IllegalArgumentException("Unsupported scale: " + scale);
        }
        return POW10[scale];
    }

    public static long multiplyPpm(long amount, long ppm, Rounding rounding) {
        return multiplyDiv(amount, ppm, ONE, rounding);
    }

    public static long multiplyBps(long amount, long bps, Rounding rounding) {
        return multiplyDiv(amount, bps, BPS_ONE, rounding);
    }

    /** Exact signed 128-bit {@code (a * b) / divisor} with explicit rounding and overflow checks. */
    public static long multiplyDiv(long a, long b, long divisor, Rounding rounding) {
        Objects.requireNonNull(rounding, "rounding");
        if (divisor <= 0L) {
            throw new IllegalArgumentException("Divisor must be positive: " + divisor);
        }
        if (a == 0L || b == 0L) {
            return 0L;
        }
        long low = a * b;
        long high = Math.multiplyHigh(a, b);
        long quotient;
        long remainder;
        if (high == (low >> 63)) {
            quotient = low / divisor;
            remainder = low % divisor;
        } else {
            boolean negative = (a < 0L) ^ (b < 0L);
            long ua = a < 0L ? -a : a;
            long ub = b < 0L ? -b : b;
            long uLow = ua * ub;
            long uHigh = Math.unsignedMultiplyHigh(ua, ub);
            long[] qr = divideUnsigned128(uHigh, uLow, divisor);
            long uq = qr[0];
            long ur = qr[1];
            if (!negative) {
                if (uq < 0L) {
                    throw new ArithmeticException("long overflow");
                }
                quotient = uq;
                remainder = ur;
            } else {
                if (Long.compareUnsigned(uq, Long.MIN_VALUE) > 0) {
                    throw new ArithmeticException("long overflow");
                }
                quotient = -uq;
                remainder = -ur;
            }
        }
        return applyRounding(quotient, remainder, divisor, rounding);
    }

    /** Exact scale conversion between minor-unit precisions without BigDecimal. */
    public static long scaleShift(long amount, int fromScale, int toScale, Rounding rounding) {
        Objects.requireNonNull(rounding, "rounding");
        if (fromScale == toScale || amount == 0L) {
            return amount;
        }
        if (toScale > fromScale) {
            return Math.multiplyExact(amount, pow10(toScale - fromScale));
        }
        long factor = pow10(fromScale - toScale);
        return applyRounding(amount / factor, amount % factor, factor, rounding);
    }

    /** Safe finite double-to-minor conversion for legacy Vault v1 callers. */
    public static long fromDouble(double value, int scale, Rounding rounding) {
        Objects.requireNonNull(rounding, "rounding");
        if (!Double.isFinite(value)) {
            throw new ArithmeticException("Non-finite monetary value: " + value);
        }
        double scaled = value * pow10(scale);
        if (!Double.isFinite(scaled)) {
            throw new ArithmeticException("Monetary value overflow: " + value);
        }
        double rounded = switch (rounding) {
            case FLOOR -> Math.floor(scaled);
            case CEIL -> Math.ceil(scaled);
            case HALF_UP -> scaled >= 0.0 ? Math.floor(scaled + 0.5) : Math.ceil(scaled - 0.5);
        };
        if (rounded > (double) Long.MAX_VALUE || rounded < (double) Long.MIN_VALUE) {
            throw new ArithmeticException("Monetary value exceeds long range: " + value);
        }
        return (long) rounded;
    }

    /** Zero-BigDecimal fixed-scale string formatting (e.g. 12345, scale 2 -> "123.45"). */
    public static String formatMinor(long minor, int scale) {
        if (scale == 0) {
            return Long.toString(minor);
        }
        long factor = pow10(scale);
        boolean negative = minor < 0L;
        long absWhole = Math.abs(minor / factor);
        long absFrac = Math.abs(minor % factor);
        StringBuilder sb = new StringBuilder(24);
        if (negative) {
            sb.append('-');
        }
        sb.append(absWhole).append('.');
        String frac = Long.toString(absFrac);
        for (int pad = scale - frac.length(); pad > 0; pad--) {
            sb.append('0');
        }
        sb.append(frac);
        return sb.toString();
    }

    private static long applyRounding(long quotient, long remainder, long divisor, Rounding rounding) {
        if (remainder == 0L) {
            return quotient;
        }
        return switch (rounding) {
            case FLOOR -> remainder < 0L ? Math.decrementExact(quotient) : quotient;
            case CEIL -> remainder > 0L ? Math.incrementExact(quotient) : quotient;
            case HALF_UP -> {
                long absRem = Math.abs(remainder);
                long half = divisor >>> 1;
                boolean roundUp = (divisor & 1L) == 0L ? absRem >= half : absRem > half;
                yield roundUp ? Math.addExact(quotient, Long.signum(remainder)) : quotient;
            }
        };
    }

    /** Exact unsigned 128-by-64 division returning {unsignedQuotient, unsignedRemainder}. */
    private static long[] divideUnsigned128(long uHigh, long uLow, long divisor) {
        if (Long.compareUnsigned(uHigh, divisor) >= 0) {
            throw new ArithmeticException("128-bit division overflow");
        }
        if (uHigh == 0L) {
            return new long[]{Long.divideUnsigned(uLow, divisor), Long.remainderUnsigned(uLow, divisor)};
        }
        long rem = uHigh;
        long quot = 0L;
        for (int bit = 63; bit >= 0; bit--) {
            long carry = rem >>> 63;
            rem = (rem << 1) | ((uLow >>> bit) & 1L);
            if (carry != 0L || Long.compareUnsigned(rem, divisor) >= 0) {
                rem -= divisor;
                quot |= (1L << bit);
            }
        }
        return new long[]{quot, rem};
    }
}
