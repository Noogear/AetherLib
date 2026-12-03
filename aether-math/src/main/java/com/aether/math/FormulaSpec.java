package com.aether.math;

import java.util.Objects;

/**
 * Immutable, config-bindable mathematical formula backed by {@link MathEngine}.
 *
 * <p>Stores the raw expression string (for lossless round-trip serialization) and compiles
 * lazily or eagerly against a declared variable signature with NaN-safe evaluation.
 */
public final class FormulaSpec {

    private final String expression;
    private final String[] boundVariables;
    private volatile MathEngine.CompiledMathExpression compiled;

    private FormulaSpec(String expression, String[] boundVariables, MathEngine.CompiledMathExpression compiled) {
        this.expression = Objects.requireNonNull(expression, "expression").trim();
        this.boundVariables = boundVariables != null ? boundVariables.clone() : new String[0];
        this.compiled = compiled;
    }

    /**
     * Parses and compiles a formula immediately against the given variable names, throwing
     * {@link MathParseException} on syntax error or unknown variables.
     */
    public static FormulaSpec compile(String expression, String... varNames) {
        if (expression == null || expression.isBlank()) {
            throw new MathParseException(expression != null ? expression : "", 0, "Formula expression must not be blank");
        }
        String trimmed = expression.trim();
        MathEngine.CompiledMathExpression expr = MathEngine.compileSafe(trimmed, varNames);
        return new FormulaSpec(trimmed, varNames, expr);
    }

    /**
     * Parses and validates formula syntax eagerly without binding variable indices yet.
     */
    public static FormulaSpec of(String expression) {
        if (expression == null || expression.isBlank()) {
            throw new MathParseException(expression != null ? expression : "", 0, "Formula expression must not be blank");
        }
        String trimmed = expression.trim();
        MathParser.parse(trimmed);
        return new FormulaSpec(trimmed, null, null);
    }

    public static FormulaSpec constant(double value) {
        String raw = Double.toString(value);
        return new FormulaSpec(raw, new String[0], (MathEngine.Expr0) () -> value);
    }

    public String expression() {
        return expression;
    }

    public MathEngine.CompiledMathExpression compileFor(String... varNames) {
        if (compiled != null && java.util.Arrays.equals(boundVariables, varNames)) {
            return compiled;
        }
        return MathEngine.compileSafe(expression, varNames);
    }

    public double evaluate(double... values) {
        MathEngine.CompiledMathExpression expr = this.compiled;
        if (expr == null) {
            expr = MathEngine.compileSafe(expression, boundVariables);
            this.compiled = expr;
        }
        return expr.evaluate(values);
    }

    public double evaluateOrDefault(double fallback, double... values) {
        try {
            double result = evaluate(values);
            return Double.isFinite(result) ? result : fallback;
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    @Override
    public String toString() {
        return expression;
    }

    @Override
    public boolean equals(Object obj) {
        return obj instanceof FormulaSpec other && expression.equals(other.expression);
    }

    @Override
    public int hashCode() {
        return expression.hashCode();
    }
}
