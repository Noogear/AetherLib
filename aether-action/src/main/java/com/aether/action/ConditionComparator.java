package com.aether.action;

import org.jetbrains.annotations.Nullable;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.IntPredicate;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import static com.aether.action.ConditionTokenizer.*;

/**
 * Comparison, membership ({@code in}), substring ({@code contains}), regex ({@code matches}),
 * and truthiness evaluators for compiled {@link ConditionExpr} nodes.
 */
public final class ConditionComparator {

    public enum Op {
        GE(">=", cmp -> cmp >= 0, false, false),
        LE("<=", cmp -> cmp <= 0, false, false),
        EQ("==", cmp -> cmp == 0, true, false),
        NE("!=", cmp -> cmp != 0, true, true),
        GT(">", cmp -> cmp > 0, false, false),
        LT("<", cmp -> cmp < 0, false, false);

        private final String symbol;
        private final IntPredicate predicate;
        private final boolean equality;
        private final boolean negateEquality;

        Op(String symbol, IntPredicate predicate, boolean equality, boolean negateEquality) {
            this.symbol = symbol;
            this.predicate = predicate;
            this.equality = equality;
            this.negateEquality = negateEquality;
        }

        public String symbol() { return symbol; }
        public boolean testCompare(int cmp) { return predicate.test(cmp); }
        public boolean isEquality() { return equality; }
        public boolean isNegateEquality() { return negateEquality; }
    }

    static final List<Op> ORDERED_OPS = List.of(Op.GE, Op.LE, Op.EQ, Op.NE, Op.GT, Op.LT);
    private static final Set<String> FALSY_VALUES = Set.of("0", "no", "off", "null", "false");

    private ConditionComparator() {}

    static ConditionExpr compileIn(String leftRaw, String rightRaw) {
        String cleaned = stripQuotes(rightRaw);
        if (cleaned.startsWith("[") && cleaned.endsWith("]")) {
            cleaned = cleaned.substring(1, cleaned.length() - 1);
        }
        Set<String> itemSet = new HashSet<>();
        for (String token : cleaned.split(",")) {
            String t = stripQuotes(token.trim()).toLowerCase(Locale.ROOT);
            if (!t.isEmpty()) itemSet.add(t);
        }
        if (itemSet.isEmpty()) return ConditionExpr.ALWAYS_FALSE;
        Set<String> items = Set.copyOf(itemSet);
        String[] itemArray = items.toArray(String[]::new);
        String braceKey = extractVariableLookupKey(leftRaw.trim());
        if (braceKey != null) {
            var left = ConditionParser.compileBraceString(braceKey, leftRaw.trim());
            return ctx -> {
                Object raw = ctx.rawVariable(braceKey);
                if (raw != null) return matchesRawSet(raw, items, itemArray);
                String lv = left.apply(ctx);
                return lv != null && containsNormalized(items, lv);
            };
        }
        var left = ConditionParser.compileValue(leftRaw);
        return ctx -> {
            String lv = left.apply(ctx);
            return lv != null && containsNormalized(items, lv);
        };
    }

    static ConditionExpr compileContains(String leftRaw, String rightRaw) {
        var right = ConditionParser.compileValue(stripQuotes(rightRaw));
        var left = ConditionParser.compileValue(leftRaw);
        return ctx -> {
            String lv = left.apply(ctx);
            String rv = right.apply(ctx);
            return lv != null && rv != null && containsIgnoreCase(lv, rv);
        };
    }

    static ConditionExpr compileMatches(String leftRaw, String rightRaw) {
        Pattern compiled;
        try {
            compiled = Pattern.compile(stripQuotes(rightRaw));
        } catch (PatternSyntaxException ex) {
            return ConditionExpr.ALWAYS_FALSE;
        }
        var left = ConditionParser.compileValue(leftRaw);
        return ctx -> {
            String lv = left.apply(ctx);
            return lv != null && compiled.matcher(lv).matches();
        };
    }

