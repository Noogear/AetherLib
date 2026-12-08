package com.aether.common.format;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Configurable, locale-aware number and currency formatter supporting custom compact bases
 * (e.g. base-1000 {@code K/M/B/T} or base-10000 {@code 万/亿/兆}), arbitrary precision, rounding,
 * negative values, and currency symbol placement.
 */
public final class NumberFormatter {
    private static final ThreadLocal<StringBuilder> SCRATCH = ThreadLocal.withInitial(() -> new StringBuilder(32));
    private static final long[] POW10 = {
            1L, 10L, 100L, 1_000L, 10_000L, 100_000L, 1_000_000L
    };

    private final NumberFormatConfig config;
    private final BigDecimal stepDecimal;
    private final DecimalFormatSymbols symbols;
    private final String groupedPattern;
    private final boolean useAsciiGrouping;

    public NumberFormatter(NumberFormatConfig config) {
        this.config = Objects.requireNonNull(config, "config");
        this.stepDecimal = BigDecimal.valueOf(config.compactStep());
        this.symbols = DecimalFormatSymbols.getInstance(config.locale());
        this.useAsciiGrouping = Locale.ROOT.equals(config.locale()) || Locale.US.equals(config.locale());
        this.groupedPattern = config.precision() <= 0
                ? "#,##0"
                : "#,##0." + "#".repeat(config.precision());
    }

    public static NumberFormatter of(NumberFormatConfig config) {
        return new NumberFormatter(config);
    }

    public NumberFormatConfig config() {
        return config;
    }

    public String format(double value) {
        if (!Double.isFinite(value)) {
            return "0";
        }
        return format(BigDecimal.valueOf(value));
    }

    public String format(long value) {
        return format(BigDecimal.valueOf(value));
    }

    public String format(BigInteger value) {
        if (value == null) {
            return "0";
        }
        return format(new BigDecimal(value));
    }

    public String format(BigDecimal value) {
        if (value == null) {
            return "0";
        }
        if (config.compact()) {
            return formatCompact(value);
        }
        return formatGrouped(value);
    }

    public String formatCompact(double value) {
        if (!Double.isFinite(value)) {
            return "0";
        }
        return formatCompact(BigDecimal.valueOf(value));
    }

    public String formatCompact(BigDecimal value) {
        if (value == null) {
            return "0";
        }
        boolean negative = value.signum() < 0;
        BigDecimal abs = value.abs();
        List<String> suffixes = config.compactSuffixes();
        int idx = 0;
        while (abs.compareTo(stepDecimal) >= 0 && idx < suffixes.size() - 1) {
            abs = abs.divide(stepDecimal, config.precision() + 4, config.roundingMode());
            idx++;
        }
        BigDecimal scaled = abs.setScale(config.precision(), config.roundingMode()).stripTrailingZeros();
        if (scaled.scale() < 0) {
            scaled = scaled.setScale(0, RoundingMode.UNNECESSARY);
        }
        String number = scaled.toPlainString();
        if (symbols.getDecimalSeparator() != '.') {
            number = number.replace('.', symbols.getDecimalSeparator());
        }
        String sign = (negative && scaled.signum() > 0) ? "-" : "";
        return sign + number + suffixes.get(idx);
    }

    public String formatGrouped(BigDecimal value) {
        if (value == null) {
            return "0";
        }
        if (useAsciiGrouping) {
            return formatAsciiGrouped(value);
        }
        DecimalFormat df = new DecimalFormat(groupedPattern, symbols);
        df.setRoundingMode(config.roundingMode());
        return df.format(value);
    }

