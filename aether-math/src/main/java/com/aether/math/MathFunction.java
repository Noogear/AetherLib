package com.aether.math;

import java.lang.classfile.CodeBuilder;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;

import static java.lang.constant.ConstantDescs.*;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.DoubleBinaryOperator;
import java.util.function.DoubleUnaryOperator;
import java.util.function.Function;

/**
 * Built-in math functions and custom function registry with direct bytecode emission.
 */
public enum MathFunction {

    ABS(1, a -> Math.abs(a[0]), "abs"),
    ROUND(1, a -> (double) Math.round(a[0]), null) {
        @Override
        public void emit(CodeBuilder mv, int argCount) {
            mv.invokestatic(CD_Math, "round", MethodTypeDesc.of(CD_long, CD_double));
            mv.l2d();
        }
    },
    CEIL(1, a -> Math.ceil(a[0]), "ceil"),
    FLOOR(1, a -> Math.floor(a[0]), "floor"),
    SQRT(1, a -> Math.sqrt(a[0]), "sqrt"),
    CBRT(1, a -> Math.cbrt(a[0]), "cbrt"),
    SIN(1, a -> Math.sin(a[0]), "sin"),
    COS(1, a -> Math.cos(a[0]), "cos"),
    TAN(1, a -> Math.tan(a[0]), "tan"),
    ASIN(1, a -> Math.asin(a[0]), "asin"),
    ACOS(1, a -> Math.acos(a[0]), "acos"),
    ATAN(1, a -> Math.atan(a[0]), "atan"),
    SINH(1, a -> Math.sinh(a[0]), "sinh"),
    COSH(1, a -> Math.cosh(a[0]), "cosh"),
    TANH(1, a -> Math.tanh(a[0]), "tanh"),
    LOG(1, a -> Math.log10(a[0]), "log10"),
    LN(1, a -> Math.log(a[0]), "log"),
    LOG2(1, a -> log2(a[0]), null) {
        @Override
        public void emit(CodeBuilder mv, int argCount) {
            mv.invokestatic(CD_FUNCTION, "log2", MethodTypeDesc.of(CD_double, CD_double));
        }
    },
    EXP(1, a -> Math.exp(a[0]), "exp"),
    POW(2, a -> Math.pow(a[0], a[1]), "pow"),

    MIN(2, a -> Math.min(a[0], a[1]), "min"),
    MAX(2, a -> Math.max(a[0], a[1]), "max"),
    STEP(2, a -> step(a[0], a[1]), null) {
        @Override
        public void emit(CodeBuilder mv, int argCount) {
            mv.invokestatic(CD_FUNCTION, "step", MethodTypeDesc.of(CD_double, CD_double, CD_double));
        }
    },

    SIGN(1, a -> Math.signum(a[0]), "signum"),
    SATURATE(1, a -> saturate(a[0]), null) {
        @Override
        public void emit(CodeBuilder mv, int argCount) {
            mv.invokestatic(CD_FUNCTION, "saturate", MethodTypeDesc.of(CD_double, CD_double));
        }
    },
    CLAMP(3, a -> clamp(a[0], a[1], a[2]), null) {
        @Override
        public void emit(CodeBuilder mv, int argCount) {
            mv.invokestatic(CD_FUNCTION, "clamp", MethodTypeDesc.of(CD_double, CD_double, CD_double, CD_double));
        }
    },
    LERP(3, a -> lerp(a[0], a[1], a[2]), null) {
        @Override
        public void emit(CodeBuilder mv, int argCount) {
            mv.invokestatic(CD_FUNCTION, "lerp", MethodTypeDesc.of(CD_double, CD_double, CD_double, CD_double));
        }
    },
    SMOOTHSTEP(3, a -> a.length == 1 ? smoothstep(a[0]) : smoothstep(a[0], a[1], a[2]), null) {
        @Override
        public void emit(CodeBuilder mv, int argCount) {
            MethodTypeDesc desc = argCount == 1 ? MethodTypeDesc.of(CD_double, CD_double) : MethodTypeDesc.of(CD_double, CD_double, CD_double, CD_double);
            mv.invokestatic(CD_FUNCTION, "smoothstep", desc);
        }
    },
    MAP(5, a -> map(a[0], a[1], a[2], a[3], a[4]), null) {
        @Override
        public void emit(CodeBuilder mv, int argCount) {
            mv.invokestatic(CD_FUNCTION, "map", MethodTypeDesc.of(CD_double, CD_double, CD_double, CD_double, CD_double, CD_double));
        }
    },