    static ConditionExpr compileComparison(String leftRaw, Op op, String rightRaw) {
        String leftTrimmed = leftRaw.trim();
        String rightTrimmed = rightRaw.trim();
        boolean equality = op.isEquality();
        boolean negateEq = op.isNegateEquality();
        String leftBraceKey = extractVariableLookupKey(leftTrimmed);
        var leftD = ConditionParser.tryCompileNumericOperand(leftTrimmed);
        var rightD = ConditionParser.tryCompileNumericOperand(rightTrimmed);
        var left = ConditionParser.compileOperand(leftTrimmed);
        var right = ConditionParser.compileOperand(rightTrimmed);
        double constRight = parseStaticUnquotedDouble(rightTrimmed);

        if (isStaticQuotedNonNumeric(rightTrimmed)) {
            String rt = unquoteLiteral(rightTrimmed);
            if (equality && leftBraceKey != null) {
                return ctx -> {
                    Object raw = ctx.rawVariable(leftBraceKey);
                    boolean matched = raw != null ? equalsRawIgnoreCase(raw, rt) : "".equalsIgnoreCase(rt);
                    return negateEq != matched;
                };
            }
            return ctx -> {
                String lv = left.apply(ctx);
                return op.testCompare((lv != null ? lv : "").compareToIgnoreCase(rt));
            };
        }
        if (equality && leftBraceKey != null && Double.isNaN(constRight)
                && rightTrimmed.indexOf('{') < 0 && rightTrimmed.indexOf('%') < 0
                && !isBareIdentifier(rightTrimmed)) {
            String rt = stripQuotes(rightTrimmed);
            return ctx -> {
                Object raw = ctx.rawVariable(leftBraceKey);
                boolean matched = raw != null ? equalsRawIgnoreCase(raw, rt) : "".equalsIgnoreCase(rt);
                return negateEq != matched;
            };
        }
        if (leftD != null && rightD != null) {
            return ctx -> {
                double ln = leftD.applyAsDouble(ctx);
                double rn = rightD.applyAsDouble(ctx);
                if (!Double.isNaN(ln) && !Double.isNaN(rn)) {
                    return op.testCompare(Double.compare(ln, rn));
                }
                if (equality && leftBraceKey != null) {
                    Object raw = ctx.rawVariable(leftBraceKey);
                    String rv = right.apply(ctx);
                    String target = rv != null ? rv : "";
                    boolean matched = raw != null ? equalsRawIgnoreCase(raw, target) : target.isEmpty();
                    return negateEq != matched;
                }
                String lv = left.apply(ctx);
                String rv = right.apply(ctx);
                return op.testCompare((lv != null ? lv : "").compareToIgnoreCase(rv != null ? rv : ""));
            };
        }
        if (!Double.isNaN(constRight) && leftD != null) {
            return ctx -> {
                double ln = leftD.applyAsDouble(ctx);
                if (!Double.isNaN(ln)) return op.testCompare(Double.compare(ln, constRight));
                String lv = left.apply(ctx);
                return op.testCompare((lv != null ? lv : "").compareToIgnoreCase(rightTrimmed));
            };
        }
        return ctx -> {
            double ln = leftD != null ? leftD.applyAsDouble(ctx) : Double.NaN;
            double rn = rightD != null ? rightD.applyAsDouble(ctx) : constRight;
            String lv = null;
            String rv = null;
            if (Double.isNaN(ln)) {
                lv = left.apply(ctx);
                if (lv == null) lv = "";
                ln = tryParseFiniteDouble(lv);
            }
            if (!Double.isNaN(ln)) {
                if (Double.isNaN(rn)) {
                    rv = right.apply(ctx);
                    if (rv == null) rv = "";
                    rn = tryParseFiniteDouble(rv);
                }
                if (!Double.isNaN(rn)) return op.testCompare(Double.compare(ln, rn));
            }
            if (lv == null) { lv = left.apply(ctx); if (lv == null) lv = ""; }
            if (rv == null) { rv = right.apply(ctx); if (rv == null) rv = ""; }
            return op.testCompare(lv.compareToIgnoreCase(rv));
        };
    }

    static boolean isTruthy(@Nullable String val) {
        if (val == null) return false;
        String trimmed = val.trim();
        if (trimmed.isEmpty()) return false;
        return !FALSY_VALUES.contains(trimmed.toLowerCase(Locale.ROOT));
    }

    private static boolean containsNormalized(Set<String> items, String value) {
        return items.contains(isNormalizedLowerAscii(value) ? value : value.trim().toLowerCase(Locale.ROOT));
    }

    private static boolean matchesRawSet(Object raw, Set<String> items, String[] itemArray) {
        if (raw instanceof String s) return containsNormalized(items, s);
        if (raw instanceof Boolean b) return items.contains(b ? "true" : "false");
        if (raw instanceof org.bukkit.World w) return containsNormalized(items, w.getName());
        if (raw instanceof org.bukkit.Keyed || raw instanceof Enum<?>) {
            for (String candidate : itemArray) {
                if (equalsRawIgnoreCase(raw, candidate)) return true;
            }
            return false;
        }
        return containsNormalized(items, raw.toString());
    }

    private static boolean equalsRawIgnoreCase(Object raw, String expected) {
        if (raw instanceof String s) return s.equalsIgnoreCase(expected);
        if (raw instanceof Boolean b) return expected.equalsIgnoreCase(b ? "true" : "false");
        if (raw instanceof org.bukkit.World w) return w.getName().equalsIgnoreCase(expected);
        if (raw instanceof org.bukkit.Keyed keyed) {
            try {
                org.bukkit.NamespacedKey nk = keyed.getKey();
                String ns = nk.getNamespace();
                String key = nk.getKey();
                if (expected.length() == ns.length() + 1 + key.length()
                        && expected.charAt(ns.length()) == ':'
                        && expected.regionMatches(true, 0, ns, 0, ns.length())
                        && expected.regionMatches(true, ns.length() + 1, key, 0, key.length())) {
                    return true;
                }
            } catch (IllegalArgumentException ignored) {}
        }
        if (raw instanceof Enum<?> e) return e.name().equalsIgnoreCase(expected);
        return raw.toString().equalsIgnoreCase(expected);
    }

    private static boolean containsIgnoreCase(String haystack, String needle) {
        int nLen = needle.length();
        if (nLen == 0) return true;
        int limit = haystack.length() - nLen;
        for (int i = 0; i <= limit; i++) {
            if (haystack.regionMatches(true, i, needle, 0, nLen)) return true;
        }
        return false;
    }
}
