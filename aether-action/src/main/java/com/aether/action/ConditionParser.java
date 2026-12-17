package com.aether.action;

import com.aether.math.MathEngine;
import com.aether.text.AetherText;
import com.aether.text.placeholder.CompiledPlaceholderTemplate;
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
import java.util.function.Function;
import java.util.function.ToDoubleFunction;

import static com.aether.action.ConditionTokenizer.*;

/**
 * Recursive-descent parser and operand compiler producing {@link ConditionExpr} evaluators.
 */
public final class ConditionParser {

    private ConditionParser() {}

    public static ConditionExpr compile(
            @Nullable String expression,
            @Nullable Map<String, ConditionType> conditions
    ) {
        if (expression == null || expression.isBlank()) {
            return ConditionExpr.ALWAYS_TRUE;
        }
        Map<String, ConditionType> effective = conditions != null ? conditions : CoreActionTypes.defaultConditions();
        return parseOr(expression.trim(), effective);
    }

    public static ConditionExpr compileObject(
            @Nullable Object raw,
            @Nullable Map<String, ConditionType> conditions
    ) {
        Map<String, ConditionType> effective = conditions != null ? conditions : CoreActionTypes.defaultConditions();
        return switch (raw) {
            case null -> ConditionExpr.ALWAYS_TRUE;
            case Boolean value -> value ? ConditionExpr.ALWAYS_TRUE : ConditionExpr.ALWAYS_FALSE;
            case String text -> compile(text, effective);
            case List<?> list -> compileGroup(list, effective, true);
            case ConfigurationSection section -> compileObject(section.getValues(false), effective);
            case Map<?, ?> map -> {
                if (map.size() != 1) throw new IllegalArgumentException("Condition requires one of all, any, not");
                var entry = map.entrySet().iterator().next();
                yield switch (String.valueOf(entry.getKey())) {
                    case "all" -> compileGroup(requireConditions(entry.getValue(), "all"), effective, true);
                    case "any" -> compileGroup(requireConditions(entry.getValue(), "any"), effective, false);
                    case "not" -> {
                        if (entry.getValue() == null) throw new IllegalArgumentException("not requires a condition");
                        ConditionExpr inner = compileObject(entry.getValue(), effective);
                        yield ctx -> !inner.test(ctx);
                    }
                    default -> throw new IllegalArgumentException("Unknown condition operator: " + entry.getKey());
                };
            }
            default -> throw new IllegalArgumentException("Expected a condition expression, list, or map");
        };
    }

    static ConditionExpr compileChance(String rawArg) {
        String arg = rawArg.trim();
        if (arg.isEmpty()) return ConditionExpr.ALWAYS_FALSE;
        boolean dynamic = arg.indexOf('{') >= 0 || arg.indexOf('%') >= 0 || isBareIdentifier(arg);
        if (!dynamic) {
            double prob = parseChanceProbability(arg);
            if (prob <= 0.0) return ConditionExpr.ALWAYS_FALSE;
            if (prob >= 1.0) return ConditionExpr.ALWAYS_TRUE;
            return _ -> ThreadLocalRandom.current().nextDouble() < prob;
        }
        var operand = compileValue(arg);
        return ctx -> {
            String resolved = operand.apply(ctx);
            double prob = parseChanceProbability(resolved != null ? resolved : "");
            return prob > 0.0 && (prob >= 1.0 || ThreadLocalRandom.current().nextDouble() < prob);
        };
    }

    private static List<?> requireConditions(Object raw, String operator) {
        if (raw instanceof List<?> list) return list;
        throw new IllegalArgumentException(operator + " requires a list of conditions");
    }

    private static ConditionExpr compileGroup(List<?> list, Map<String, ConditionType> conditions, boolean all) {
        if (list.isEmpty()) return all ? ConditionExpr.ALWAYS_TRUE : ConditionExpr.ALWAYS_FALSE;
        var clauses = new ConditionExpr[list.size()];
        int index = 0;
        for (Object element : list) {
            if (element == null) throw new IllegalArgumentException("Empty condition in list");
            clauses[index++] = compileObject(element, conditions);
        }
        if (clauses.length == 1) return clauses[0];
        return ctx -> {
            for (ConditionExpr clause : clauses) {
                if (clause.test(ctx) != all) return !all;
            }
            return all;
        };
    }

