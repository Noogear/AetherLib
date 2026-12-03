package com.aether.gui.menu;

import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiPredicate;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Startup-compiled Aether declarative menu condition evaluator supporting:
 * <ul>
 *   <li>Logical operators {@code ||}, {@code &&}, {@code !}, and parentheses {@code (...)}</li>
 *   <li>Numeric &amp; string comparisons: {@code ==}, {@code !=}, {@code >=}, {@code <=}, {@code >}, {@code <},
 *       {@code in}, {@code contains}, {@code matches}</li>
 *   <li>Boolean session variable truthiness: {@code {var}} / {@code !{var}}</li>
 *   <li>Built-in predicates: {@code perm:<node>}, {@code context:<tag>}, and custom {@code <name>:<arg>}</li>
 * </ul>
 */
@FunctionalInterface
public interface MenuCondition {

    MenuCondition ALWAYS_TRUE = (player, session) -> true;
    MenuCondition ALWAYS_FALSE = (player, session) -> false;

    boolean test(@Nullable Player player, MenuSession session);

    static MenuCondition compile(
            @Nullable String expression,
            Map<String, BiPredicate<Player, String>> customEvaluators
    ) {
        if (expression == null || expression.isBlank()) {
            return ALWAYS_TRUE;
        }
        return parseOr(expression.trim(), customEvaluators);
    }

    private static MenuCondition parseOr(String expr, Map<String, BiPredicate<Player, String>> custom) {
        List<String> parts = splitTopLevel(expr, "||");
        if (parts.size() > 1) {
            List<MenuCondition> clauses = new ArrayList<>(parts.size());
            for (String p : parts) {
                clauses.add(parseAnd(p, custom));
            }
            return (player, session) -> {
                for (int i = 0, n = clauses.size(); i < n; i++) {
                    if (clauses.get(i).test(player, session)) return true;
                }
                return false;
            };
        }
        return parseAnd(expr, custom);
    }

    private static MenuCondition parseAnd(String expr, Map<String, BiPredicate<Player, String>> custom) {
        List<String> parts = splitTopLevel(expr, "&&");
        if (parts.size() > 1) {
            List<MenuCondition> clauses = new ArrayList<>(parts.size());
            for (String p : parts) {
                clauses.add(parseUnary(p, custom));
            }
            return (player, session) -> {
                for (int i = 0, n = clauses.size(); i < n; i++) {
                    if (!clauses.get(i).test(player, session)) return false;
                }
                return true;
            };
        }
        return parseUnary(expr, custom);
    }

    private static MenuCondition parseUnary(String expr, Map<String, BiPredicate<Player, String>> custom) {
        String s = expr.trim();
        if (s.startsWith("!") && !s.startsWith("!=")) {
            MenuCondition inner = parseUnary(s.substring(1), custom);
            return (player, session) -> !inner.test(player, session);
        }
        if (s.startsWith("(") && s.endsWith(")") && isMatchingOuterParens(s)) {
            return parseOr(s.substring(1, s.length() - 1), custom);
        }
        return parseAtom(s, custom);
    }

    private static MenuCondition parseAtom(String atom, Map<String, BiPredicate<Player, String>> custom) {
        int inIdx = findTopLevelOp(atom, " in ");
        if (inIdx > 0) {
            String left = atom.substring(0, inIdx).trim();
            String right = atom.substring(inIdx + 4).trim();
            return compileIn(left, right);
        }
        int containsIdx = findTopLevelOp(atom, " contains ");
        if (containsIdx > 0) {
            String left = atom.substring(0, containsIdx).trim();
            String right = atom.substring(containsIdx + 10).trim();
            return compileContains(left, right);
        }
        int matchesIdx = findTopLevelOp(atom, " matches ");
        if (matchesIdx > 0) {
            String left = atom.substring(0, matchesIdx).trim();
            String right = atom.substring(matchesIdx + 9).trim();
            return compileMatches(left, right);
        }
        for (String op : new String[]{">=", "<=", "==", "!=", ">", "<"}) {
            int idx = findTopLevelOp(atom, op);
            if (idx > 0) {
                String left = atom.substring(0, idx).trim();
                String right = atom.substring(idx + op.length()).trim();
                return compileComparison(left, op, right);
            }
        }
        int colon = atom.indexOf(':');
        if (colon <= 0) {
            String braceKey = extractBraceKey(atom);
            if (braceKey != null) {
                return (player, session) -> isTruthy(resolveSessionValue(session, player, braceKey));
            }
            return (player, session) -> player != null && player.hasPermission(atom);
        }
        String type = atom.substring(0, colon).trim().toLowerCase(Locale.ROOT);
        String arg = atom.substring(colon + 1).trim();

        return switch (type) {
            case "perm" -> (player, session) -> player != null && player.hasPermission(arg);
            case "context" -> {
                String expected = arg.toLowerCase(Locale.ROOT);
                yield (player, session) -> expected.equalsIgnoreCase(session.contextTag());
            }
            default -> {
                BiPredicate<Player, String> evaluator = custom != null ? custom.get(type) : null;
                if (evaluator != null) {
                    yield (player, session) -> player != null && evaluator.test(player, arg);
                }
                MenuConditionSupport.warnUnknownPrefix(type, atom);
                yield ALWAYS_TRUE;
            }
        };
    }

