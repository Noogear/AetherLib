package com.aether.math.bound;

import com.aether.math.MathEngine.CompiledMathExpression;
import com.aether.math.MathEngine.Expr0;
import com.aether.math.MathEngine.Expr1;
import com.aether.math.MathEngine.Expr2;
import com.aether.math.MathEngine.Expr3;
import com.aether.math.MathEngine.Expr4;
import com.aether.math.MathEngine.Expr5;
import com.aether.math.MathEngine.Expr6;

import java.util.Objects;
import java.util.function.DoubleUnaryOperator;

/**
 * Pure-JVM, sealed, algebraically specialized, AOT-bound numeric expression over an arbitrary scope {@code S}.
 *
 * <p>Adapts automatically to the minimal zero-allocation runtime representation matching its canonicalized AST:
 * pure constants fold to {@link Const}, single-variable references use {@link DirectVar}, affine formulas
 * use fused multiply-add ({@link Affine1}, {@link ClampAffine1}, {@link Affine2}) with zero bytecode hidden
 * classes, and genuinely nonlinear expressions execute via hoisted-constant {@link Expr0}..{@link Expr6}
 * bytecode handles ({@link CompiledN}).
 */
public sealed interface BoundNumber<S> permits
        BoundNumber.Const,
        BoundNumber.DirectVar,
        BoundNumber.Affine1,
        BoundNumber.ClampAffine1,
        BoundNumber.Affine2,
        BoundNumber.Mapped1,
        BoundNumber.CompiledN {

    /** Direct pre-bound primitive scalar input avoiding runtime kind/slot dispatch switches. */
    @FunctionalInterface
    interface DoubleInput<S> {
        double read(S scope);
    }

    Const<?> ZERO_CONST = new Const<>(0.0);
    Const<?> ONE_CONST = new Const<>(1.0);

    @SuppressWarnings("unchecked")
    static <S> Const<S> zero() {
        return (Const<S>) ZERO_CONST;
    }

    @SuppressWarnings("unchecked")
    static <S> Const<S> one() {
        return (Const<S>) ONE_CONST;
    }

    double eval(S scope);

    default boolean isConstant() {
        return false;
    }

    default double constantValue() {
        return 0.0;
    }

    default double evalClamped(S scope, double min, double max) {
        double v = eval(scope);
        if (!Double.isFinite(v)) return min;
        return Math.max(min, Math.min(max, v));
    }

    default int evalInt(S scope, int min, int max) {
        double v = eval(scope);
        if (!Double.isFinite(v)) return min;
        return Math.max(min, Math.min(max, (int) Math.round(v)));
    }

    default long evalTicks(S scope, long minTicks) {
        double v = eval(scope);
        if (!Double.isFinite(v)) return minTicks;
        return Math.max(minTicks, Math.round(v));
    }

    default long evalMillis(S scope, long minMillis) {
        double v = eval(scope);
        if (!Double.isFinite(v)) return minMillis;
        return Math.max(minMillis, Math.round(v));
    }

    /** Returns an algebraically folded expression representing {@code this * factor}. */
    default BoundNumber<S> scaledBy(double factor) {
        if (factor == 1.0) return this;
        if (factor == 0.0) return zero();
        return switch (this) {
            case Const<S>(double v) -> constant(v * factor);
            case DirectVar<S>(DoubleInput<S> in) -> affine(in, factor, 0.0);
            case Affine1<S>(DoubleInput<S> in, double s, double o) -> affine(in, s * factor, o * factor);
            case ClampAffine1<S>(DoubleInput<S> in, double s, double o, double lo, double hi) ->
                    factor > 0.0
                            ? clampAffine(in, s * factor, o * factor, lo * factor, hi * factor)
                            : clampAffine(in, s * factor, o * factor, hi * factor, lo * factor);
            case Affine2<S>(DoubleInput<S> x, double sx, DoubleInput<S> y, double sy, double o) ->
                    affine2(x, sx * factor, y, sy * factor, o * factor);
            case Mapped1<S>(BoundNumber<S> inner, DoubleUnaryOperator op) ->
                    new Mapped1<>(inner, v -> op.applyAsDouble(v) * factor);
            case CompiledN<S> cn -> new Mapped1<>(cn, v -> v * factor);
        };
    }

    /** Returns an algebraically folded expression representing {@code this * other}. */
    @SuppressWarnings("unchecked")
    default BoundNumber<S> multiply(BoundNumber<S> other) {
        if (other instanceof Const<S>(double c)) return this.scaledBy(c);
        if (this instanceof Const<S>(double c)) return other.scaledBy(c);
        DoubleInput<S> a = this::eval;
        DoubleInput<S> b = other::eval;
        return new CompiledN<>((Expr2) (x, y) -> x * y, new DoubleInput[]{a, b});
    }

    /** Returns an algebraically folded expression clamped strictly to {@code [min, max]}. */
    default BoundNumber<S> clamped(double min, double max) {
        double lo = Math.min(min, max);
        double hi = Math.max(min, max);
        return switch (this) {
            case Const<S>(double v) -> constant(Double.isFinite(v) ? Math.max(lo, Math.min(hi, v)) : lo);
            case DirectVar<S>(DoubleInput<S> in) -> clampAffine(in, 1.0, 0.0, lo, hi);
            case Affine1<S>(DoubleInput<S> in, double s, double o) -> clampAffine(in, s, o, lo, hi);
            case ClampAffine1<S>(DoubleInput<S> in, double s, double o, double oldLo, double oldHi) -> {
                double nLo = Math.max(lo, oldLo);
                double nHi = Math.min(hi, oldHi);
                yield nLo >= nHi ? constant(nLo) : clampAffine(in, s, o, nLo, nHi);
            }
            default -> new Mapped1<>(this, v -> Double.isFinite(v) ? Math.max(lo, Math.min(hi, v)) : lo);
        };
    }

    /** Applies a pure unary transform eagerly at compile time for constants, or wraps once dynamically. */
    default BoundNumber<S> map(DoubleUnaryOperator op) {
        if (this instanceof Const<S>(double v)) return constant(op.applyAsDouble(v));
        return new Mapped1<>(this, op);
    }

    static <S> Const<S> constant(double value) {
        if (!Double.isFinite(value) || value == 0.0) return zero();
        if (value == 1.0) return one();
        return new Const<>(value);
    }

    static <S> DirectVar<S> variable(DoubleInput<S> input) {
        return new DirectVar<>(Objects.requireNonNull(input, "input"));
    }

    static <S> BoundNumber<S> affine(DoubleInput<S> input, double scale, double offset) {
        if (scale == 0.0) return constant(offset);
        if (scale == 1.0 && offset == 0.0) return variable(input);
        return new Affine1<>(Objects.requireNonNull(input, "input"), scale, offset);
    }

    static <S> BoundNumber<S> clampAffine(DoubleInput<S> input, double scale, double offset, double min, double max) {
        if (min >= max) return constant(min);
        if (scale == 0.0) return constant(Math.max(min, Math.min(max, offset)));
        return new ClampAffine1<>(Objects.requireNonNull(input, "input"), scale, offset, min, max);
    }

    static <S> BoundNumber<S> affine2(DoubleInput<S> x, double scaleX, DoubleInput<S> y, double scaleY, double offset) {
        if (scaleX == 0.0) return affine(y, scaleY, offset);
        if (scaleY == 0.0) return affine(x, scaleX, offset);
        return new Affine2<>(Objects.requireNonNull(x, "x"), scaleX, Objects.requireNonNull(y, "y"), scaleY, offset);
    }

    @SuppressWarnings("unchecked")
    static <S> CompiledN<S> compiled(CompiledMathExpression expr, DoubleInput<S>[] inputs) {
        return new CompiledN<>(
                Objects.requireNonNull(expr, "expr"),
                inputs != null ? inputs.clone() : (DoubleInput<S>[]) new DoubleInput[0]
        );
    }

    record Const<S>(double value) implements BoundNumber<S> {
        @Override public double eval(S scope) { return value; }
        @Override public boolean isConstant() { return true; }
        @Override public double constantValue() { return value; }
    }

    record DirectVar<S>(DoubleInput<S> input) implements BoundNumber<S> {
        @Override public double eval(S scope) { return input.read(scope); }
    }

    record Affine1<S>(DoubleInput<S> input, double scale, double offset) implements BoundNumber<S> {
        @Override public double eval(S scope) {
            return Math.fma(scale, input.read(scope), offset);
        }
    }

    record ClampAffine1<S>(DoubleInput<S> input, double scale, double offset, double min, double max) implements BoundNumber<S> {
        @Override public double eval(S scope) {
            double v = Math.fma(scale, input.read(scope), offset);
            return v < min ? min : (v > max ? max : v);
        }
    }

    record Affine2<S>(DoubleInput<S> x, double scaleX, DoubleInput<S> y, double scaleY, double offset) implements BoundNumber<S> {
        @Override public double eval(S scope) {
            return Math.fma(scaleX, x.read(scope), Math.fma(scaleY, y.read(scope), offset));
        }
    }

    record Mapped1<S>(BoundNumber<S> inner, DoubleUnaryOperator op) implements BoundNumber<S> {
        @Override public double eval(S scope) {
            return op.applyAsDouble(inner.eval(scope));
        }
    }

    final class CompiledN<S> implements BoundNumber<S> {
        private final CompiledMathExpression expr;
        private final DoubleInput<S>[] inputs;

        public CompiledN(CompiledMathExpression expr, DoubleInput<S>[] inputs) {
            this.expr = expr;
            this.inputs = inputs;
        }

        public int arity() { return inputs.length; }

        @Override
        public double eval(S scope) {
            CompiledMathExpression fn = this.expr;
            DoubleInput<S>[] in = this.inputs;
            return switch (in.length) {
                case 0 -> (fn instanceof Expr0 e0) ? e0.eval() : fn.evaluate();
                case 1 -> (fn instanceof Expr1 e1) ? e1.eval(in[0].read(scope)) : fn.evaluate(in[0].read(scope));
                case 2 -> (fn instanceof Expr2 e2) ? e2.eval(in[0].read(scope), in[1].read(scope))
                        : fn.evaluate(in[0].read(scope), in[1].read(scope));
                case 3 -> (fn instanceof Expr3 e3) ? e3.eval(in[0].read(scope), in[1].read(scope), in[2].read(scope))
                        : fn.evaluate(in[0].read(scope), in[1].read(scope), in[2].read(scope));
                case 4 -> (fn instanceof Expr4 e4) ? e4.eval(in[0].read(scope), in[1].read(scope), in[2].read(scope), in[3].read(scope))
                        : evalArray(fn, scope, in);
                case 5 -> (fn instanceof Expr5 e5) ? e5.eval(in[0].read(scope), in[1].read(scope), in[2].read(scope), in[3].read(scope), in[4].read(scope))
                        : evalArray(fn, scope, in);
                case 6 -> (fn instanceof Expr6 e6) ? e6.eval(in[0].read(scope), in[1].read(scope), in[2].read(scope), in[3].read(scope), in[4].read(scope), in[5].read(scope))
                        : evalArray(fn, scope, in);
                default -> evalArray(fn, scope, in);
            };
        }

        private static <S> double evalArray(CompiledMathExpression fn, S scope, DoubleInput<S>[] in) {
            double[] buf = new double[in.length];
            for (int i = 0; i < in.length; i++) buf[i] = in[i].read(scope);
            return fn.evaluate(buf);
        }
    }
}