    private static ConditionExpr parseOr(String expr, Map<String, ConditionType> conditions) {
        List<String> parts = splitTopLevel(expr, "||");
        if (parts.size() > 1) {
            ConditionExpr[] clauses = new ConditionExpr[parts.size()];
            for (int i = 0; i < parts.size(); i++) clauses[i] = parseAnd(parts.get(i), conditions);
            return ctx -> {
                for (ConditionExpr clause : clauses) if (clause.test(ctx)) return true;
                return false;
            };
        }
        return parseAnd(expr, conditions);
    }

    private static ConditionExpr parseAnd(String expr, Map<String, ConditionType> conditions) {
        List<String> parts = splitTopLevel(expr, "&&");
        if (parts.size() > 1) {
            ConditionExpr[] clauses = new ConditionExpr[parts.size()];
            for (int i = 0; i < parts.size(); i++) clauses[i] = parseUnary(parts.get(i), conditions);
            return ctx -> {
                for (ConditionExpr clause : clauses) if (!clause.test(ctx)) return false;
                return true;
            };
        }
        return parseUnary(expr, conditions);
    }

    private static ConditionExpr parseUnary(String expr, Map<String, ConditionType> conditions) {
        String s = expr.trim();
        if (s.startsWith("!") && !s.startsWith("!=")) {
            ConditionExpr inner = parseUnary(s.substring(1), conditions);
            return ctx -> !inner.test(ctx);
        }
        if (s.startsWith("(") && s.endsWith(")") && isMatchingOuterParens(s)) {
            return parseOr(s.substring(1, s.length() - 1), conditions);
        }
        return parseAtom(s, conditions);
    }

    private static ConditionExpr parseAtom(String atom, Map<String, ConditionType> conditions) {
        if (atom.isEmpty() || "true".equalsIgnoreCase(atom)) return ConditionExpr.ALWAYS_TRUE;
        if ("false".equalsIgnoreCase(atom)) return ConditionExpr.ALWAYS_FALSE;

        int colon = atom.indexOf(':');
        if (colon > 0 && isKnownConditionPrefix(atom, colon, conditions)) {
            return compilePrefixedCondition(atom, colon, conditions);
        }
        int inIdx = findTopLevelOp(atom, " in ");
        if (inIdx > 0) return ConditionComparator.compileIn(atom.substring(0, inIdx).trim(), atom.substring(inIdx + 4).trim());
        int containsIdx = findTopLevelOp(atom, " contains ");
        if (containsIdx > 0) return ConditionComparator.compileContains(atom.substring(0, containsIdx).trim(), atom.substring(containsIdx + 10).trim());
        int matchesIdx = findTopLevelOp(atom, " matches ");
        if (matchesIdx > 0) return ConditionComparator.compileMatches(atom.substring(0, matchesIdx).trim(), atom.substring(matchesIdx + 9).trim());

        for (ConditionComparator.Op op : ConditionComparator.ORDERED_OPS) {
            int idx = findTopLevelOp(atom, op.symbol());
            if (idx > 0) {
                return ConditionComparator.compileComparison(
                        atom.substring(0, idx).trim(), op, atom.substring(idx + op.symbol().length()).trim());
            }
        }
        if (colon < 0) {
            String key = isNormalizedLowerAscii(atom) ? atom : atom.toLowerCase(Locale.ROOT);
            ConditionType type = conditions.get(key);
            if (type != null) {
                ConditionExpr compiled = type.compiler().apply("");
                return compiled != null ? compiled : ConditionExpr.ALWAYS_FALSE;
            }
        }
        if (colon > 0 && !(atom.startsWith("{") && atom.endsWith("}")) && !(atom.startsWith("%") && atom.endsWith("%"))) {
            return compilePrefixedCondition(atom, colon, conditions);
        }
        String braceKey = extractBraceKey(atom);
        if (braceKey != null) {
            var tokenEval = compileBraceString(braceKey, atom);
            return ctx -> {
                Boolean flag = ctx.boolVariable(braceKey);
                if (flag != null) return flag;
                return ConditionComparator.isTruthy(tokenEval.apply(ctx));
            };
        }
        var operand = compileValue(atom);
        return ctx -> ConditionComparator.isTruthy(operand.apply(ctx));
    }