    private String formatAsciiGrouped(BigDecimal value) {
        BigDecimal rounded = value.setScale(config.precision(), config.roundingMode());
        String digits = rounded.stripTrailingZeros().toPlainString();
        if (rounded.signum() == 0 && value.signum() < 0) return "-0";
        int firstDigit = rounded.signum() < 0 ? 1 : 0;
        int decimalPoint = digits.indexOf('.');
        int integerEnd = decimalPoint < 0 ? digits.length() : decimalPoint;
        int groups = (integerEnd - firstDigit - 1) / 3;
        if (groups == 0) return digits;
        var output = new StringBuilder(digits.length() + groups);
        for (int i = 0; i < integerEnd; i++) {
            if (i > firstDigit && (integerEnd - i) % 3 == 0) output.append(',');
            output.append(digits.charAt(i));
        }
        return output.append(digits, integerEnd, digits.length()).toString();
    }

    /** Zero-BigDecimal fast formatter for minor-unit integer currencies. */
    public String formatMinor(long minor, int scale) {
        if (scale < 0 || scale >= POW10.length) {
            return format(BigDecimal.valueOf(minor, scale));
        }
        if (config.compact()) {
            double step = config.compactStep();
            double val = (double) minor / POW10[scale];
            boolean negative = minor < 0L;
            double abs = Math.abs(val);
            List<String> suffixes = config.compactSuffixes();
            int idx = 0;
            while (abs >= step && idx < suffixes.size() - 1) {
                abs /= step;
                idx++;
            }
            if (idx > 0) {
                return formatCompact(BigDecimal.valueOf(minor, scale));
            }
            String formatted = formatMinorGroupedFast(minor, scale);
            return formatted + suffixes.getFirst();
        }
        if (useAsciiGrouping) {
            return formatMinorGroupedFast(minor, scale);
        }
        return formatGrouped(BigDecimal.valueOf(minor, scale));
    }

    public String formatMinorCurrency(long minor, int scale) {
        boolean negative = minor < 0L;
        long absMinor = minor == Long.MIN_VALUE ? Long.MAX_VALUE : Math.abs(minor);
        String body = minor == Long.MIN_VALUE
                ? format(BigDecimal.valueOf(minor, scale).abs())
                : formatMinor(absMinor, scale);
        return attachCurrency(body, negative && minor != 0L);
    }

    private String formatMinorGroupedFast(long minor, int scale) {
        long factor = POW10[scale];
        boolean negative = minor < 0L;
        long absWhole = Math.abs(minor / factor);
        long absFrac = Math.abs(minor % factor);
        StringBuilder sb = SCRATCH.get();
        sb.setLength(0);
        if (negative) sb.append('-');
        String wholeStr = Long.toString(absWhole);
        int len = wholeStr.length();
        for (int i = 0; i < len; i++) {
            if (i > 0 && (len - i) % 3 == 0) sb.append(',');
            sb.append(wholeStr.charAt(i));
        }
        int precision = Math.min(scale, config.precision());
        if (precision > 0 && absFrac > 0L) {
            int drop = scale - precision;
            long shown = drop > 0 ? absFrac / POW10[drop] : absFrac;
            if (shown > 0L) {
                sb.append('.');
                String fracStr = Long.toString(shown);
                for (int pad = precision - fracStr.length(); pad > 0; pad--) sb.append('0');
                int end = fracStr.length();
                while (end > 1 && fracStr.charAt(end - 1) == '0') end--;
                sb.append(fracStr, 0, end);
            }
        }
        return sb.toString();
    }

    public String formatCurrency(double value) {
        if (!Double.isFinite(value)) {
            return attachCurrency("0", false);
        }
        return formatCurrency(BigDecimal.valueOf(value));
    }

    public String formatCurrency(BigDecimal value) {
        if (value == null) {
            return attachCurrency("0", false);
        }
        boolean negative = value.signum() < 0;
        String formatted = format(value.abs());
        return attachCurrency(formatted, negative && value.abs().signum() > 0);
    }

    private String attachCurrency(String absFormatted, boolean negative) {
        String sym = config.currencySymbol();
        String sep = config.currencySeparator();
        String sign = negative ? "-" : "";
        if (sym.isEmpty()) {
            return sign + absFormatted;
        }
        return config.currencyPrefix()
                ? sign + sym + sep + absFormatted
                : sign + absFormatted + sep + sym;
    }
}
