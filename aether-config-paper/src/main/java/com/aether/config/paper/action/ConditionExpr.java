package com.aether.config.paper.action;

import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.BiPredicate;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * GUI-independent startup-compiled condition evaluator supporting boolean logic
 * ({@code ||}, {@code &&}, {@code !}, parentheses), comparisons ({@code ==}, {@code !=},
 * {@code >=}, {@code <=}, {@code >}, {@code <}, {@code in}, {@code contains}, {@code matches}),
 * variable truthiness ({@code {var}} / {@code !{var}}), {@code perm:<node>}, {@code world:<name>},
 * and custom {@code <prefix>:<arg>} evaluators.
 */
@FunctionalInterface
public interface ConditionExpr {

    ConditionExpr ALWAYS_TRUE = (player, vars) -> true;
    ConditionExpr ALWAYS_FALSE = (player, vars) -> false;

    boolean test(@Nullable Player player, @Nullable Map<String, String> variables);

    default boolean test(@Nullable Player player) {
        return test(player, Map.of());
    }

    static ConditionExpr compile(@Nullable String expression) {
        return compile(expression, null, null);
    }

    static ConditionExpr compile(
            @Nullable String expression,
            @Nullable Map<String, BiPredicate<Player, String>> customEvaluators,
            @Nullable BiFunction<@Nullable Player, String, @Nullable String> variableResolver
    ) {
        if (expression == null || expression.isBlank()) {
            return ALWAYS_TRUE;
        }
        return parseOr(expression.trim(), customEvaluators, variableResolver);
    }

    private static ConditionExpr parseOr(
            String expr,
            @Nullable Map<String, BiPredicate<Player, String>> custom,
            @Nullable BiFunction<@Nullable Player, String, @Nullable String> resolver
    ) {
        List<String> parts = splitTopLevel(expr, "||");
        if (parts.size() > 1) {
            List<ConditionExpr> clauses = new ArrayList<>(parts.size());
            for (String p : parts) {
                clauses.add(parseAnd(p, custom, resolver));
            }
            return (player, vars) -> {
                for (int i = 0, n = clauses.size(); i < n; i++) {
                    if (clauses.get(i).test(player, vars)) return true;
                }
                return false;
            };
        }
        return parseAnd(expr, custom, resolver);
    }

    private static ConditionExpr parseAnd(
            String expr,
            @Nullable Map<String, BiPredicate<Player, String>> custom,
            @Nullable BiFunction<@Nullable Player, String, @Nullable String> resolver
    ) {
        List<String> parts = splitTopLevel(expr, "&&");
        if (parts.size() > 1) {
            List<ConditionExpr> clauses = new ArrayList<>(parts.size());
            for (String p : parts) {
                clauses.add(parseUnary(p, custom, resolver));
            }
            return (player, vars) -> {
                for (int i = 0, n = clauses.size(); i < n; i++) {
                    if (!clauses.get(i).test(player, vars)) return false;
                }
                return true;
            };
        }
        return parseUnary(expr, custom, resolver);
    }

    private static ConditionExpr parseUnary(
            String expr,
            @Nullable Map<String, BiPredicate<Player, String>> custom,
            @Nullable BiFunction<@Nullable Player, String, @Nullable String> resolver
    ) {
        String s = expr.trim();
        if (s.startsWith("!") && !s.startsWith("!=")) {
            ConditionExpr inner = parseUnary(s.substring(1), custom, resolver);
            return (player, vars) -> !inner.test(player, vars);
        }
        if (s.startsWith("(") && s.endsWith(")") && isMatchingOuterParens(s)) {
            return parseOr(s.substring(1, s.length() - 1), custom, resolver);
        }
        return parseAtom(s, custom, resolver);
    }

