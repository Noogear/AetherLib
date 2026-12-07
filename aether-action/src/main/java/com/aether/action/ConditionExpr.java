package com.aether.action;

import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Unified startup-compiled condition evaluator shared across menus, commands, triggers, NPCs,
 * and script actions.
 *
 * <p>Supports boolean logic ({@code ||}, {@code &&}, {@code !}, parentheses), numeric &amp; string
 * comparisons ({@code ==}, {@code !=}, {@code >=}, {@code <=}, {@code >}, {@code <}, {@code in},
 * {@code contains}, {@code matches}), truthiness ({@code {var}} / {@code !{var}}), built-in
 * predicates ({@code perm:<node>}, {@code world:<name>}, {@code context:<tag>}), external PAPI
 * tokens, and custom {@code <prefix>:<arg>} evaluators.
 */
@FunctionalInterface
public interface ConditionExpr {

    ConditionExpr ALWAYS_TRUE = ctx -> true;
    ConditionExpr ALWAYS_FALSE = ctx -> false;

    boolean test(EvalContext context);

    default boolean test(@Nullable Player player, @Nullable Map<String, String> variables) {
        return test(EvalContext.of(null, player, variables != null ? variables : Map.of()));
    }

    default boolean test(@Nullable Player player) {
        return test(EvalContext.of(null, player));
    }

    static ConditionExpr compile(@Nullable String expression) {
        return compile(expression, null);
    }

    static ConditionExpr compile(
            @Nullable String expression,
            @Nullable Map<String, BiPredicate<EvalContext, String>> customEvaluators
    ) {
        if (expression == null || expression.isBlank()) {
            return ALWAYS_TRUE;
        }
        return parseOr(expression.trim(), customEvaluators);
    }

    private static ConditionExpr parseOr(
            String expr,
            @Nullable Map<String, BiPredicate<EvalContext, String>> custom
    ) {
        List<String> parts = splitTopLevel(expr, "||");
        if (parts.size() > 1) {
            ConditionExpr[] clauses = new ConditionExpr[parts.size()];
            for (int i = 0; i < parts.size(); i++) {
                clauses[i] = parseAnd(parts.get(i), custom);
            }
            return ctx -> {
                for (ConditionExpr clause : clauses) {
                    if (clause.test(ctx)) return true;
                }
                return false;
            };
        }
        return parseAnd(expr, custom);
    }

    private static ConditionExpr parseAnd(
            String expr,
            @Nullable Map<String, BiPredicate<EvalContext, String>> custom
    ) {
        List<String> parts = splitTopLevel(expr, "&&");
        if (parts.size() > 1) {
            ConditionExpr[] clauses = new ConditionExpr[parts.size()];
            for (int i = 0; i < parts.size(); i++) {
                clauses[i] = parseUnary(parts.get(i), custom);
            }
            return ctx -> {
                for (ConditionExpr clause : clauses) {
                    if (!clause.test(ctx)) return false;
                }
                return true;
            };
        }
        return parseUnary(expr, custom);
    }

    private static ConditionExpr parseUnary(
            String expr,
            @Nullable Map<String, BiPredicate<EvalContext, String>> custom
    ) {
        String s = expr.trim();
        if (s.startsWith("!") && !s.startsWith("!=")) {
            ConditionExpr inner = parseUnary(s.substring(1), custom);
            return ctx -> !inner.test(ctx);
        }
        if (s.startsWith("(") && s.endsWith(")") && isMatchingOuterParens(s)) {
            return parseOr(s.substring(1, s.length() - 1), custom);
        }
        return parseAtom(s, custom);
    }

    private static ConditionExpr parseAtom(
            String atom,
            @Nullable Map<String, BiPredicate<EvalContext, String>> custom
    ) {
        if (atom.isEmpty() || "true".equalsIgnoreCase(atom)) {
            return ALWAYS_TRUE;
        }
        if ("false".equalsIgnoreCase(atom)) {
            return ALWAYS_FALSE;
        }

        int inIdx = findTopLevelOp(atom, " in ");
        if (inIdx > 0) {
            return compileIn(atom.substring(0, inIdx).trim(), atom.substring(inIdx + 4).trim());
        }
        int containsIdx = findTopLevelOp(atom, " contains ");
        if (containsIdx > 0) {
            return compileContains(atom.substring(0, containsIdx).trim(), atom.substring(containsIdx + 10).trim());
        }
        int matchesIdx = findTopLevelOp(atom, " matches ");
        if (matchesIdx > 0) {
            return compileMatches(atom.substring(0, matchesIdx).trim(), atom.substring(matchesIdx + 9).trim());
        }
        for (String op : new String[]{">=", "<=", "==", "!=", ">", "<"}) {
            int idx = findTopLevelOp(atom, op);
            if (idx > 0) {
                return compileComparison(atom.substring(0, idx).trim(), op, atom.substring(idx + op.length()).trim());
            }
        }

        int colon = atom.indexOf(':');
        if (colon > 0 && !(atom.startsWith("{") && atom.endsWith("}")) && !(atom.startsWith("%") && atom.endsWith("%"))) {
            String prefix = atom.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            String arg = stripQuotes(atom.substring(colon + 1).trim());
            if ("perm".equals(prefix) || "permission".equals(prefix)) {
                return ctx -> ctx.player() != null && ctx.player().hasPermission(ctx.expand(arg));
            }
            if ("world".equals(prefix)) {
                return ctx -> ctx.player() != null && ctx.player().getWorld().getName().equalsIgnoreCase(ctx.expand(arg));
            }
            if ("context".equals(prefix) || "ctx".equals(prefix) || "tag".equals(prefix)) {
                String normTag = arg.toLowerCase(Locale.ROOT);
                return ctx -> ctx.hasContextTag(normTag);
            }
            if (custom != null) {
                BiPredicate<EvalContext, String> pred = custom.get(prefix);
                if (pred != null) {
                    return ctx -> pred.test(ctx, ctx.expand(arg));
                }
            }
            return ALWAYS_FALSE;
        }

        // Variable or placeholder truthiness: {var} / %papi%
        var operand = compileValue(atom);
        return ctx -> isTruthy(operand.apply(ctx));
    }

