package com.aether.common.format;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;

/**
 * Compact human-readable number formatting (e.g. {@code 1.2K}, {@code 3.5M}, {@code 2.4B}, {@code 1.1T})
 * shared across Aether plugins.
 */
public final class NumberFormatUtil {

    private static final BigDecimal THOUSAND = BigDecimal.valueOf(1_000L);
    private static final BigDecimal MILLION = BigDecimal.valueOf(1_000_000L);
    private static final BigDecimal BILLION = BigDecimal.valueOf(1_000_000_000L);
    private static final BigDecimal TRILLION = BigDecimal.valueOf(1_000_000_000_000L);

    private NumberFormatUtil() {
    }

    public static String formatCompact(double value) {
        if (!Double.isFinite(value)) {
            return "0";
        }
        return formatCompact(BigDecimal.valueOf(value));
    }

    public static String formatCompact(long value) {
        return formatCompact(BigDecimal.valueOf(value));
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
            return new DecimalFormat(pattern).format(value);
        } catch (IllegalArgumentException ex) {
            return formatCompact(value);
        }
    }

    private static String stripTrailing(BigDecimal decimal) {
        BigDecimal normalized = decimal.stripTrailingZeros();
        if (normalized.scale() < 0) {
            normalized = normalized.setScale(0, RoundingMode.UNNECESSARY);
        }
        return normalized.toPlainString();
    }
}