    private static boolean isTruthy(@Nullable String val) {
        if (val == null || val.isBlank()) {
            return false;
        }
        String norm = val.trim().toLowerCase(Locale.ROOT);
        return !norm.equals("false") && !norm.equals("no") && !norm.equals("off")
                && !norm.equals("0") && !norm.equals("0.0") && !norm.equals("null");
    }

    private static MenuCondition compileContains(String leftExpr, String rightExpr) {
        String leftKey = extractBraceKey(leftExpr);
        String rightKey = extractBraceKey(rightExpr);
        String leftLit = stripQuotes(leftExpr);
        String rightLit = stripQuotes(rightExpr);
        return (player, session) -> {
            String lVal = (leftKey != null ? resolveSessionValue(session, player, leftKey) : leftLit).toLowerCase(Locale.ROOT);
            String rVal = (rightKey != null ? resolveSessionValue(session, player, rightKey) : rightLit).toLowerCase(Locale.ROOT);
            return lVal.contains(rVal);
        };
    }

    private static MenuCondition compileMatches(String leftExpr, String rightExpr) {
        String leftKey = extractBraceKey(leftExpr);
        String rightKey = extractBraceKey(rightExpr);
        String leftLit = stripQuotes(leftExpr);
        String rightLit = stripQuotes(rightExpr);
        if (rightKey == null) {
            Pattern compiled;
            try {
                compiled = Pattern.compile(rightLit);
            } catch (PatternSyntaxException ex) {
                MenuConditionSupport.warnInvalidRegex(rightLit, ex);
                return ALWAYS_FALSE;
            }
            return (player, session) -> {
                String lVal = leftKey != null ? resolveSessionValue(session, player, leftKey) : leftLit;
                return compiled.matcher(lVal).matches();
            };
        }
        return (player, session) -> {
            String lVal = leftKey != null ? resolveSessionValue(session, player, leftKey) : leftLit;
            String rVal = resolveSessionValue(session, player, rightKey);
            try {
                return Pattern.compile(rVal).matcher(lVal).matches();
            } catch (PatternSyntaxException ex) {
                return false;
            }
        };
    }

    private static MenuCondition compileIn(String leftExpr, String rightExpr) {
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
        return (player, session) -> {
            String lVal = (leftKey != null ? resolveSessionValue(session, player, leftKey) : leftLit).toLowerCase(Locale.ROOT);
            for (int i = 0, n = allowed.size(); i < n; i++) {
                if (allowed.get(i).equals(lVal)) {
                    return true;
                }
            }
            return false;
        };
    }

    private static MenuCondition compileComparison(String leftExpr, String op, String rightExpr) {
        String leftKey = extractBraceKey(leftExpr);
        String rightKey = extractBraceKey(rightExpr);
        String leftLit = stripQuotes(leftExpr);
        String rightLit = stripQuotes(rightExpr);
        Double leftNum = leftKey == null ? tryParseDouble(leftLit) : null;
        Double rightNum = rightKey == null ? tryParseDouble(rightLit) : null;

        return (player, session) -> {
            String lVal = leftKey != null ? resolveSessionValue(session, player, leftKey) : leftLit;
            String rVal = rightKey != null ? resolveSessionValue(session, player, rightKey) : rightLit;
            Double ln = leftKey != null ? tryParseDouble(lVal) : leftNum;
            Double rn = rightKey != null ? tryParseDouble(rVal) : rightNum;
            if (op.equals("==")) {
                if (ln != null && rn != null) {
                    return Math.abs(ln - rn) < 1e-9;
                }
                return lVal.equalsIgnoreCase(rVal);
            }
            if (op.equals("!=")) {
                if (ln != null && rn != null) {
                    return Math.abs(ln - rn) >= 1e-9;
                }
                return !lVal.equalsIgnoreCase(rVal);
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

    private static String resolveSessionValue(MenuSession session, @Nullable Player player, String key) {
        return session.resolveConditionValue(key, player);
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
                // Avoid matching '>' inside '>=' or '<' inside '<='
                if (opLen == 1 && i + 1 < n && s.charAt(i + 1) == '=') continue;
                return i;
            }
        }
        return -1;
    }
}

final class MenuConditionSupport {
    private static final Logger LOGGER = Logger.getLogger(MenuCondition.class.getName());
    private static final Set<String> WARNED_UNKNOWN_PREFIXES = ConcurrentHashMap.newKeySet();

    private MenuConditionSupport() {
    }

    static void warnUnknownPrefix(String prefix, String fullAtom) {
        if (WARNED_UNKNOWN_PREFIXES.add(prefix)) {
            LOGGER.warning("Unknown menu condition prefix '" + prefix + "' in '" + fullAtom
                    + "' (no custom evaluator registered); defaulting to true.");
        }
    }

    static void warnInvalidRegex(String pattern, PatternSyntaxException ex) {
        if (WARNED_UNKNOWN_PREFIXES.add("regex:" + pattern)) {
            LOGGER.warning("Invalid regex pattern '" + pattern + "' in menu condition: " + ex.getMessage());
        }
    }
}
