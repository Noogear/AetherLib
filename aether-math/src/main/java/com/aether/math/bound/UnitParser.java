package com.aether.math.bound;

import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-JVM human-unit and expression normalizer converting shorthand scalars and syntax
 * ({@code 500ms}, {@code 80t}, {@code 4s}, {@code 2m}, {@code 15%}, {@code 6~9}, kebab-case
 * identifiers) into canonical {@code aether-math} expressions.
 */
public final class UnitParser {

    private static final Pattern DURATION_SCALAR = Pattern.compile(
            "^\\s*([+-]?\\d+(?:\\.\\d+)?)\\s*(ms|t|ticks?|s|sec|m|min|h)?\\s*$",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern INLINE_RANGE = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*~\\s*(\\d+(?:\\.\\d+)?)");
    private static final Pattern INLINE_PERCENT = Pattern.compile("(?<![\\w.])(\\d+(?:\\.\\d+)?)%");
    private static final Pattern INLINE_TIME = Pattern.compile("(?<![\\w.])(\\d+(?:\\.\\d+)?)(ms|t|s|m|h)(?![\\w.])");
    private static final Pattern KEBAB_IDENT = Pattern.compile("(?<![\\w.])([a-zA-Z_][a-zA-Z0-9_]*(?:-[a-zA-Z_][a-zA-Z0-9_]*)+)(?![\\w.])");

    private UnitParser() {}

    /**
     * Parses a duration scalar into server ticks (20 ticks/s).
     * Plain numbers without suffix are interpreted as ticks unless {@code defaultSeconds} is true.
     */
    public static long parseTicks(@Nullable Object raw, long fallback, boolean defaultSeconds) {
        if (raw == null) return fallback;
        if (raw instanceof Number n) {
            double v = n.doubleValue();
            return Math.max(0L, Math.round(defaultSeconds ? v * 20.0 : v));
        }
        String text = raw.toString().trim();
        if (text.isEmpty()) return fallback;
        Matcher m = DURATION_SCALAR.matcher(text);
        if (!m.matches()) {
            throw new IllegalArgumentException("Invalid duration: '" + raw + "' (expected e.g. 500ms, 80t, 4s, 2m)");
        }
        double num = Double.parseDouble(m.group(1));
        String unit = m.group(2);
        if (unit == null) {
            return Math.max(0L, Math.round(defaultSeconds ? num * 20.0 : num));
        }
        return Math.max(0L, Math.round(toTicksDouble(num, unit)));
    }

    public static long parseMillis(@Nullable Object raw, long fallback) {
        if (raw == null) return fallback;
        if (raw instanceof Number n) {
            return Math.max(0L, Math.round(n.doubleValue()));
        }
        String text = raw.toString().trim();
        if (text.isEmpty()) return fallback;
        Matcher m = DURATION_SCALAR.matcher(text);
        if (!m.matches()) {
            throw new IllegalArgumentException("Invalid duration: '" + raw + "'");
        }
        double num = Double.parseDouble(m.group(1));
        String unit = m.group(2);
        if (unit == null) return Math.max(0L, Math.round(num));
        return Math.max(0L, Math.round(switch (unit.toLowerCase(Locale.ROOT)) {
            case "ms" -> num;
            case "t", "tick", "ticks" -> num * 50.0;
            case "s", "sec" -> num * 1000.0;
            case "m", "min" -> num * 60_000.0;
            case "h" -> num * 3_600_000.0;
            default -> num;
        }));
    }

    public static double toTicksDouble(double num, String unit) {
        return switch (unit.toLowerCase(Locale.ROOT)) {
            case "ms" -> num / 50.0;
            case "t", "tick", "ticks" -> num;
            case "s", "sec" -> num * 20.0;
            case "m", "min" -> num * 1200.0;
            case "h" -> num * 72_000.0;
            default -> num;
        };
    }

    public static boolean looksLikePercentage(@Nullable String raw) {
        return raw != null && raw.indexOf('%') >= 0 && INLINE_PERCENT.matcher(raw).find();
    }

    public static boolean looksLikeTime(@Nullable String raw) {
        return raw != null && INLINE_TIME.matcher(raw).find();
    }

    public static String normalizeVarName(String raw) {
        return raw.trim().toLowerCase(Locale.ROOT).replace('-', '_');
    }

    /**
     * Rewrites generic expression sugar ({@code a~b}, {@code 15%}, inline time units, kebab-case identifiers)
     * into a clean {@code aether-math} expression string.
     */
    public static String normalizeFormula(@Nullable String raw, boolean convertTimeToTicks) {
        return normalizeFormula(raw, convertTimeToTicks, null);
    }

    /**
     * Rewrites domain call-sugar via {@code preRewriter} (if supplied) followed by standard range,
     * percentage, time-unit, and kebab-case normalizations.
     */
    public static String normalizeFormula(
            @Nullable String raw,
            boolean convertTimeToTicks,
            @Nullable UnaryOperator<String> preRewriter
    ) {
        if (raw == null || raw.isBlank()) {
            return "0";
        }
        String out = raw.trim();
        if (preRewriter != null) {
            out = preRewriter.apply(out);
        }

        if (out.indexOf('~') >= 0) {
            out = INLINE_RANGE.matcher(out).replaceAll("rand($1, $2)");
        }

        if (out.indexOf('%') >= 0) {
            Matcher pct = INLINE_PERCENT.matcher(out);
            if (pct.find()) {
                StringBuilder pctBuf = new StringBuilder(out.length() + 8);
                do {
                    double v = Double.parseDouble(pct.group(1)) / 100.0;
                    pct.appendReplacement(pctBuf, Double.toString(v));
                } while (pct.find());
                pct.appendTail(pctBuf);
                out = pctBuf.toString();
            }
        }

        if (convertTimeToTicks) {
            Matcher tm = INLINE_TIME.matcher(out);
            if (tm.find()) {
                StringBuilder tmBuf = new StringBuilder(out.length() + 8);
                do {
                    double num = Double.parseDouble(tm.group(1));
                    double ticks = toTicksDouble(num, tm.group(2));
                    tm.appendReplacement(tmBuf, Double.toString(ticks));
                } while (tm.find());
                tm.appendTail(tmBuf);
                out = tmBuf.toString();
            }
        }

        if (out.indexOf('-') >= 0) {
            Matcher kebab = KEBAB_IDENT.matcher(out);
            if (kebab.find()) {
                StringBuilder kbBuf = new StringBuilder(out.length());
                do {
                    kebab.appendReplacement(kbBuf, kebab.group(1).replace('-', '_'));
                } while (kebab.find());
                kebab.appendTail(kbBuf);
                out = kbBuf.toString();
            }
        }
        return out;
    }

    /**
     * Fast-path helper rewriting DSL function calls matched by {@code pattern} (capture group 1 = key)
     * into synthetic flat variable names {@code prefix + normalizedKey}.
     */
    public static String rewriteNamedCall(String input, Pattern pattern, String prefix) {
        if (input.indexOf('(') < 0) return input;
        Matcher m = pattern.matcher(input);
        if (!m.find()) return input;
        StringBuilder sb = new StringBuilder(input.length() + 16);
        do {
            String key = m.group(1).toLowerCase(Locale.ROOT).replace('-', '_').replace('.', '_');
            m.appendReplacement(sb, prefix + key);
        } while (m.find());
        m.appendTail(sb);
        return sb.toString();
    }
}
