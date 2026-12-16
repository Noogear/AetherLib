package com.aether.math.bound;

import com.aether.math.MathEngine;
import com.aether.math.MathFunction;
import com.aether.math.MathNode;
import com.aether.math.MathNode.*;
import com.aether.math.MathParser;
import com.aether.math.Operator;
import com.aether.math.bound.BoundNumber.DoubleInput;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-JVM, single-pass AOT expression normalizer and adaptive {@link BoundNumber} specializer
 * powered by {@link MathEngine#parseCanonical}.
 *
 * <p>Pure constants collapse to {@link BoundNumber.Const}; 1- and 2-variable affine / clamped-affine
 * forms bypass hidden-class generation completely via FMA; genuinely nonlinear forms compile their
 * already-folded canonical AST with hoisted constant slots (zero per-player hidden class leaks).
 */
public final class FormulaBinder {

    private static final Pattern IDENT = Pattern.compile("\\b([a-zA-Z_][a-zA-Z0-9_]*)\\b");

    @FunctionalInterface
    public interface VariableBindingResolver<S> {
        DoubleInput<S> resolve(String varName, Map<String, Double> constantVars);
    }

    private record Linear1(String varName, double scale, double offset) {}
    private record Linear2(String varX, double scaleX, String varY, double scaleY, double offset) {}

    private FormulaBinder() {}

    public static <S> BoundNumber<S> bindObject(
            @Nullable Object raw,
            double fallback,
            boolean convertTimeToTicks,
            Map<String, Double> constantVars,
            Map<String, String> dynamicVarExprs,
            @Nullable UnaryOperator<String> preNormalize,
            @Nullable UnaryOperator<String> postInline,
            VariableBindingResolver<S> resolver
    ) {
        if (raw == null) return BoundNumber.constant(fallback);
        if (raw instanceof Number n) return BoundNumber.constant(n.doubleValue());
        if (raw instanceof Boolean b) return b ? BoundNumber.one() : BoundNumber.zero();
        String text = raw.toString().trim();
        if (text.isEmpty()) return BoundNumber.constant(fallback);
        return bind(text, fallback, convertTimeToTicks, constantVars, dynamicVarExprs, preNormalize, postInline, resolver);
    }

    public static <S> BoundNumber<S> bindDurationTicks(
            @Nullable Object raw,
            long fallbackTicks,
            Map<String, Double> constantVars,
            Map<String, String> dynamicVarExprs,
            @Nullable UnaryOperator<String> preNormalize,
            @Nullable UnaryOperator<String> postInline,
            VariableBindingResolver<S> resolver
    ) {
        if (raw == null) return BoundNumber.constant(fallbackTicks);
        if (raw instanceof Number n) return BoundNumber.constant(Math.max(0.0, n.doubleValue()));
        String text = raw.toString().trim();
        if (text.isEmpty()) return BoundNumber.constant(fallbackTicks);
        if (text.indexOf('%') < 0) {
            try {
                return BoundNumber.constant(UnitParser.parseTicks(text, fallbackTicks, false));
            } catch (IllegalArgumentException ignored) {
            }
        }
        return bind(text, fallbackTicks, true, constantVars, dynamicVarExprs, preNormalize, postInline, resolver);
    }

    public static <S> BoundNumber<S> bindDurationMillis(
            @Nullable Object raw,
            long fallbackMillis,
            Map<String, Double> constantVars,
            Map<String, String> dynamicVarExprs,
            @Nullable UnaryOperator<String> preNormalize,
            @Nullable UnaryOperator<String> postInline,
            VariableBindingResolver<S> resolver
    ) {
        if (raw == null) return BoundNumber.constant(fallbackMillis);
        if (raw instanceof Number n) return BoundNumber.constant(Math.max(0.0, n.doubleValue()));
        String text = raw.toString().trim();
        if (text.isEmpty()) return BoundNumber.constant(fallbackMillis);
        if (text.indexOf('%') < 0) {
            try {
                return BoundNumber.constant(UnitParser.parseMillis(text, fallbackMillis));
            } catch (IllegalArgumentException ignored) {
            }
        }
        return bind(text, fallbackMillis / 50.0, true, constantVars, dynamicVarExprs, preNormalize, postInline, resolver)
                .scaledBy(50.0);
    }

    public static <S> BoundNumber<S> bind(
            @Nullable String rawExpr,
            double fallback,
            boolean convertTimeToTicks,
            Map<String, Double> constantVars,
            Map<String, String> dynamicVarExprs,
            @Nullable UnaryOperator<String> preNormalize,
            @Nullable UnaryOperator<String> postInline,
            VariableBindingResolver<S> resolver
    ) {
        if (rawExpr == null || rawExpr.isBlank()) {
            return BoundNumber.constant(fallback);
        }
        try {
            String normalized = UnitParser.normalizeFormula(rawExpr, convertTimeToTicks, preNormalize);
            if (dynamicVarExprs != null && !dynamicVarExprs.isEmpty()) {
                normalized = inlineDynamicVars(normalized, dynamicVarExprs);
                if (postInline != null) {
                    normalized = postInline.apply(normalized);
                }
            }
            Map<String, Double> consts = constantVars != null ? constantVars : Map.of();
            MathNode canonical = MathEngine.parseCanonical(normalized, consts, true);
            return specialize(canonical, consts, resolver);
        } catch (RuntimeException ex) {
            return BoundNumber.constant(fallback);
        }
    }

    /** Convenience overload with no dynamic inlining or custom pre-normalizer. */
    public static <S> BoundNumber<S> bind(
            @Nullable String rawExpr,
            double fallback,
            boolean convertTimeToTicks,
            Map<String, Double> constantVars,
            VariableBindingResolver<S> resolver
    ) {
        return bind(rawExpr, fallback, convertTimeToTicks, constantVars, Map.of(), null, null, resolver);
    }

    @SuppressWarnings("unchecked")
    public static <S> BoundNumber<S> specialize(
            MathNode canonical,
            Map<String, Double> constantVars,
            VariableBindingResolver<S> resolver
    ) {
        if (canonical instanceof LiteralNode(double v)) {
            return BoundNumber.constant(v);
        }
        Linear1 l1 = matchLinear1(canonical);
        if (l1 != null) {
            return BoundNumber.affine(resolver.resolve(l1.varName(), constantVars), l1.scale(), l1.offset());
        }
        if (canonical instanceof FunctionNode(MathFunction fn, List<MathNode> args)) {
            if (fn == MathFunction.CLAMP && args.size() == 3
                    && args.get(1) instanceof LiteralNode(double lo)
                    && args.get(2) instanceof LiteralNode(double hi)) {
                Linear1 inner = matchLinear1(args.get(0));
                if (inner != null) {
                    return BoundNumber.clampAffine(resolver.resolve(inner.varName(), constantVars),
                            inner.scale(), inner.offset(), lo, hi);
                }
            } else if (fn == MathFunction.MAX && args.size() == 2 && args.get(1) instanceof LiteralNode(double lo)) {
                Linear1 inner = matchLinear1(args.get(0));
                if (inner != null) {
                    return BoundNumber.clampAffine(resolver.resolve(inner.varName(), constantVars),
                            inner.scale(), inner.offset(), lo, Double.POSITIVE_INFINITY);
                }
            } else if (fn == MathFunction.MIN && args.size() == 2 && args.get(1) instanceof LiteralNode(double hi)) {
                Linear1 inner = matchLinear1(args.get(0));
                if (inner != null) {
                    return BoundNumber.clampAffine(resolver.resolve(inner.varName(), constantVars),
                            inner.scale(), inner.offset(), Double.NEGATIVE_INFINITY, hi);
                }
            }
        }
        Linear2 l2 = matchLinear2(canonical);
        if (l2 != null) {
            return BoundNumber.affine2(
                    resolver.resolve(l2.varX(), constantVars), l2.scaleX(),
                    resolver.resolve(l2.varY(), constantVars), l2.scaleY(),
                    l2.offset()
            );
        }
        LinkedHashSet<String> dynSet = new LinkedHashSet<>(MathNode.collectVarNames(canonical));
        String[] dynNames = dynSet.toArray(String[]::new);
        DoubleInput<S>[] inputs = (DoubleInput<S>[]) new DoubleInput[dynNames.length];
        for (int i = 0; i < dynNames.length; i++) {
            inputs[i] = resolver.resolve(dynNames[i], constantVars);
        }
        MathEngine.CompiledMathExpression compiled = MathEngine.compileCanonical(canonical, true, dynNames);
        return BoundNumber.compiled(compiled, inputs);
    }

    public static String inlineDynamicVars(String expr, Map<String, String> dynamicVars) {
        if (dynamicVars == null || dynamicVars.isEmpty()) return expr;
        return inlineDynamicVars(expr, dynamicVars, new HashSet<>(), 0);
    }

    private static String inlineDynamicVars(String expr, Map<String, String> dynamicVars, Set<String> active, int depth) {
        if (depth >= 8) return expr;
        Matcher m = IDENT.matcher(expr);
        if (!m.find()) return expr;
        StringBuilder sb = null;
        do {
            String ident = m.group(1);
            String target = dynamicVars.get(ident);
            if (target != null && active.add(ident)) {
                if (sb == null) sb = new StringBuilder(expr.length() + 32);
                String expanded = inlineDynamicVars(target, dynamicVars, active, depth + 1);
                active.remove(ident);
                m.appendReplacement(sb, Matcher.quoteReplacement("(" + expanded + ")"));
            } else if (sb != null) {
                m.appendReplacement(sb, Matcher.quoteReplacement(m.group(0)));
            }
        } while (m.find());
        if (sb == null) return expr;
        m.appendTail(sb);
        return sb.toString();
    }

    public static List<String> unresolvedVarNames(String normalizedExpr, Map<String, Double> constants) {
        try {
            MathNode parsed = MathParser.parseAndFold(normalizedExpr, true);
            List<String> out = new ArrayList<>();
            for (String v : MathNode.collectVarNames(parsed)) {
                if (!constants.containsKey(v) && !out.contains(v)) out.add(v);
            }
            return out;
        } catch (RuntimeException ex) {
            return List.of();
        }
    }

    private static @Nullable Linear1 matchScaledVar(MathNode node) {
        if (node instanceof VariableNode v && !v.hasDefault()) {
            return new Linear1(v.name(), 1.0, 0.0);
        }
        if (node instanceof UnaryNode(VariableNode v, boolean neg) && neg && !v.hasDefault()) {
            return new Linear1(v.name(), -1.0, 0.0);
        }
        if (node instanceof BinaryNode(LiteralNode(double c), VariableNode v, Operator op)
                && op == Operator.MULTIPLY && !v.hasDefault()) {
            return new Linear1(v.name(), c, 0.0);
        }
        if (node instanceof BinaryNode(VariableNode v, LiteralNode(double c), Operator op)
                && op == Operator.MULTIPLY && !v.hasDefault()) {
            return new Linear1(v.name(), c, 0.0);
        }
        return null;
    }

    private static @Nullable Linear1 matchLinear1(MathNode node) {
        Linear1 direct = matchScaledVar(node);
        if (direct != null) return direct;
        if (node instanceof BinaryNode(MathNode l, LiteralNode(double b), Operator op) && op == Operator.ADD) {
            Linear1 left = matchScaledVar(l);
            if (left != null) return new Linear1(left.varName(), left.scale(), b);
        }
        return null;
    }

    private static @Nullable Linear2 matchLinear2(MathNode node) {
        double offset = 0.0;
        MathNode sumPart = node;
        if (node instanceof BinaryNode(MathNode l, LiteralNode(double b), Operator op) && op == Operator.ADD) {
            offset = b;
            sumPart = l;
        }
        if (sumPart instanceof BinaryNode(MathNode l, MathNode r, Operator op) && op == Operator.ADD) {
            Linear1 lx = matchScaledVar(l);
            Linear1 ly = matchScaledVar(r);
            if (lx != null && ly != null && !lx.varName().equals(ly.varName())) {
                return new Linear2(lx.varName(), lx.scale(), ly.varName(), ly.scale(), offset);
            }
        }
        return null;
    }
}
