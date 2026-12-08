package com.aether.common.format;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Compact and exact human-readable number formatting (e.g. {@code 1.2K}, {@code 3.5M}, {@code 2.4B},
 * {@code 1.1T}, up to {@code Oc}) with zero-allocation primitive fast path and thread-local
 * {@link DecimalFormat} caching.
 */
public final class NumberFormatUtil {

    private static final double K = 1_000.0;
    private static final double M = 1_000_000.0;
    private static final double B = 1_000_000_000.0;
    private static final double T = 1_000_000_000_000.0;
    private static final double FAST_PATH_LIMIT = 1e15;

    private static final String[] SUFFIXES = {"", "K", "M", "B", "T", "Qa", "Qi", "Sx", "Sp", "Oc"};
    private static final BigDecimal THOUSAND = BigDecimal.valueOf(1_000L);
    private static final BigInteger THOUSAND_INT = BigInteger.valueOf(1_000L);
    private static final DecimalFormatSymbols US_SYMBOLS = DecimalFormatSymbols.getInstance(Locale.US);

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
        if (abs >= T) return sign + formatUpTo2Decimals(abs / T) + "T";
        if (abs >= B) return sign + formatUpTo2Decimals(abs / B) + "B";
        if (abs >= M) return sign + formatUpTo2Decimals(abs / M) + "M";
        if (abs >= K) return sign + formatUpTo2Decimals(abs / K) + "K";
        return sign + formatUpTo2Decimals(abs);
    }

    public static String formatCompact(long value) {
        if (value == Long.MIN_VALUE) {
            return formatCompact(BigDecimal.valueOf(value));
        }
        return formatCompact((double) value);
    }

    public static String formatCompact(BigInteger value) {
        if (value == null) {
            return "0";
        }
        if (value.abs().compareTo(THOUSAND_INT) < 0) {
            return value.toString();
        }
        return formatCompact(new BigDecimal(value));
    }

    public static String formatCompact(BigDecimal value) {
        if (value == null) {
            return "0";
        }
        BigDecimal abs = value.abs();
        String sign = value.signum() < 0 ? "-" : "";
        int index = 0;
        while (abs.compareTo(THOUSAND) >= 0 && index < SUFFIXES.length - 1) {
            abs = abs.divide(THOUSAND, 4, RoundingMode.DOWN);
            index++;
        }
        return sign + stripTrailing(abs.setScale(2, RoundingMode.DOWN)) + SUFFIXES[index];
    }

    public static String format(double value, NumberFormatConfig config) {
        return NumberFormatter.of(config != null ? config : NumberFormatConfig.DEFAULT).format(value);
    }

    public static String format(BigDecimal value, NumberFormatConfig config) {
        return NumberFormatter.of(config != null ? config : NumberFormatConfig.DEFAULT).format(value);
    }

    public static String formatCurrency(double value, NumberFormatConfig config) {
        return NumberFormatter.of(config != null ? config : NumberFormatConfig.DEFAULT).formatCurrency(value);
    }

    public static String formatExact(BigInteger value) {
        if (value == null) {
            return "0";
        }
        return cachedFormat("#,###").format(value);
    }

    public static String formatMoney(BigDecimal value, boolean compact) {
        if (value == null || value.signum() <= 0) {
            return "0";
        }
        if (compact && value.compareTo(THOUSAND) >= 0) {
            return formatCompact(value);
        }
        BigDecimal normalized = value.stripTrailingZeros();
        return normalized.scale() <= 0
                ? normalized.toPlainString()
                : normalized.setScale(Math.min(2, normalized.scale()), RoundingMode.HALF_UP).toPlainString();
    }

    public static String formatExactMoney(BigDecimal value) {
        if (value == null || value.signum() <= 0) {
            return "0";
        }
        BigDecimal normalized = value.stripTrailingZeros();
        if (normalized.scale() <= 0) {
            return formatExact(normalized.toBigInteger());
        }
        return cachedFormat("#,##0.##").format(normalized.setScale(Math.min(2, normalized.scale()), RoundingMode.HALF_UP));
    }

    public static String formatStandard(double value, String pattern) {
        if (!Double.isFinite(value)) {
            return "0";
        }
        try {
            return cachedFormat(pattern).format(value);
        } catch (IllegalArgumentException ex) {
            return formatCompact(value);
        }
    }

    public static String formatPattern(double value, String pattern) {
        if (!Double.isFinite(value)) {
            return "0.00";
        }
        if (pattern != null && !pattern.isBlank()) {
            try {
                return cachedFormat(pattern).format(value);
            } catch (IllegalArgumentException ignored) {
            }
        }
        return String.format(Locale.ROOT, "%.2f", value);
    }

    private static DecimalFormat cachedFormat(String pattern) {
        Map<String, DecimalFormat> map = FORMAT_CACHE.get();
        DecimalFormat fmt = map.get(pattern);
        if (fmt == null) {
            if (map.size() >= 16) {
                map.clear();
            }
            fmt = new DecimalFormat(pattern, US_SYMBOLS);
            map.put(pattern, fmt);
        }
        return fmt;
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
