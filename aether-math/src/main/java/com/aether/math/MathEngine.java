package com.aether.math;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.lang.classfile.ClassBuilder;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;

import static java.lang.constant.ConstantDescs.*;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Bytecode-compiling mathematical expression engine backed by hidden classes and bounded caches.
 */
public final class MathEngine {

    private static final AtomicInteger CLASS_COUNTER = new AtomicInteger(0);
    private static final MethodHandles.Lookup LOOKUP = MethodHandles.lookup();
    private static final String GENERATED_PKG = MathEngine.class.getPackageName().replace('.', '/');
    private static final ClassDesc EXPR_INTERFACE = ClassDesc.of(CompiledMathExpression.class.getName());
    private static final MethodTypeDesc EVAL_DESC = MethodTypeDesc.of(CD_double, CD_double.arrayType());
    private static final int DEFAULT_CACHE_CAPACITY = 4096;
    private static final Cache<String, CompiledMathExpression> COMPILE_CACHE =
            Caffeine.newBuilder().maximumSize(DEFAULT_CACHE_CAPACITY).build();

    private MathEngine() {
    }

    public static int cacheSize() {
        COMPILE_CACHE.cleanUp();
        return Math.toIntExact(COMPILE_CACHE.estimatedSize());
    }

    public static int getMaxCacheSize() {
        return Math.toIntExact(COMPILE_CACHE.policy().eviction().orElseThrow().getMaximum());
    }

    public static void setMaxCacheSize(int capacity) {
        if (capacity < 0) {
            throw new IllegalArgumentException("capacity must be >= 0");
        }
        long resolved = capacity == 0 ? DEFAULT_CACHE_CAPACITY : capacity;
        COMPILE_CACHE.policy().eviction().orElseThrow().setMaximum(resolved);
    }

    public static void clearCache() {
        COMPILE_CACHE.invalidateAll();
    }

    public static CompiledMathExpression compile(String expression, String... varNames) {
        return compileInternal(expression, false, varNames);
    }

    /**
     * Compiles an expression in NaN-safe mode suitable for animation and entity-coordinate
     * formulas: division/modulo by near-zero ({@code |b| < 1e-12}) yields {@code 0.0}, and
     * {@code sqrt(x)} for {@code x <= 0} yields {@code 0.0}.
     */
    public static CompiledMathExpression compileSafe(String expression, String... varNames) {
        return compileInternal(expression, true, varNames);
    }

    private static CompiledMathExpression compileInternal(String expression, boolean safeMath, String... varNames) {
        String cacheKey = (safeMath ? "safe\0" : "") + expression + '\0' + Arrays.toString(varNames);
        return COMPILE_CACHE.get(cacheKey, _ -> doCompile(expression, varNames, safeMath));
    }

    private static CompiledMathExpression doCompile(String expression, String[] varNames, boolean safeMath) {
        Map<String, Integer> indexMap = buildIndexMap(varNames);
        MathNode root = MathParser.parseWithIndex(expression, indexMap, safeMath);
        int varCount = varNames.length;

        if (root instanceof MathNode.LiteralNode(double value)) {
            if (varCount <= 6) {
                return switch (varCount) {
                    case 0 -> (Expr0) () -> value;
                    case 1 -> (Expr1) (v0) -> value;
                    case 2 -> (Expr2) (v0, v1) -> value;
                    case 3 -> (Expr3) (v0, v1, v2) -> value;
                    case 4 -> (Expr4) (v0, v1, v2, v3) -> value;
                    case 5 -> (Expr5) (v0, v1, v2, v3, v4) -> value;
                    case 6 -> (Expr6) (v0, v1, v2, v3, v4, v5) -> value;
                    default -> throw new AssertionError();
                };
            }
            return (double... ignored) -> value;
        }

        if (varCount <= 6) {
            return compileSpecialized(root, varCount, safeMath);
        }
        return compileArray(root, varCount, safeMath);
    }

    private static CompiledMathExpression compileSpecialized(MathNode root, int varCount, boolean safeMath) {
        return defineHiddenInstance(compileBytes("MathExprS", root, varCount, safeMath));
    }

    private static CompiledMathExpression compileArray(MathNode root, int varCount, boolean safeMath) {
        return defineHiddenInstance(compileBytes("MathExprA", root, varCount, safeMath));
    }