    private static boolean isKnownConditionPrefix(String atom, int colon, Map<String, ConditionType> conditions) {
        char first = atom.charAt(0);
        if (!((first >= 'a' && first <= 'z') || (first >= 'A' && first <= 'Z') || first == '_')) return false;
        int end = colon;
        while (end > 0 && atom.charAt(end - 1) <= ' ') end--;
        for (int i = 1; i < end; i++) {
            char c = atom.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_' || c == '-')) {
                return false;
            }
        }
        return conditions.containsKey(atom.substring(0, end).toLowerCase(Locale.ROOT));
    }

    private static ConditionExpr compilePrefixedCondition(String atom, int colon, Map<String, ConditionType> conditions) {
        String prefix = atom.substring(0, colon).trim().toLowerCase(Locale.ROOT);
        String arg = stripQuotes(atom.substring(colon + 1).trim());
        ConditionType type = conditions.get(prefix);
        if (type == null) return ConditionExpr.ALWAYS_FALSE;
        ConditionExpr compiled = type.compiler().apply(arg);
        return compiled != null ? compiled : ConditionExpr.ALWAYS_FALSE;
    }

    static @Nullable ToDoubleFunction<EvalContext> tryCompileNumericOperand(String raw) {
        String t = raw.trim();
        if (t.isEmpty() || t.startsWith("\"") || t.startsWith("'")) return null;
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
        if (!Double.isNaN(lit)) return _ -> lit;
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

    static Function<EvalContext, String> compileOperand(String raw) {
        String trimmed = raw.trim();
        if (trimmed.length() >= 2 && ((trimmed.startsWith("\"") && trimmed.endsWith("\""))
                || (trimmed.startsWith("'") && trimmed.endsWith("'")))) {
            String literal = trimmed.substring(1, trimmed.length() - 1);
            if (literal.indexOf('{') >= 0) return ctx -> ctx.expand(literal);
            if (literal.indexOf('%') >= 0) {
                var template = CompiledPlaceholderTemplate.compile(literal);
                return ctx -> {
                    var player = ctx.player();
                    return template.evaluatePlain(AetherText.externalPlaceholderBackend(), player, player);
                };
            }
            return _ -> literal;
        }
        return compileValue(trimmed);
    }

    static Function<EvalContext, String> compileValue(String token) {
        String braceKey = extractBraceKey(token);
        if (braceKey != null) return compileBraceString(braceKey, token);
        if (token.indexOf('{') >= 0) return ctx -> ctx.expand(token);
        if (token.indexOf('%') >= 0) {
            var template = CompiledPlaceholderTemplate.compile(token);
            return ctx -> {
                var player = ctx.player();
                return template.evaluatePlain(AetherText.externalPlaceholderBackend(), player, player);
            };
        }
        if (isBareIdentifier(token) && !isLiteralKeyword(token)) {
            return ctx -> {
                String direct = ctx.variable(token);
                return direct != null ? direct : token;
            };
        }
        var mathEval = tryCompileVarArithmetic(token);
        return mathEval != null ? mathEval : _ -> token;
    }

    static Function<EvalContext, String> compileBraceString(String key, String rawToken) {
        if ("player".equals(key)) {
            return ctx -> { Player p = ctx.player(); return p != null ? p.getName() : ""; };
        }
        if ("uuid".equals(key)) {
            return ctx -> { Player p = ctx.player(); return p != null ? p.getUniqueId().toString() : ""; };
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

    private static double parseChanceProbability(@Nullable String raw) {
        if (raw == null) return 0.0;
        String s = raw.trim();
        if (s.isEmpty()) return 0.0;
        boolean percent = s.endsWith("%");
        if (percent) s = s.substring(0, s.length() - 1).trim();
        double n = tryParseFiniteDouble(s);
        if (!Double.isFinite(n) || n <= 0.0) return 0.0;
        return Math.clamp((percent || n > 1.0) ? (n / 100.0) : n, 0.0, 1.0);
    }

    private static @Nullable Function<EvalContext, String> tryCompileVarArithmetic(String expr) {
        var fn = tryCompileVarArithmeticDouble(expr);
        if (fn == null) return null;
        return ctx -> {
            double val = fn.applyAsDouble(ctx);
            return Double.isFinite(val) ? Double.toString(val) : expr;
        };
    }

    private static @Nullable ToDoubleFunction<EvalContext> tryCompileVarArithmeticDouble(String expr) {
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
                int start = i++;
                while (i < len) {
                    char n = expr.charAt(i);
                    if ((n >= 'a' && n <= 'z') || (n >= 'A' && n <= 'Z') || (n >= '0' && n <= '9') || n == '_') i++;
                    else break;
                }
                String ident = expr.substring(start, i);
                if (!isMathReserved(ident) && seen.add(ident)) varNames.add(ident);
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
                double folded = MathEngine.compileSafe(expr).evaluate();
                return Double.isFinite(folded) ? _ -> folded : null;
            } catch (RuntimeException ex) {
                return null;
            }
        }
        try {
            String[] names = varNames.toArray(String[]::new);
            var compiled = MathEngine.compileSafe(expr, names);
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
}