    private static ConditionExpr compileIn(String leftRaw, String rightRaw) {
        String cleaned = stripQuotes(rightRaw);
        if (cleaned.startsWith("[") && cleaned.endsWith("]")) {
            cleaned = cleaned.substring(1, cleaned.length() - 1);
        }
        Set<String> items = new HashSet<>();
        for (String token : cleaned.split(",")) {
            String t = stripQuotes(token.trim()).toLowerCase(Locale.ROOT);
            if (!t.isEmpty()) {
                items.add(t);
            }
        }
        var left = compileValue(leftRaw);
        return ctx -> {
            String lv = left.apply(ctx);
            return lv != null && items.contains(lv.trim().toLowerCase(Locale.ROOT));
        };
    }

    private static ConditionExpr compileContains(String leftRaw, String rightRaw) {
        var right = compileValue(stripQuotes(rightRaw));
        var left = compileValue(leftRaw);
        return ctx -> {
            String lv = left.apply(ctx);
            String rv = right.apply(ctx);
            return lv != null && rv != null && lv.toLowerCase(Locale.ROOT).contains(rv.toLowerCase(Locale.ROOT));
        };
    }

    private static ConditionExpr compileMatches(String leftRaw, String rightRaw) {
        String regex = stripQuotes(rightRaw);
        Pattern compiled;
        try {
            compiled = Pattern.compile(regex);
        } catch (PatternSyntaxException ex) {
            return ALWAYS_FALSE;
        }
        var left = compileValue(leftRaw);
        return ctx -> {
            String lv = left.apply(ctx);
            return lv != null && compiled.matcher(lv).matches();
        };
    }

    private static ConditionExpr compileComparison(String leftRaw, String op, String rightRaw) {
        var left = compileValue(stripQuotes(leftRaw));
        var right = compileValue(stripQuotes(rightRaw));
        return ctx -> {
            String lv = left.apply(ctx);
            String rv = right.apply(ctx);
            if (lv == null) lv = "";
            if (rv == null) rv = "";
            Double ln = tryParseDouble(lv);
            Double rn = tryParseDouble(rv);
            if (ln != null && rn != null) {
                int cmp = Double.compare(ln, rn);
                return switch (op) {
                    case "==" -> cmp == 0;
                    case "!=" -> cmp != 0;
                    case ">=" -> cmp >= 0;
                    case "<=" -> cmp <= 0;
                    case ">" -> cmp > 0;
                    case "<" -> cmp < 0;
                    default -> false;
                };
            }
            int cmp = lv.compareToIgnoreCase(rv);
            return switch (op) {
                case "==" -> cmp == 0;
                case "!=" -> cmp != 0;
                case ">=" -> cmp >= 0;
                case "<=" -> cmp <= 0;
                case ">" -> cmp > 0;
                case "<" -> cmp < 0;
                default -> false;
            };
        };
    }

    private static Function<EvalContext, String> compileValue(String token) {
        if (token.startsWith("{") && token.endsWith("}") && token.length() > 2) {
            String key = token.substring(1, token.length() - 1).trim();
            return ctx -> {
                String direct = ctx.variable(key);
                if (direct != null) return direct;
                String expanded = ctx.expand(token);
                return expanded.equals(token) ? "" : expanded;
            };
        }
        if (token.indexOf('{') >= 0) {
            return ctx -> ctx.expand(token);
        }
        if (token.indexOf('%') < 0) {
            return ctx -> token;
        }
        var template = com.aether.text.placeholder.CompiledPlaceholderTemplate.compile(token);
        return ctx -> {
            var player = ctx.player();
            return template.evaluatePlain(com.aether.text.AetherText.externalPlaceholderBackend(), player, player);
        };
    }

    private static boolean isTruthy(@Nullable String val) {
        if (val == null || val.isBlank()) {
            return false;
        }
        String s = val.trim().toLowerCase(Locale.ROOT);
        return !("false".equals(s) || "0".equals(s) || "no".equals(s) || "off".equals(s) || "null".equals(s));
    }

    private static @Nullable Double tryParseDouble(String s) {
        if (s.isEmpty()) {
            return null;
        }
        try {
            return Double.parseDouble(s.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static String stripQuotes(String s) {
        if (s.length() >= 2 && ((s.startsWith("'") && s.endsWith("'")) || (s.startsWith("\"") && s.endsWith("\"")))) {
            return s.substring(1, s.length() - 1);
        }
        return s;
    }

    private static List<String> splitTopLevel(String expr, String delim) {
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

    private static int findTopLevelOp(String expr, String op) {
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

    private static boolean isMatchingOuterParens(String s) {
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
                if (depth == 0 && i < s.length() - 1) {
                    return false;
                }
            }
        }
        return depth == 0;
    }
}