    RAND(1, null, null) {
        @Override
        public boolean isFoldable() {
            return false;
        }

        @Override
        public double apply(double[] args) {
            return ThreadLocalRandom.current().nextDouble() * args[0];
        }

        @Override
        public void emit(CodeBuilder mv, int argCount) {
            mv.invokestatic(CD_RANDOM, "current", MethodTypeDesc.of(CD_RANDOM));
            mv.invokevirtual(CD_RANDOM, "nextDouble", MethodTypeDesc.of(CD_double));
            mv.dmul();
        }
    };

    static final ClassDesc CD_Math = ClassDesc.of(Math.class.getName());
    static final ClassDesc CD_FUNCTION = ClassDesc.of(MathFunction.class.getName());
    private static final ClassDesc CD_RANDOM = ClassDesc.of(ThreadLocalRandom.class.getName());
    private static final Map<String, MathFunction> BY_NAME;
    private static final ConcurrentHashMap<String, RegisteredFunction> CUSTOM_REGISTRY = new ConcurrentHashMap<>();

    private static final double LN2 = Math.log(2.0);
    private static final MethodHandle MH_UNARY;
    private static final MethodHandle MH_BINARY;
    private static final MethodHandle MH_ARRAY;

    static {
        Map<String, MathFunction> map = new HashMap<>(values().length * 2);
        for (MathFunction f : values()) {
            map.put(f.name().toLowerCase(Locale.ROOT), f);
        }
        map.put("signum", SIGN);
        BY_NAME = Map.copyOf(map);
        try {
            MethodHandles.Lookup lookup = MethodHandles.lookup();
            MH_UNARY = lookup.findVirtual(DoubleUnaryOperator.class, "applyAsDouble",
                    MethodType.methodType(double.class, double.class));
            MH_BINARY = lookup.findVirtual(DoubleBinaryOperator.class, "applyAsDouble",
                    MethodType.methodType(double.class, double.class, double.class));
            MH_ARRAY = lookup.findStatic(MathFunction.class, "applyEvaluator",
                    MethodType.methodType(double.class, Function.class, double[].class));
        } catch (ReflectiveOperationException ex) {
            throw new ExceptionInInitializerError(ex);
        }
    }

    public static double log2(double x) {
        return Math.log(x) / LN2;
    }

    private static double applyEvaluator(Function<double[], Double> evaluator, double[] args) {
        return evaluator.apply(args);
    }

    public static double saturate(double x) {
        return Math.max(0.0, Math.min(1.0, x));
    }

    public static double step(double edge, double x) {
        return x >= edge ? 1.0 : 0.0;
    }

