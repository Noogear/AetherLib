package com.aether.action;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Lexing, quote-aware splitting, numeric fast-path parsing, and identifier utilities
 * supporting {@link ConditionParser} and {@link ConditionComparator}.
 */
public final class ConditionTokenizer {

    private static final Set<String> MATH_RESERVED = Set.of(
            "min", "max", "abs", "floor", "ceil", "round", "pow", "sqrt",
            "exp", "log", "ln", "sin", "cos", "tan", "clamp", "pi", "e"
    );

    private ConditionTokenizer() {}

    static boolean isMathReserved(String ident) {
        return MATH_RESERVED.contains(ident.toLowerCase(Locale.ROOT));
    }

    static boolean isLiteralKeyword(String token) {
        return "true".equalsIgnoreCase(token) || "false".equalsIgnoreCase(token) || "null".equalsIgnoreCase(token);
    }

    static boolean isBareIdentifier(String s) {
        if (s.isEmpty()) return false;
        char first = s.charAt(0);
        if (!((first >= 'a' && first <= 'z') || (first >= 'A' && first <= 'Z') || first == '_')) return false;
        for (int i = 1; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_' || c == '.')) {
                return false;
            }
        }
        return true;
    }

    static boolean looksLikeIsoDate(String s) {
        return s.length() == 10 && s.charAt(4) == '-' && s.charAt(7) == '-'
                && Character.isDigit(s.charAt(0)) && Character.isDigit(s.charAt(9));
    }

    static @Nullable String extractVariableLookupKey(String token) {
        String key = extractBraceKey(token);
        if (key == null || "player".equals(key) || "uuid".equals(key) || key.startsWith("random:")) {
            return null;
        }
        return key;
    }

    static @Nullable String extractBraceKey(String token) {
        int len = token.length();
        if (len <= 2 || token.charAt(0) != '{' || token.charAt(len - 1) != '}') return null;
        if (token.indexOf('{', 1) >= 0 || token.indexOf('}') != len - 1) return null;
        String key = token.substring(1, len - 1).trim();
        return key.isEmpty() ? null : key;
    }

    static long @Nullable [] parseStaticRandomBounds(String key) {
        if (!key.startsWith("random:")) return null;
        int sep = key.indexOf("..", 7);
        if (sep < 0) return null;
        try {
            int min = Integer.parseInt(key, 7, sep, 10);
            int max = Integer.parseInt(key, sep + 2, key.length(), 10);
            return max >= min ? new long[]{min, max} : null;
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    static boolean isNormalizedLowerAscii(String s) {
        int len = s.length();
        if (len == 0) return true;
        if (s.charAt(0) <= ' ' || s.charAt(len - 1) <= ' ') return false;
        for (int i = 0; i < len; i++) {
            char c = s.charAt(i);
            if ((c >= 'A' && c <= 'Z') || c > 0x7F) return false;
        }
        return true;
    }

    static boolean isStaticQuotedNonNumeric(String raw) {
        String t = raw.trim();
        if (t.length() < 2) return false;
        char q = t.charAt(0);
        if ((q != '"' && q != '\'') || t.charAt(t.length() - 1) != q) return false;
        String inner = t.substring(1, t.length() - 1);
        return inner.indexOf('{') < 0 && inner.indexOf('%') < 0 && Double.isNaN(tryParseFiniteDouble(inner));
    }

    static String unquoteLiteral(String trimmed) {
        return trimmed.substring(1, trimmed.length() - 1);
    }

    static double parseStaticUnquotedDouble(String raw) {
        String t = raw.trim();
        if (t.isEmpty() || t.indexOf('{') >= 0 || t.indexOf('%') >= 0) return Double.NaN;
        char q = t.charAt(0);
        if ((q == '"' || q == '\'') && t.length() >= 2 && t.charAt(t.length() - 1) == q) {
            return tryParseFiniteDouble(t.substring(1, t.length() - 1));
        }
        return tryParseFiniteDouble(t);
    }

    /** Zero-exception numeric fast path; returns {@link Double#NaN} for non-numeric or non-finite inputs. */
    static double tryParseFiniteDouble(String s) {
        int end = s.length();
        int start = 0;
        while (start < end && s.charAt(start) <= ' ') start++;
        while (end > start && s.charAt(end - 1) <= ' ') end--;
        if (start == end) return Double.NaN;
        int i = start;
        char c0 = s.charAt(i);
        if (c0 == '+' || c0 == '-') {
            if (++i == end) return Double.NaN;
        }
        boolean hasDigit = false;
        boolean hasDot = false;
        while (i < end) {
            char c = s.charAt(i);
            if (c >= '0' && c <= '9') {
                hasDigit = true;
                i++;
            } else if (c == '.' && !hasDot) {
                hasDot = true;
                i++;
            } else if ((c == 'e' || c == 'E') && hasDigit) {
                if (++i == end) return Double.NaN;
                char sign = s.charAt(i);
                if (sign == '+' || sign == '-') {
                    if (++i == end) return Double.NaN;
                }
                boolean expDigit = false;
                while (i < end) {
                    char ec = s.charAt(i);
                    if (ec >= '0' && ec <= '9') {
                        expDigit = true;
                        i++;
                    } else {
                        return Double.NaN;
                    }
                }
                if (!expDigit) return Double.NaN;
                break;
            } else {
                return Double.NaN;
            }
        }
        if (!hasDigit) return Double.NaN;
        double v = Double.parseDouble(start == 0 && end == s.length() ? s : s.substring(start, end));
        return Double.isFinite(v) ? v : Double.NaN;
    }

    static String stripQuotes(String s) {
        if (s.length() >= 2 && ((s.startsWith("'") && s.endsWith("'")) || (s.startsWith("\"") && s.endsWith("\"")))) {
            return s.substring(1, s.length() - 1);
        }
        return s;
    }

    static List<String> splitTopLevel(String expr, String delim) {
        List<String> out = new ArrayList<>(2);
        int depth = 0;
        char quote = 0;
        int start = 0;
        int dLen = delim.length();
        for (int i = 0; i <= expr.length() - dLen; i++) {
            char c = expr.charAt(i);
            if (quote != 0) {
                if (c == quote) quote = 0;
                continue;
            }
            if (c == '\'' || c == '"') {
                quote = c;
            } else if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth = Math.max(0, depth - 1);
            } else if (depth == 0 && expr.regionMatches(i, delim, 0, dLen)) {
                out.add(expr.substring(start, i).trim());
                i += dLen - 1;
                start = i + 1;
            }
        }
        out.add(expr.substring(start).trim());
        return out;
    }

    static int findTopLevelOp(String expr, String op) {
        int depth = 0;
        char quote = 0;
        int opLen = op.length();
        for (int i = 0; i <= expr.length() - opLen; i++) {
            char c = expr.charAt(i);
            if (quote != 0) {
                if (c == quote) quote = 0;
                continue;
            }
            if (c == '\'' || c == '"') {
                quote = c;
            } else if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth = Math.max(0, depth - 1);
            } else if (depth == 0 && expr.regionMatches(true, i, op, 0, opLen)) {
                return i;
            }
        }
        return -1;
    }

    static boolean isMatchingOuterParens(String s) {
        int depth = 0;
        char quote = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote != 0) {
                if (c == quote) quote = 0;
                continue;
            }
            if (c == '\'' || c == '"') {
                quote = c;
            } else if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0 && i < s.length() - 1) return false;
            }
        }
        return depth == 0;
    }
}