    private static byte[] compileBytes(String prefix, MathNode root, int varCount, boolean safeMath) {
        if (varCount <= 6) {
            Class<?> specInterface = switch (varCount) {
                case 0 -> Expr0.class;
                case 1 -> Expr1.class;
                case 2 -> Expr2.class;
                case 3 -> Expr3.class;
                case 4 -> Expr4.class;
                case 5 -> Expr5.class;
                case 6 -> Expr6.class;
                default -> throw new AssertionError();
            };
            ClassDesc[] parameters = new ClassDesc[varCount];
            Arrays.fill(parameters, CD_double);
            int[] varSlots = new int[varCount];
            for (int i = 0; i < varCount; i++) varSlots[i] = 1 + i * 2;
            return buildClass(prefix, builder -> {
                builder.withInterfaceSymbols(ClassDesc.of(specInterface.getName()));
                builder.withMethodBody("eval", MethodTypeDesc.of(CD_double, parameters), ClassFile.ACC_PUBLIC, code -> {
                    MathNodeEmitter.emit(root, code, MathNodeEmitter.slotBased(varSlots, 1), safeMath);
                    code.dreturn();
                });
            });
        }
        int[] varSlots = allocateCachedSlots(root, varCount, 2);
        return buildClass(prefix, builder -> {
            builder.withInterfaceSymbols(EXPR_INTERFACE);
            builder.withMethodBody("evaluate", EVAL_DESC, ClassFile.ACC_PUBLIC, code -> {
                emitSlotPreloads(code, varSlots, 1);
                MathNodeEmitter.emit(root, code, MathNodeEmitter.slotBased(varSlots, 1), safeMath);
                code.dreturn();
            });
        });
    }

    private static int[] allocateCachedSlots(MathNode root, int varCount, int firstFreeSlot) {
        int[] usageCount = MathNode.countUsages(root, varCount);
        int[] varSlots = new int[varCount];
        Arrays.fill(varSlots, -1);
        int nextSlot = firstFreeSlot;
        for (int i = 0; i < varCount; i++) {
            if (usageCount[i] >= 2) {
                varSlots[i] = nextSlot;
                nextSlot += 2;
            }
        }
        return varSlots;
    }

    private static void emitSlotPreloads(CodeBuilder mv, int[] varSlots, int arrayLocalSlot) {
        for (int i = 0; i < varSlots.length; i++) {
            if (varSlots[i] >= 0) {
                mv.aload(arrayLocalSlot);
                mv.loadConstant(i);
                mv.daload();
                mv.dstore(varSlots[i]);
            }
        }
    }

    private static Map<String, Integer> buildIndexMap(String[] varNames) {
        Map<String, Integer> map = new HashMap<>(varNames.length * 2);
        for (int i = 0; i < varNames.length; i++) {
            map.put(varNames[i], i);
        }
        return map;
    }

    static byte[] compileSpecializedBytesForTest(String expression, boolean safeMath, String... varNames) {
        MathNode root = MathParser.parseWithIndex(expression, buildIndexMap(varNames), safeMath);
        return compileBytes("MathExprVerify", root, varNames.length, safeMath);
    }

    private static byte[] buildClass(String prefix, java.util.function.Consumer<ClassBuilder> body) {
        var name = ClassDesc.ofInternalName(GENERATED_PKG + "/" + prefix + "$" + CLASS_COUNTER.incrementAndGet());
        byte[] bytes = ClassFile.of().build(name, builder -> {
            builder.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL | ClassFile.ACC_SUPER);
            builder.withMethodBody(INIT_NAME, MTD_void, ClassFile.ACC_PUBLIC, code ->
                    code.aload(0).invokespecial(CD_Object, INIT_NAME, MTD_void).return_());
            body.accept(builder);
        });
        assert ClassFile.of().verify(bytes).isEmpty() : ClassFile.of().verify(bytes);
        return bytes;
    }

    private static CompiledMathExpression defineHiddenInstance(byte[] bytes) {
        try {
            MethodHandles.Lookup hiddenLookup = LOOKUP.defineHiddenClass(bytes, false);
            MethodHandle ctor = hiddenLookup.findConstructor(hiddenLookup.lookupClass(), MethodType.methodType(void.class));
            return (CompiledMathExpression) ctor.invoke();
        } catch (Throwable ex) {
            throw new IllegalStateException("Failed to load generated math expression class", ex);
        }
    }

    @FunctionalInterface
    public interface CompiledMathExpression {
        double evaluate(double... vars);
    }

    public interface Expr0 extends CompiledMathExpression {
        double eval();

        @Override
        default double evaluate(double... v) {
            return eval();
        }
    }

    public interface Expr1 extends CompiledMathExpression {
        double eval(double v0);

        @Override
        default double evaluate(double... v) {
            return eval(v[0]);
        }
    }

    public interface Expr2 extends CompiledMathExpression {
        double eval(double v0, double v1);

        @Override
        default double evaluate(double... v) {
            return eval(v[0], v[1]);
        }
    }

    public interface Expr3 extends CompiledMathExpression {
        double eval(double v0, double v1, double v2);

        @Override
        default double evaluate(double... v) {
            return eval(v[0], v[1], v[2]);
        }
    }

    public interface Expr4 extends CompiledMathExpression {
        double eval(double v0, double v1, double v2, double v3);

        @Override
        default double evaluate(double... v) {
            return eval(v[0], v[1], v[2], v[3]);
        }
    }

    public interface Expr5 extends CompiledMathExpression {
        double eval(double v0, double v1, double v2, double v3, double v4);

        @Override
        default double evaluate(double... v) {
            return eval(v[0], v[1], v[2], v[3], v[4]);
        }
    }

    public interface Expr6 extends CompiledMathExpression {
        double eval(double v0, double v1, double v2, double v3, double v4, double v5);

        @Override
        default double evaluate(double... v) {
            return eval(v[0], v[1], v[2], v[3], v[4], v[5]);
        }
    }
}
