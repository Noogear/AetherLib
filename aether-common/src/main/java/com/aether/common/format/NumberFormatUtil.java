package com.aether.common.format;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.util.HashMap;
import java.util.Map;

/**
 * Compact human-readable number formatting (e.g. {@code 1.2K}, {@code 3.5M}, {@code 2.4B}, {@code 1.1T})
 * with zero-allocation primitive fast path and thread-local {@link DecimalFormat} caching.
 */
public final class NumberFormatUtil {

    private static final double K = 1_000.0;
    private static final double M = 1_000_000.0;
    private static final double B = 1_000_000_000.0;
    private static final double T = 1_000_000_000_000.0;
    private static final double FAST_PATH_LIMIT = 1e15;

    private static final BigDecimal THOUSAND = BigDecimal.valueOf(1_000L);
    private static final BigDecimal MILLION = BigDecimal.valueOf(1_000_000L);
    private static final BigDecimal BILLION = BigDecimal.valueOf(1_000_000_000L);
    private static final BigDecimal TRILLION = BigDecimal.valueOf(1_000_000_000_000L);

    private static final ThreadLocal<Map<String, DecimalFormat>> FORMAT_CACHE =
            ThreadLocal.withInitial(() -> new HashMap<>(4));

    private NumberFormatUtil() {
    }

    public static String formatCompact(double value) {
        if (!Double.isFinite(value)) {
            return "0";
        }
        double abs = Math.abs(value);
        if (abs >= FAST_PATH_LIMIT) {
            return formatCompact(BigDecimal.valueOf(value));
        }
        String sign = value < 0.0 ? "-" : "";
        if (abs >= T) {
            return sign + formatUpTo2Decimals(abs / T) + "T";
        }
        if (abs >= B) {
            return sign + formatUpTo2Decimals(abs / B) + "B";
        }
        if (abs >= M) {
            return sign + formatUpTo2Decimals(abs / M) + "M";
        }
        if (abs >= K) {
            return sign + formatUpTo2Decimals(abs / K) + "K";
        }
        return sign + formatUpTo2Decimals(abs);
    }

    public static String formatCompact(long value) {
        if (value == Long.MIN_VALUE) {
            return formatCompact(BigDecimal.valueOf(value));
        }
        return formatCompact((double) value);
    }

    public static String formatCompact(BigDecimal value) {
        if (value == null) {
            return "0";
        }
        BigDecimal abs = value.abs();
        String sign = value.signum() < 0 ? "-" : "";
        if (abs.compareTo(TRILLION) >= 0) {
            return sign + stripTrailing(abs.divide(TRILLION, 2, RoundingMode.HALF_UP)) + "T";
        }
        if (abs.compareTo(BILLION) >= 0) {
            return sign + stripTrailing(abs.divide(BILLION, 2, RoundingMode.HALF_UP)) + "B";
        }
        if (abs.compareTo(MILLION) >= 0) {
            return sign + stripTrailing(abs.divide(MILLION, 2, RoundingMode.HALF_UP)) + "M";
        }
        if (abs.compareTo(THOUSAND) >= 0) {
            return sign + stripTrailing(abs.divide(THOUSAND, 2, RoundingMode.HALF_UP)) + "K";
        }
        return sign + stripTrailing(abs.setScale(2, RoundingMode.HALF_UP));
    }

    public static String formatStandard(double value, String pattern) {
        if (!Double.isFinite(value)) {
            return "0";
        }
        try {
            Map<String, DecimalFormat> map = FORMAT_CACHE.get();
            DecimalFormat fmt = map.get(pattern);
            if (fmt == null) {
                if (map.size() >= 16) {
                    map.clear();
                }
                fmt = new DecimalFormat(pattern);
                map.put(pattern, fmt);
            }
            return fmt.format(value);
        } catch (IllegalArgumentException ex) {
            return formatCompact(value);
        }
    }

    private static String formatUpTo2Decimals(double absVal) {
        long hundredths = Math.round(absVal * 100.0);
        long whole = hundredths / 100L;
        int frac = (int) (hundredths % 100L);
        if (frac == 0) {
            return Long.toString(whole);
        }
        if (frac % 10 == 0) {
            return whole + "." + (frac / 10);
        }
        return frac < 10 ? whole + ".0" + frac : whole + "." + frac;
    }

    private static String stripTrailing(BigDecimal decimal) {
        BigDecimal normalized = decimal.stripTrailingZeros();
        if (normalized.scale() < 0) {
            normalized = normalized.setScale(0, RoundingMode.UNNECESSARY);
        }
        return normalized.toPlainString();
    }
}