    private static ConditionExpr parseAtom(
            String atom,
            @Nullable Map<String, BiPredicate<Player, String>> custom,
            @Nullable BiFunction<@Nullable Player, String, @Nullable String> resolver
    ) {
        int inIdx = findTopLevelOp(atom, " in ");
        if (inIdx > 0) {
            return compileIn(atom.substring(0, inIdx).trim(), atom.substring(inIdx + 4).trim(), resolver);
        }
        int containsIdx = findTopLevelOp(atom, " contains ");
        if (containsIdx > 0) {
            return compileContains(atom.substring(0, containsIdx).trim(), atom.substring(containsIdx + 10).trim(), resolver);
        }
        int matchesIdx = findTopLevelOp(atom, " matches ");
        if (matchesIdx > 0) {
            return compileMatches(atom.substring(0, matchesIdx).trim(), atom.substring(matchesIdx + 9).trim(), resolver);
        }
        for (String op : new String[]{">=", "<=", "==", "!=", ">", "<"}) {
            int idx = findTopLevelOp(atom, op);
            if (idx > 0) {
                return compileComparison(atom.substring(0, idx).trim(), op, atom.substring(idx + op.length()).trim(), resolver);
            }
        }
        int colon = atom.indexOf(':');
        if (colon <= 0) {
            String braceKey = extractBraceKey(atom);
            if (braceKey != null) {
                return (player, vars) -> isTruthy(lookupVar(vars, player, braceKey, resolver));
            }
            return (player, vars) -> player != null && player.hasPermission(atom);
        }
        String type = atom.substring(0, colon).trim().toLowerCase(Locale.ROOT);
        String arg = atom.substring(colon + 1).trim();
        return switch (type) {
            case "perm" -> (player, vars) -> player != null && player.hasPermission(arg);
            case "world" -> (player, vars) -> player != null && player.getWorld().getName().equalsIgnoreCase(arg);
            case "gamemode" -> (player, vars) -> player != null && player.getGameMode().name().equalsIgnoreCase(arg);
            default -> {
                BiPredicate<Player, String> evaluator = custom != null ? custom.get(type) : null;
                if (evaluator != null) {
                    yield (player, vars) -> player != null && evaluator.test(player, arg);
                }
                yield ALWAYS_TRUE;
            }
        };
    }

    private static ConditionExpr compileContains(
            String leftExpr, String rightExpr, @Nullable BiFunction<@Nullable Player, String, @Nullable String> resolver) {
        String leftKey = extractBraceKey(leftExpr);
        String rightKey = extractBraceKey(rightExpr);
        String leftLit = stripQuotes(leftExpr);
        String rightLit = stripQuotes(rightExpr);
        return (player, vars) -> {
            String lVal = (leftKey != null ? lookupVar(vars, player, leftKey, resolver) : leftLit).toLowerCase(Locale.ROOT);
            String rVal = (rightKey != null ? lookupVar(vars, player, rightKey, resolver) : rightLit).toLowerCase(Locale.ROOT);
            return lVal.contains(rVal);
        };
    }

    private static ConditionExpr compileMatches(
            String leftExpr, String rightExpr, @Nullable BiFunction<@Nullable Player, String, @Nullable String> resolver) {
        String leftKey = extractBraceKey(leftExpr);
        String rightKey = extractBraceKey(rightExpr);
        String leftLit = stripQuotes(leftExpr);
        String rightLit = stripQuotes(rightExpr);
        if (rightKey == null) {
            Pattern compiled;
            try {
                compiled = Pattern.compile(rightLit);
            } catch (PatternSyntaxException ex) {
                return ALWAYS_FALSE;
            }
            return (player, vars) -> compiled.matcher(leftKey != null ? lookupVar(vars, player, leftKey, resolver) : leftLit).matches();
        }
        return (player, vars) -> {
            String lVal = leftKey != null ? lookupVar(vars, player, leftKey, resolver) : leftLit;
            String rVal = lookupVar(vars, player, rightKey, resolver);
            try {
                return Pattern.compile(rVal).matcher(lVal).matches();
            } catch (PatternSyntaxException ex) {
                return false;
            }
        };
    }

    private static ConditionExpr compileIn(
            String leftExpr, String rightExpr, @Nullable BiFunction<@Nullable Player, String, @Nullable String> resolver) {
        String leftKey = extractBraceKey(leftExpr);
        String leftLit = stripQuotes(leftExpr);
        String[] rawTokens = rightExpr.split(",");
        List<String> allowed = new ArrayList<>(rawTokens.length);
        for (String token : rawTokens) {
            String cleaned = stripQuotes(token.trim()).toLowerCase(Locale.ROOT);
            if (!cleaned.isEmpty()) {
                allowed.add(cleaned);
            }
        }
        return (player, vars) -> {
            String lVal = (leftKey != null ? lookupVar(vars, player, leftKey, resolver) : leftLit).toLowerCase(Locale.ROOT);
            for (String s : allowed) {
                if (s.equals(lVal)) return true;
            }
            return false;
        };
    }

