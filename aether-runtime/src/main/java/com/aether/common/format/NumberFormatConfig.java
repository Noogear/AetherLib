package com.aether.common.format;

import java.math.RoundingMode;
import java.util.List;
import java.util.Locale;

/**
 * Immutable configuration for {@link NumberFormatter}, supporting localized compact suffixes
 * (e.g. Western {@code K/M/B/T} base-1000 or East Asian {@code 万/亿/兆} base-10000), precision,
 * rounding mode, currency symbol/placement, and negative number handling.
 */
public record NumberFormatConfig(
        Locale locale,
        boolean compact,
        int precision,
        RoundingMode roundingMode,
        long compactStep,
        List<String> compactSuffixes,
        String currencySymbol,
        boolean currencyPrefix,
        String currencySeparator
) {
    public static final List<String> DEFAULT_WESTERN_SUFFIXES =
            List.of("", "K", "M", "B", "T", "Qa", "Qi", "Sx", "Sp", "Oc");

    public static final List<String> DEFAULT_ZH_SUFFIXES =
            List.of("", "万", "亿", "兆", "京");

    public static final NumberFormatConfig DEFAULT = new NumberFormatConfig(
            Locale.US,
            true,
            2,
            RoundingMode.HALF_UP,
            1_000L,
            DEFAULT_WESTERN_SUFFIXES,
            "$",
            true,
            ""
    );

    public static final NumberFormatConfig ZH_CN = new NumberFormatConfig(
            Locale.SIMPLIFIED_CHINESE,
            true,
            2,
            RoundingMode.HALF_UP,
            10_000L,
            DEFAULT_ZH_SUFFIXES,
            "¥",
            true,
            ""
    );

    public NumberFormatConfig {
        locale = locale != null ? locale : Locale.US;
        precision = Math.max(0, Math.min(8, precision));
        roundingMode = roundingMode != null ? roundingMode : RoundingMode.HALF_UP;
        compactStep = Math.max(10L, compactStep);
        compactSuffixes = (compactSuffixes == null || compactSuffixes.isEmpty())
                ? DEFAULT_WESTERN_SUFFIXES
                : List.copyOf(compactSuffixes);
        currencySymbol = currencySymbol != null ? currencySymbol : "";
        currencySeparator = currencySeparator != null ? currencySeparator : "";
    }
}