    public static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }

    public static double lerp(double a, double b, double t) {
        return a + (b - a) * t;
    }

    public static double smoothstep(double x) {
        double t = saturate(x);
        return t * t * (3.0 - 2.0 * t);
    }

    public static double smoothstep(double edge0, double edge1, double x) {
        double span = edge1 - edge0;
        if (Math.abs(span) < 1.0e-12) {
            return x >= edge0 ? 1.0 : 0.0;
        }
        double t = Math.max(0.0, Math.min(1.0, (x - edge0) / span));
        return t * t * (3.0 - 2.0 * t);
    }

    public static double safeDiv(double a, double b) {
        return Math.abs(b) < 1.0e-12 ? 0.0 : a / b;
    }

    public static double safeMod(double a, double b) {
        return Math.abs(b) < 1.0e-12 ? 0.0 : a % b;
    }

    public static double safeSqrt(double a) {
        return a <= 0.0 ? 0.0 : Math.sqrt(a);
    }

    public static double map(double x, double inMin, double inMax, double outMin, double outMax) {
        return outMin + (outMax - outMin) * ((x - inMin) / (inMax - inMin));
    }

    private final int argCount;
    private final Function<double[], Double> evaluator;
    private final String jvmMethodName;

    MathFunction(int argCount, Function<double[], Double> evaluator, String jvmMethodName) {
        this.argCount = argCount;
        this.evaluator = evaluator;
        this.jvmMethodName = jvmMethodName;
    }

    public static MathFunction fromName(String name) {
        if (name == null || name.isEmpty()) {
            return null;
        }
        return BY_NAME.get(name.toLowerCase(Locale.ROOT));
    }

    public static void register(String name, int argCount, Function<double[], Double> evaluator) {
        register(name, argCount, evaluator, true);
    }

    public static void register(String name, int argCount, Function<double[], Double> evaluator, boolean foldable) {
        if (argCount < 1 || argCount > 16) {
            throw new IllegalArgumentException("argCount must be 1-16, got: " + argCount);
        }
        MethodHandle bound = MH_ARRAY.bindTo(evaluator);
        CUSTOM_REGISTRY.put(name.toLowerCase(Locale.ROOT),
                new RegisteredFunction(argCount, evaluator, foldable, null, null, bound, false));
        MathEngine.clearCache();
    }

    public static void register(String name, DoubleUnaryOperator op) {
        register(name, op, true);
    }

    public static void register(String name, DoubleUnaryOperator op, boolean foldable) {
        MethodHandle bound = MH_UNARY.bindTo(op);
        CUSTOM_REGISTRY.put(name.toLowerCase(Locale.ROOT),
                new RegisteredFunction(1, args -> op.applyAsDouble(args[0]), foldable, op, null, bound, true));
        MathEngine.clearCache();
    }

    public static void register(String name, DoubleBinaryOperator op) {
        register(name, op, true);
    }

    public static void register(String name, DoubleBinaryOperator op, boolean foldable) {
        MethodHandle bound = MH_BINARY.bindTo(op);
        CUSTOM_REGISTRY.put(name.toLowerCase(Locale.ROOT),
                new RegisteredFunction(2, args -> op.applyAsDouble(args[0], args[1]), foldable, null, op, bound, true));
        MathEngine.clearCache();
    }

    public static void unregister(String name) {
        if (CUSTOM_REGISTRY.remove(name.toLowerCase(Locale.ROOT)) != null) {
            MathEngine.clearCache();
        }
    }

    public static RegisteredFunction lookupCustom(String name) {
        return CUSTOM_REGISTRY.get(name.toLowerCase(Locale.ROOT));
    }

    public static double invoke(String name, double[] args) {
        RegisteredFunction func = CUSTOM_REGISTRY.get(name);
        if (func == null) {
            throw new IllegalStateException("Custom math function not found: " + name);
        }
        return func.evaluator().apply(args);
    }

    public static double invoke1(String name, double a0) {
        RegisteredFunction func = CUSTOM_REGISTRY.get(name);
        if (func == null) {
            throw new IllegalStateException("Custom math function not found: " + name);
        }
        if (func.unaryOp() != null) {
            return func.unaryOp().applyAsDouble(a0);
        }
        return func.evaluator().apply(new double[]{a0});
    }

    public static double invoke2(String name, double a0, double a1) {
        RegisteredFunction func = CUSTOM_REGISTRY.get(name);
        if (func == null) {
            throw new IllegalStateException("Custom math function not found: " + name);
        }
        if (func.binaryOp() != null) {
            return func.binaryOp().applyAsDouble(a0, a1);
        }
        return func.evaluator().apply(new double[]{a0, a1});
    }

    public static double invoke3(String name, double a0, double a1, double a2) {
        RegisteredFunction func = CUSTOM_REGISTRY.get(name);
        if (func == null) {
            throw new IllegalStateException("Custom math function not found: " + name);
        }
        return func.evaluator().apply(new double[]{a0, a1, a2});
    }

    static void emitCustom(CodeBuilder mv, int argCount) {
        if (argCount <= 3) {
            MethodTypeDesc desc = switch (argCount) {
                case 1 -> MethodTypeDesc.of(CD_double, CD_String, CD_double);
                case 2 -> MethodTypeDesc.of(CD_double, CD_String, CD_double, CD_double);
                case 3 -> MethodTypeDesc.of(CD_double, CD_String, CD_double, CD_double, CD_double);
                default -> throw new AssertionError();
            };
            mv.invokestatic(CD_FUNCTION, "invoke" + argCount, desc);
        } else {
            mv.invokestatic(CD_FUNCTION, "invoke", MethodTypeDesc.of(CD_double, CD_String, CD_double.arrayType()));
        }
    }

    public int getArgCount() {
        return argCount;
    }

    public boolean isFoldable() {
        return true;
    }

    public double apply(double[] args) {
        return evaluator.apply(args);
    }

    public void emit(CodeBuilder mv, int argCount) {
        MethodTypeDesc desc = argCount == 1 ? MethodTypeDesc.of(CD_double, CD_double) : MethodTypeDesc.of(CD_double, CD_double, CD_double);
        mv.invokestatic(CD_Math, jvmMethodName, desc);
    }

    public record RegisteredFunction(
            int argCount,
            Function<double[], Double> evaluator,
            boolean foldable,
            DoubleUnaryOperator unaryOp,
            DoubleBinaryOperator binaryOp,
            MethodHandle handle,
            boolean directPrimitiveArgs
    ) {
    }
}