    private static ConditionExpr compileComparison(
            String leftExpr, String op, String rightExpr,
            @Nullable BiFunction<@Nullable Player, String, @Nullable String> resolver) {
        String leftKey = extractBraceKey(leftExpr);
        String rightKey = extractBraceKey(rightExpr);
        String leftLit = stripQuotes(leftExpr);
        String rightLit = stripQuotes(rightExpr);
        Double leftNum = leftKey == null ? tryParseDouble(leftLit) : null;
        Double rightNum = rightKey == null ? tryParseDouble(rightLit) : null;

        return (player, vars) -> {
            String lVal = leftKey != null ? lookupVar(vars, player, leftKey, resolver) : leftLit;
            String rVal = rightKey != null ? lookupVar(vars, player, rightKey, resolver) : rightLit;
            Double ln = leftKey != null ? tryParseDouble(lVal) : leftNum;
            Double rn = rightKey != null ? tryParseDouble(rVal) : rightNum;
            if ("==".equals(op)) {
                return (ln != null && rn != null) ? Math.abs(ln - rn) < 1e-9 : lVal.equalsIgnoreCase(rVal);
            }
            if ("!=".equals(op)) {
                return (ln != null && rn != null) ? Math.abs(ln - rn) >= 1e-9 : !lVal.equalsIgnoreCase(rVal);
            }
            if (ln == null || rn == null) return false;
            return switch (op) {
                case ">=" -> ln >= rn;
                case "<=" -> ln <= rn;
                case ">" -> ln > rn;
                case "<" -> ln < rn;
                default -> false;
            };
        };
    }

    private static String lookupVar(
            @Nullable Map<String, String> vars,
            @Nullable Player player,
            String key,
            @Nullable BiFunction<@Nullable Player, String, @Nullable String> resolver
    ) {
        if (vars != null) {
            String v = vars.get(key);
            if (v != null) return v;
        }
        if (resolver != null) {
            String r = resolver.apply(player, key);
            if (r != null) return r;
        }
        if (player != null) {
            if ("player".equalsIgnoreCase(key)) return player.getName();
            if ("uuid".equalsIgnoreCase(key)) return player.getUniqueId().toString();
            if ("world".equalsIgnoreCase(key)) return player.getWorld().getName();
        }
        return "";
    }

    private static boolean isTruthy(@Nullable String val) {
        if (val == null || val.isBlank()) return false;
        String norm = val.trim().toLowerCase(Locale.ROOT);
        return !norm.equals("false") && !norm.equals("no") && !norm.equals("off")
                && !norm.equals("0") && !norm.equals("0.0") && !norm.equals("null");
    }

    private static @Nullable String extractBraceKey(String expr) {
        if (expr.length() > 2 && expr.startsWith("{") && expr.endsWith("}")) {
            return expr.substring(1, expr.length() - 1).trim();
        }
        return null;
    }

    private static String stripQuotes(String s) {
        if (s.length() >= 2 && ((s.startsWith("'") && s.endsWith("'")) || (s.startsWith("\"") && s.endsWith("\"")))) {
            return s.substring(1, s.length() - 1);
        }
        return s;
    }

    private static @Nullable Double tryParseDouble(String s) {
        try {
            return Double.parseDouble(s);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static boolean isMatchingOuterParens(String s) {
        int depth = 0;
        for (int i = 0, n = s.length(); i < n; i++) {
            char c = s.charAt(i);
            if (c == '(') depth++;
            else if (c == ')') {
                depth--;
                if (depth == 0 && i < n - 1) return false;
            }
        }
        return depth == 0;
    }

    private static List<String> splitTopLevel(String s, String sep) {
        List<String> parts = new ArrayList<>();
        int depth = 0;
        int start = 0;
        int sepLen = sep.length();
        for (int i = 0, n = s.length(); i <= n - sepLen; i++) {
            char c = s.charAt(i);
            if (c == '(') depth++;
            else if (c == ')') depth = Math.max(0, depth - 1);
            else if (depth == 0 && s.startsWith(sep, i)) {
                parts.add(s.substring(start, i).trim());
                i += sepLen - 1;
                start = i + 1;
            }
        }
        parts.add(s.substring(start).trim());
        return parts;
    }

    private static int findTopLevelOp(String s, String op) {
        int depth = 0;
        int opLen = op.length();
        for (int i = 0, n = s.length(); i <= n - opLen; i++) {
            char c = s.charAt(i);
            if (c == '(') depth++;
            else if (c == ')') depth = Math.max(0, depth - 1);
            else if (depth == 0 && s.startsWith(op, i)) {
                if (opLen == 1 && i + 1 < n && s.charAt(i + 1) == '=') continue;
                return i;
            }
        }
        return -1;
    }
}
