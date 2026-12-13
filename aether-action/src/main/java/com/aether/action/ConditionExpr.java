package com.aether.action;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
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

    static ConditionExpr compileObject(@Nullable Object raw) {
        return compileObject(raw, null);
    }

    static ConditionExpr compileObject(@Nullable Object raw,
            @Nullable Map<String, BiPredicate<EvalContext, String>> custom) {
        return switch (raw) {
            case null -> ALWAYS_TRUE;
            case Boolean value -> value ? ALWAYS_TRUE : ALWAYS_FALSE;
            case String text -> compile(text, custom);
            case List<?> list -> compileGroup(list, custom, true);
            case ConfigurationSection section -> compileObject(section.getValues(false), custom);
            case Map<?, ?> map -> {
                if (map.size() != 1) throw new IllegalArgumentException("Condition requires one of all, any, not");
                var entry = map.entrySet().iterator().next();
                yield switch (String.valueOf(entry.getKey())) {
                    case "all" -> compileGroup(requireConditions(entry.getValue(), "all"), custom, true);
                    case "any" -> compileGroup(requireConditions(entry.getValue(), "any"), custom, false);
                    case "not" -> {
                        if (entry.getValue() == null) throw new IllegalArgumentException("not requires a condition");
                        ConditionExpr inner = compileObject(entry.getValue(), custom);
                        yield ctx -> !inner.test(ctx);
                    }
                    default -> throw new IllegalArgumentException("Unknown condition operator: " + entry.getKey());
                };
            }
            default -> throw new IllegalArgumentException("Expected a condition expression, list, or map");
        };
    }

    private static List<?> requireConditions(Object raw, String operator) {
        if (raw instanceof List<?> list) return list;
        throw new IllegalArgumentException(operator + " requires a list of conditions");
    }

    private static ConditionExpr compileGroup(List<?> list,
            @Nullable Map<String, BiPredicate<EvalContext, String>> custom, boolean all) {
        if (list.isEmpty()) return all ? ALWAYS_TRUE : ALWAYS_FALSE;
        var clauses = new ConditionExpr[list.size()];
        int index = 0;
        for (Object element : list) {
            if (element == null) throw new IllegalArgumentException("Empty condition in list");
            clauses[index++] = compileObject(element, custom);
        }
        if (clauses.length == 1) return clauses[0];
        return ctx -> {
            for (ConditionExpr clause : clauses) {
                if (clause.test(ctx) != all) return !all;
            }
            return all;
        };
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

        int colon = atom.indexOf(':');
        if (colon > 0 && isKnownConditionPrefix(atom, colon, custom)) {
            return compilePrefixedCondition(atom, colon, custom);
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

        if (colon < 0 && custom != null) {
            String key = isNormalizedLowerAscii(atom) ? atom : atom.toLowerCase(Locale.ROOT);
            BiPredicate<EvalContext, String> pred = custom.get(key);
            if (pred != null) {
                return ctx -> pred.test(ctx, "");
            }
        }
        if (colon > 0 && !(atom.startsWith("{") && atom.endsWith("}")) && !(atom.startsWith("%") && atom.endsWith("%"))) {
            return compilePrefixedCondition(atom, colon, custom);
        }

        // Variable or placeholder truthiness: {var} / %papi%
        String braceKey = extractBraceKey(atom);
        if (braceKey != null) {
            var tokenEval = compileBraceString(braceKey, atom);
            return ctx -> {
                Boolean flag = ctx.boolVariable(braceKey);
                if (flag != null) return flag;
                return isTruthy(tokenEval.apply(ctx));
            };
        }
        var operand = compileValue(atom);
        return ctx -> isTruthy(operand.apply(ctx));
    }

    private static boolean isKnownConditionPrefix(
            String atom,
            int colon,
            @Nullable Map<String, BiPredicate<EvalContext, String>> custom
    ) {
        char first = atom.charAt(0);
        if (!((first >= 'a' && first <= 'z') || (first >= 'A' && first <= 'Z') || first == '_')) {
            return false;
        }
        int end = colon;
        while (end > 0 && atom.charAt(end - 1) <= ' ') end--;
        for (int i = 1; i < end; i++) {
            char c = atom.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_' || c == '-')) {
                return false;
            }
        }
        String prefix = atom.substring(0, end).toLowerCase(Locale.ROOT);
        return switch (prefix) {
            case "perm", "permission", "world", "context", "ctx", "tag", "chance" -> true;
            default -> custom != null && custom.containsKey(prefix);
        };
    }

    private static ConditionExpr compilePrefixedCondition(
            String atom,
            int colon,
            @Nullable Map<String, BiPredicate<EvalContext, String>> custom
    ) {
        String prefix = atom.substring(0, colon).trim().toLowerCase(Locale.ROOT);
        String arg = stripQuotes(atom.substring(colon + 1).trim());
        boolean dynamicArg = arg.indexOf('{') >= 0 || arg.indexOf('%') >= 0;
        if ("perm".equals(prefix) || "permission".equals(prefix)) {
            return dynamicArg
                    ? ctx -> ctx.player() != null && ctx.player().hasPermission(ctx.expand(arg))
                    : ctx -> ctx.player() != null && ctx.player().hasPermission(arg);
        }
        if ("world".equals(prefix)) {
            return dynamicArg
                    ? ctx -> ctx.player() != null && ctx.player().getWorld().getName().equalsIgnoreCase(ctx.expand(arg))
                    : ctx -> ctx.player() != null && ctx.player().getWorld().getName().equalsIgnoreCase(arg);
        }
        if ("context".equals(prefix) || "ctx".equals(prefix) || "tag".equals(prefix)) {
            String normTag = arg.toLowerCase(Locale.ROOT);
            return ctx -> ctx.hasContextTag(normTag);
        }
        if ("chance".equals(prefix)) {
            return compileChance(arg);
        }
        if (custom != null) {
            BiPredicate<EvalContext, String> pred = custom.get(prefix);
            if (pred != null) {
                return dynamicArg
                        ? ctx -> pred.test(ctx, ctx.expand(arg))
                        : ctx -> pred.test(ctx, arg);
            }
        }
        return ALWAYS_FALSE;
    }

    private static ConditionExpr compileIn(String leftRaw, String rightRaw) {
        String cleaned = stripQuotes(rightRaw);
        if (cleaned.startsWith("[") && cleaned.endsWith("]")) {
            cleaned = cleaned.substring(1, cleaned.length() - 1);
        }
        Set<String> itemSet = new HashSet<>();
        for (String token : cleaned.split(",")) {
            String t = stripQuotes(token.trim()).toLowerCase(Locale.ROOT);
            if (!t.isEmpty()) {
                itemSet.add(t);
            }
        }
        if (itemSet.isEmpty()) return ALWAYS_FALSE;
        Set<String> items = Set.copyOf(itemSet);
        String[] itemArray = items.toArray(String[]::new);
        String braceKey = extractVariableLookupKey(leftRaw.trim());
        if (braceKey != null) {
            var left = compileBraceString(braceKey, leftRaw.trim());
            return ctx -> {
                Object raw = ctx.rawVariable(braceKey);
                if (raw != null) return matchesRawSet(raw, items, itemArray);
                String lv = left.apply(ctx);
                return lv != null && containsNormalized(items, lv);
            };
        }
        var left = compileValue(leftRaw);
        return ctx -> {
            String lv = left.apply(ctx);
            return lv != null && containsNormalized(items, lv);
        };
    }

    private static ConditionExpr compileContains(String leftRaw, String rightRaw) {
        var right = compileValue(stripQuotes(rightRaw));
        var left = compileValue(leftRaw);
        return ctx -> {
            String lv = left.apply(ctx);
            String rv = right.apply(ctx);
            return lv != null && rv != null && containsIgnoreCase(lv, rv);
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

    private static java.util.function.IntPredicate compileOpPredicate(String op) {
        return switch (op) {
            case "==" -> cmp -> cmp == 0;
            case "!=" -> cmp -> cmp != 0;
            case ">=" -> cmp -> cmp >= 0;
            case "<=" -> cmp -> cmp <= 0;
            case ">" -> cmp -> cmp > 0;
            case "<" -> cmp -> cmp < 0;
            default -> _ -> false;
        };
    }

    private static ConditionExpr compileComparison(String leftRaw, String op, String rightRaw) {
        String leftTrimmed = leftRaw.trim();
        String rightTrimmed = rightRaw.trim();
        var pred = compileOpPredicate(op);
        boolean equality = "==".equals(op) || "!=".equals(op);
        boolean negateEq = "!=".equals(op);
        String leftBraceKey = extractVariableLookupKey(leftTrimmed);
        var leftD = tryCompileNumericOperand(leftTrimmed);
        var rightD = tryCompileNumericOperand(rightTrimmed);
        var left = compileOperand(leftTrimmed);
        var right = compileOperand(rightTrimmed);
        double constRight = parseStaticUnquotedDouble(rightTrimmed);
        boolean rightIsConstQuotedNonNumeric = isStaticQuotedNonNumeric(rightTrimmed);
        if (rightIsConstQuotedNonNumeric) {
            String rt = unquoteLiteral(rightTrimmed);
            if (equality && leftBraceKey != null) {
                return ctx -> {
                    Object raw = ctx.rawVariable(leftBraceKey);
                    boolean matched = raw != null ? equalsRawIgnoreCase(raw, rt)
                            : "".equalsIgnoreCase(rt);
                    return negateEq != matched;
                };
            }
            return ctx -> {
                String lv = left.apply(ctx);
                return pred.test((lv != null ? lv : "").compareToIgnoreCase(rt));
            };
        }
        if (equality && leftBraceKey != null && Double.isNaN(constRight)
                && rightTrimmed.indexOf('{') < 0 && rightTrimmed.indexOf('%') < 0
                && !isBareIdentifier(rightTrimmed)) {
            String rt = stripQuotes(rightTrimmed);
            return ctx -> {
                Object raw = ctx.rawVariable(leftBraceKey);
                boolean matched = raw != null ? equalsRawIgnoreCase(raw, rt)
                        : "".equalsIgnoreCase(rt);
                return negateEq != matched;
            };
        }
        if (leftD != null && rightD != null) {
            return ctx -> {
                double ln = leftD.applyAsDouble(ctx);
                double rn = rightD.applyAsDouble(ctx);
                if (!Double.isNaN(ln) && !Double.isNaN(rn)) {
                    return pred.test(Double.compare(ln, rn));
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
                return pred.test((lv != null ? lv : "").compareToIgnoreCase(rv != null ? rv : ""));
            };
        }
        if (!Double.isNaN(constRight) && leftD != null) {
            return ctx -> {
                double ln = leftD.applyAsDouble(ctx);
                if (!Double.isNaN(ln)) {
                    return pred.test(Double.compare(ln, constRight));
                }
                String lv = left.apply(ctx);
                return pred.test((lv != null ? lv : "").compareToIgnoreCase(rightTrimmed));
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
                if (!Double.isNaN(rn)) {
                    return pred.test(Double.compare(ln, rn));
                }
            }
            if (lv == null) {
                lv = left.apply(ctx);
                if (lv == null) lv = "";
            }
            if (rv == null) {
                rv = right.apply(ctx);
                if (rv == null) rv = "";
            }
            return pred.test(lv.compareToIgnoreCase(rv));
        };
    }

    private static boolean isStaticQuotedNonNumeric(String raw) {
        String t = raw.trim();
        if (t.length() < 2) return false;
        char q = t.charAt(0);
        if ((q != '"' && q != '\'') || t.charAt(t.length() - 1) != q) return false;
        String inner = t.substring(1, t.length() - 1);
        return inner.indexOf('{') < 0 && inner.indexOf('%') < 0 && Double.isNaN(tryParseFiniteDouble(inner));
    }

    private static String unquoteLiteral(String trimmed) {
        return trimmed.substring(1, trimmed.length() - 1);
    }

    private static double parseStaticUnquotedDouble(String raw) {
        String t = raw.trim();
        if (t.isEmpty() || t.indexOf('{') >= 0 || t.indexOf('%') >= 0) return Double.NaN;
        char q = t.charAt(0);
        if ((q == '"' || q == '\'') && t.length() >= 2 && t.charAt(t.length() - 1) == q) {
            return tryParseFiniteDouble(t.substring(1, t.length() - 1));
        }
        return tryParseFiniteDouble(t);
    }

    private static @Nullable java.util.function.ToDoubleFunction<EvalContext> tryCompileNumericOperand(String raw) {
        String t = raw.trim();
        if (t.isEmpty()) return null;
        if (t.startsWith("\"") || t.startsWith("'")) return null;
        String braceKey = extractBraceKey(t);
        if (braceKey != null) {
            long[] bounds = parseStaticRandomBounds(braceKey);
            if (bounds != null) {
                long min = bounds[0];
                long exclusiveMax = bounds[1] + 1L;
                return _ -> (double) ThreadLocalRandom.current().nextLong(min, exclusiveMax);
            }
            if ("player".equals(braceKey) || "uuid".equals(braceKey)) return null;
            return ctx -> {
                double n = ctx.numericVariable(braceKey);
                if (!Double.isNaN(n)) return n;
                String v = ctx.resolveVariable(braceKey);
                return v != null ? tryParseFiniteDouble(v) : Double.NaN;
            };
        }
        if (t.indexOf('{') >= 0 || t.indexOf('%') >= 0) return null;
        double lit = tryParseFiniteDouble(t);
        if (!Double.isNaN(lit)) {
            return _ -> lit;
        }
        if (isBareIdentifier(t) && !isLiteralKeyword(t)) {
            return ctx -> {
                double n = ctx.numericVariable(t);
                if (!Double.isNaN(n)) return n;
                String v = ctx.variable(t);
                return v != null ? tryParseFiniteDouble(v) : Double.NaN;
            };
        }
        return tryCompileVarArithmeticDouble(t);
    }

    private static Function<EvalContext, String> compileOperand(String raw) {
        String trimmed = raw.trim();
        if (trimmed.length() >= 2 && ((trimmed.startsWith("\"") && trimmed.endsWith("\""))
                || (trimmed.startsWith("'") && trimmed.endsWith("'")))) {
            String literal = trimmed.substring(1, trimmed.length() - 1);
            if (literal.indexOf('{') >= 0) return ctx -> ctx.expand(literal);
            if (literal.indexOf('%') >= 0) {
                var template = com.aether.text.placeholder.CompiledPlaceholderTemplate.compile(literal);
                return ctx -> {
                    var player = ctx.player();
                    return template.evaluatePlain(com.aether.text.AetherText.externalPlaceholderBackend(), player, player);
                };
            }
            return ctx -> literal;
        }
        return compileValue(trimmed);
    }

    private static Function<EvalContext, String> compileValue(String token) {
        String braceKey = extractBraceKey(token);
        if (braceKey != null) {
            return compileBraceString(braceKey, token);
        }
        if (token.indexOf('{') >= 0) {
            return ctx -> ctx.expand(token);
        }
        if (token.indexOf('%') >= 0) {
            var template = com.aether.text.placeholder.CompiledPlaceholderTemplate.compile(token);
            return ctx -> {
                var player = ctx.player();
                return template.evaluatePlain(com.aether.text.AetherText.externalPlaceholderBackend(), player, player);
            };
        }
        // Bare identifier (e.g. oneblock_phase_order, daily_sell_income): resolve from EvalContext variables if present!
        if (isBareIdentifier(token) && !isLiteralKeyword(token)) {
            return ctx -> {
                String direct = ctx.variable(token);
                return direct != null ? direct : token;
            };
        }
        // Arithmetic expression with bare variable identifiers (e.g. "50000 * oneblock_quota_mult"): compile once via MathEngine!
        var mathEval = tryCompileVarArithmetic(token);
        if (mathEval != null) {
            return mathEval;
        }
        return ctx -> token;
    }

    private static boolean isLiteralKeyword(String token) {
        return "true".equalsIgnoreCase(token) || "false".equalsIgnoreCase(token) || "null".equalsIgnoreCase(token);
    }

    private static boolean isBareIdentifier(String s) {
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

    private static ConditionExpr compileChance(String rawArg) {
        String arg = rawArg.trim();
        if (arg.isEmpty()) return ALWAYS_FALSE;
        boolean dynamic = arg.indexOf('{') >= 0 || arg.indexOf('%') >= 0 || isBareIdentifier(arg);
        if (!dynamic) {
            double prob = parseChanceProbability(arg);
            if (prob <= 0.0) return ALWAYS_FALSE;
            if (prob >= 1.0) return ALWAYS_TRUE;
            return ctx -> ThreadLocalRandom.current().nextDouble() < prob;
        }
        var operand = compileValue(arg);
        return ctx -> {
            String resolved = operand.apply(ctx);
            double prob = parseChanceProbability(resolved != null ? resolved : "");
            return prob > 0.0 && (prob >= 1.0 || ThreadLocalRandom.current().nextDouble() < prob);
        };
    }

    private static double parseChanceProbability(String raw) {
        if (raw == null) return 0.0;
        String s = raw.trim();
        if (s.isEmpty()) return 0.0;
        boolean percent = s.endsWith("%");
        if (percent) s = s.substring(0, s.length() - 1).trim();
        double n = tryParseFiniteDouble(s);
        if (!Double.isFinite(n) || n <= 0.0) return 0.0;
        double prob = (percent || n > 1.0) ? (n / 100.0) : n;
        return Math.clamp(prob, 0.0, 1.0);
    }

    private static boolean isMathReserved(String ident) {
        return switch (ident.toLowerCase(Locale.ROOT)) {
            case "min", "max", "abs", "floor", "ceil", "round", "pow", "sqrt",
                    "exp", "log", "ln", "sin", "cos", "tan", "clamp", "pi", "e" -> true;
            default -> false;
        };
    }

    private static @Nullable Function<EvalContext, String> tryCompileVarArithmetic(String expr) {
        var fn = tryCompileVarArithmeticDouble(expr);
        if (fn == null) return null;
        return ctx -> {
            double val = fn.applyAsDouble(ctx);
            return Double.isFinite(val) ? Double.toString(val) : expr;
        };
    }

    private static @Nullable java.util.function.ToDoubleFunction<EvalContext> tryCompileVarArithmeticDouble(String expr) {
        boolean hasOp = false;
        boolean hasDigit = false;
        List<String> varNames = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int len = expr.length();
        for (int i = 0; i < len; ) {
            char c = expr.charAt(i);
            if (c == '+' || c == '-' || c == '*' || c == '/' || c == '%' || c == '^') {
                hasOp = true;
                i++;
            } else if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_') {
                int start = i;
                i++;
                while (i < len) {
                    char n = expr.charAt(i);
                    if ((n >= 'a' && n <= 'z') || (n >= 'A' && n <= 'Z') || (n >= '0' && n <= '9') || n == '_') i++;
                    else break;
                }
                String ident = expr.substring(start, i);
                if (!isMathReserved(ident) && seen.add(ident)) {
                    varNames.add(ident);
                }
            } else if (c >= '0' && c <= '9') {
                hasDigit = true;
                i++;
            } else if (c == '.' || c == '(' || c == ')' || c == ',' || Character.isWhitespace(c)) {
                i++;
            } else {
                return null;
            }
        }
        if (!hasOp) return null;
        if (varNames.isEmpty()) {
            if (!hasDigit || looksLikeIsoDate(expr)) return null;
            try {
                double folded = com.aether.math.MathEngine.compileSafe(expr).evaluate();
                return Double.isFinite(folded) ? _ -> folded : null;
            } catch (RuntimeException ex) {
                return null;
            }
        }
        try {
            String[] names = varNames.toArray(String[]::new);
            var compiled = com.aether.math.MathEngine.compileSafe(expr, names);
            return ctx -> {
                double[] args = new double[names.length];
                for (int i = 0; i < names.length; i++) {
                    double parsed = ctx.numericVariable(names[i]);
                    if (Double.isNaN(parsed)) {
                        String raw = ctx.variable(names[i]);
                        if (raw == null) return Double.NaN;
                        parsed = tryParseFiniteDouble(raw);
                        if (Double.isNaN(parsed)) return Double.NaN;
                    }
                    args[i] = parsed;
                }
                double val = compiled.evaluate(args);
                return Double.isFinite(val) ? val : Double.NaN;
            };
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static boolean looksLikeIsoDate(String s) {
        return s.length() == 10 && s.charAt(4) == '-' && s.charAt(7) == '-'
                && Character.isDigit(s.charAt(0)) && Character.isDigit(s.charAt(9));
    }

    private static @Nullable String extractVariableLookupKey(String token) {
        String key = extractBraceKey(token);
        if (key == null || "player".equals(key) || "uuid".equals(key) || key.startsWith("random:")) {
            return null;
        }
        return key;
    }

    private static @Nullable String extractBraceKey(String token) {
        int len = token.length();
        if (len <= 2 || token.charAt(0) != '{' || token.charAt(len - 1) != '}') return null;
        if (token.indexOf('{', 1) >= 0 || token.indexOf('}') != len - 1) return null;
        String key = token.substring(1, len - 1).trim();
        return key.isEmpty() ? null : key;
    }

    private static long @Nullable [] parseStaticRandomBounds(String key) {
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

    private static Function<EvalContext, String> compileBraceString(String key, String rawToken) {
        if ("player".equals(key)) {
            return ctx -> {
                Player p = ctx.player();
                return p != null ? p.getName() : "";
            };
        }
        if ("uuid".equals(key)) {
            return ctx -> {
                Player p = ctx.player();
                return p != null ? p.getUniqueId().toString() : "";
            };
        }
        long[] bounds = parseStaticRandomBounds(key);
        if (bounds != null) {
            long min = bounds[0];
            long exclusiveMax = bounds[1] + 1L;
            return _ -> Long.toString(ThreadLocalRandom.current().nextLong(min, exclusiveMax));
        }
        boolean hasPercent = rawToken.indexOf('%') >= 0;
        return hasPercent ? ctx -> {
            String direct = ctx.variable(key);
            if (direct != null) return direct;
            String expanded = ctx.expand(rawToken);
            return expanded.equals(rawToken) ? "" : expanded;
        } : ctx -> {
            String direct = ctx.variable(key);
            return direct != null ? direct : "";
        };
    }

    private static boolean isNormalizedLowerAscii(String s) {
        int len = s.length();
        if (len == 0) return true;
        if (s.charAt(0) <= ' ' || s.charAt(len - 1) <= ' ') return false;
        for (int i = 0; i < len; i++) {
            char c = s.charAt(i);
            if ((c >= 'A' && c <= 'Z') || c > 0x7F) return false;
        }
        return true;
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
            } catch (IllegalArgumentException ignored) {
            }
        }
        if (raw instanceof Enum<?> e) {
            return e.name().equalsIgnoreCase(expected);
        }
        return raw.toString().equalsIgnoreCase(expected);
    }

    private static boolean containsIgnoreCase(String haystack, String needle) {
        int nLen = needle.length();
        if (nLen == 0) return true;
        int limit = haystack.length() - nLen;
        for (int i = 0; i <= limit; i++) {
            if (haystack.regionMatches(true, i, needle, 0, nLen)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isTruthy(@Nullable String val) {
        if (val == null) return false;
        int start = 0;
        int end = val.length();
        while (start < end && Character.isWhitespace(val.charAt(start))) start++;
        while (end > start && Character.isWhitespace(val.charAt(end - 1))) end--;
        int len = end - start;
        if (len == 0) return false;
        return switch (len) {
            case 1 -> val.charAt(start) != '0';
            case 2 -> !val.regionMatches(true, start, "no", 0, 2);
            case 3 -> !val.regionMatches(true, start, "off", 0, 3);
            case 4 -> !val.regionMatches(true, start, "null", 0, 4);
            case 5 -> !val.regionMatches(true, start, "false", 0, 5);
            default -> true;
        };
    }

    /** Zero-exception numeric fast path; returns {@link Double#NaN} for non-numeric or non-finite inputs. */
    private static double tryParseFiniteDouble(String s) {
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
