package com.aether.math;

import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Bytecode-compiling mathematical expression engine.
 *
 * <p>Compiles parsed ASTs directly to JVM 21 hidden classes via {@link MethodHandles.Lookup#defineHiddenClass}
 * so evicted expressions can be garbage-collected without leaking Metaspace. Batch compilation binds
 * methods via {@link MethodHandle#invokeExact} for zero-reflection dispatch.
 */
public final class MathEngine {

    private static final AtomicInteger CLASS_COUNTER = new AtomicInteger(0);
    private static final MethodHandles.Lookup LOOKUP = MethodHandles.lookup();
    private static final String GENERATED_PKG = MathEngine.class.getPackageName().replace('.', '/');
    private static final String EXPR_INTERFACE = Type.getInternalName(CompiledMathExpression.class);
    private static final String EVAL_DESC = "([D)D";

    private static final ConcurrentHashMap<String, BatchResult> BATCH_CACHE = new ConcurrentHashMap<>();
    private static volatile Map<String, CompiledMathExpression> COMPILE_CACHE = new ConcurrentHashMap<>();
    private static volatile int maxCacheCapacity = 0;

    private MathEngine() {
    }

    public static int cacheSize() {
        return COMPILE_CACHE.size();
    }

    public static int getMaxCacheSize() {
        return maxCacheCapacity;
    }

    public static void setMaxCacheSize(int capacity) {
        if (capacity < 0) {
            throw new IllegalArgumentException("capacity must be >= 0");
        }
        maxCacheCapacity = capacity;
        if (capacity == 0) {
            ConcurrentHashMap<String, CompiledMathExpression> newCache = new ConcurrentHashMap<>();
            newCache.putAll(COMPILE_CACHE);
            COMPILE_CACHE = newCache;
        } else {
            Map<String, CompiledMathExpression> lru = Collections.synchronizedMap(
                    new LinkedHashMap<>(capacity * 4 / 3 + 1, 0.75f, true) {
                        @Override
                        protected boolean removeEldestEntry(Map.Entry<String, CompiledMathExpression> eldest) {
                            return size() > maxCacheCapacity;
                        }
                    });
            lru.putAll(COMPILE_CACHE);
            COMPILE_CACHE = lru;
        }
    }

    public static void clearCache() {
        COMPILE_CACHE.clear();
        BATCH_CACHE.clear();
    }

    public static CompiledMathExpression compile(String expression, String... varNames) {
        String cacheKey = expression + '\0' + Arrays.toString(varNames);
        return COMPILE_CACHE.computeIfAbsent(cacheKey, k -> doCompile(expression, varNames));
    }

    private static CompiledMathExpression doCompile(String expression, String[] varNames) {
        Map<String, Integer> indexMap = buildIndexMap(varNames);
        MathNode root = MathParser.parseWithIndex(expression, indexMap);
        int varCount = varNames.length;

        if (root instanceof MathNode.LiteralNode(double value)) {
            if (varCount <= 3) {
                return switch (varCount) {
                    case 0 -> (Expr0) () -> value;
                    case 1 -> (Expr1) (v0) -> value;
                    case 2 -> (Expr2) (v0, v1) -> value;
                    case 3 -> (Expr3) (v0, v1, v2) -> value;
                    default -> throw new AssertionError();
                };
            }
            return (double... ignored) -> value;
        }

        if (varCount <= 3) {
            return compileSpecialized(root, varCount);
        }
        return compileArray(root, varCount);
    }

    private static CompiledMathExpression compileSpecialized(MathNode root, int varCount) {
        Class<?> specInterface = switch (varCount) {
            case 0 -> Expr0.class;
            case 1 -> Expr1.class;
            case 2 -> Expr2.class;
            case 3 -> Expr3.class;
            default -> throw new AssertionError();
        };
        String specInternal = Type.getInternalName(specInterface);
        String specDesc = "(" + "D".repeat(varCount) + ")D";

        int id = CLASS_COUNTER.incrementAndGet();
        String className = GENERATED_PKG + "/MathExprS$" + id;

        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
        cw.visit(Opcodes.V21,
                Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL | Opcodes.ACC_SUPER,
                className, null, "java/lang/Object",
                new String[]{specInternal});

        emitDefaultConstructor(cw);

        int[] varSlots = new int[varCount];
        for (int i = 0; i < varCount; i++) {
            varSlots[i] = 1 + i * 2;
        }

        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "eval", specDesc, null, null);
        mv.visitCode();
        MathNodeEmitter.emit(root, mv, MathNodeEmitter.slotBased(varSlots));
        mv.visitInsn(Opcodes.DRETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();

        cw.visitEnd();
        return defineHiddenInstance(cw.toByteArray());
    }

    private static CompiledMathExpression compileArray(MathNode root, int varCount) {
        int[] usageCount = MathNode.countUsages(root, varCount);
        int[] varSlots = new int[varCount];
        Arrays.fill(varSlots, -1);
        int nextSlot = 2;
        for (int i = 0; i < varCount; i++) {
            if (usageCount[i] >= 2) {
                varSlots[i] = nextSlot;
                nextSlot += 2;
            }
        }

        int id = CLASS_COUNTER.incrementAndGet();
        String className = GENERATED_PKG + "/MathExprA$" + id;

        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
        cw.visit(Opcodes.V21,
                Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL | Opcodes.ACC_SUPER,
                className, null, "java/lang/Object",
                new String[]{EXPR_INTERFACE});

        emitDefaultConstructor(cw);

        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "evaluate", EVAL_DESC, null, null);
        mv.visitCode();

        for (int i = 0; i < varCount; i++) {
            if (varSlots[i] >= 0) {
                mv.visitVarInsn(Opcodes.ALOAD, 1);
                MathASMUtils.emitIntConst(mv, i);
                mv.visitInsn(Opcodes.DALOAD);
                mv.visitVarInsn(Opcodes.DSTORE, varSlots[i]);
            }
        }

        MathNodeEmitter.emit(root, mv, MathNodeEmitter.slotBased(varSlots));
        mv.visitInsn(Opcodes.DRETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();

        cw.visitEnd();
        return defineHiddenInstance(cw.toByteArray());
    }

    /**
     * Compiles multiple expressions sharing the same variable list into a single JVM hidden class
     * and binds each method via {@link MethodHandle#invokeExact} for zero-reflection dispatch.
     */
    public static BatchResult compileBatch(String[] expressions, String... varNames) {
        if (expressions == null || expressions.length == 0) {
            throw new IllegalArgumentException("expressions must not be empty");
        }
        if (expressions.length == 1) {
            return new BatchResult(new CompiledMathExpression[]{compile(expressions[0], varNames)});
        }

        String cacheKey = "batch\0" + String.join("\0", expressions) + "\0" + Arrays.toString(varNames);
        BatchResult cached = BATCH_CACHE.get(cacheKey);
        if (cached != null) return cached;

        Map<String, Integer> indexMap = buildIndexMap(varNames);
        int varCount = varNames.length;
        MathNode[] roots = new MathNode[expressions.length];
        for (int i = 0; i < expressions.length; i++) {
            roots[i] = MathParser.parseWithIndex(expressions[i], indexMap);
        }

        int classId = CLASS_COUNTER.incrementAndGet();
        String className = GENERATED_PKG + "/MathBatch$" + classId;

        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
        cw.visit(Opcodes.V21,
                Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL | Opcodes.ACC_SUPER,
                className, null, "java/lang/Object",
                null);

        emitDefaultConstructor(cw);

        for (int i = 0; i < roots.length; i++) {
            emitBatchMethod(cw, roots[i], "eval" + i, varCount);
        }

        cw.visitEnd();
        byte[] bytecode = cw.toByteArray();

        try {
            MethodHandles.Lookup hiddenLookup = LOOKUP.defineHiddenClass(bytecode, false);
            Class<?> hiddenClass = hiddenLookup.lookupClass();
            MethodType evalType = MethodType.methodType(double.class, double[].class);
            CompiledMathExpression[] results = new CompiledMathExpression[roots.length];
            for (int i = 0; i < roots.length; i++) {
                final MethodHandle target = hiddenLookup.findStatic(hiddenClass, "eval" + i, evalType);
                results[i] = vars -> {
                    try {
                        return (double) target.invokeExact(vars);
                    } catch (RuntimeException | Error ex) {
                        throw ex;
                    } catch (Throwable ex) {
                        throw new RuntimeException(ex);
                    }
                };
            }

            BatchResult result = new BatchResult(results);
            BATCH_CACHE.put(cacheKey, result);
            return result;
        } catch (Throwable ex) {
            throw new IllegalStateException("Failed to compile batch math expressions", ex);
        }
    }

    private static void emitBatchMethod(ClassWriter cw, MathNode root, String methodName, int varCount) {
        // Static method: slot 0 = double[] vars, cached slots start at 1
        if (root instanceof MathNode.LiteralNode(double value)) {
            MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, methodName, EVAL_DESC, null, null);
            mv.visitCode();
            MathASMUtils.emitDoubleConst(mv, value);
            mv.visitInsn(Opcodes.DRETURN);
            mv.visitMaxs(0, 0);
            mv.visitEnd();
            return;
        }

        int[] usageCount = MathNode.countUsages(root, varCount);
        int[] varSlots = new int[varCount];
        Arrays.fill(varSlots, -1);
        int nextSlot = 1;
        for (int i = 0; i < varCount; i++) {
            if (usageCount[i] >= 2) {
                varSlots[i] = nextSlot;
                nextSlot += 2;
            }
        }

        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, methodName, EVAL_DESC, null, null);
        mv.visitCode();

        for (int i = 0; i < varCount; i++) {
            if (varSlots[i] >= 0) {
                mv.visitVarInsn(Opcodes.ALOAD, 0);
                MathASMUtils.emitIntConst(mv, i);
                mv.visitInsn(Opcodes.DALOAD);
                mv.visitVarInsn(Opcodes.DSTORE, varSlots[i]);
            }
        }

        VariableEmitter staticSlotEmitter = (var, visitor) -> {
            int slot = varSlots[var.index()];
            if (slot >= 0) {
                visitor.visitVarInsn(Opcodes.DLOAD, slot);
            } else {
                visitor.visitVarInsn(Opcodes.ALOAD, 0);
                MathASMUtils.emitIntConst(visitor, var.index());
                visitor.visitInsn(Opcodes.DALOAD);
            }
            if (var.hasDefault()) {
                org.objectweb.asm.Label ok = new org.objectweb.asm.Label();
                visitor.visitInsn(Opcodes.DUP2);
                visitor.visitInsn(Opcodes.DUP2);
                visitor.visitInsn(Opcodes.DCMPL);
                visitor.visitJumpInsn(Opcodes.IFEQ, ok);
                visitor.visitInsn(Opcodes.POP2);
                MathASMUtils.emitDoubleConst(visitor, var.defaultVal());
                visitor.visitLabel(ok);
            }
        };

        MathNodeEmitter.emit(root, mv, staticSlotEmitter);
        mv.visitInsn(Opcodes.DRETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static Map<String, Integer> buildIndexMap(String[] varNames) {
        Map<String, Integer> map = new HashMap<>(varNames.length * 2);
        for (int i = 0; i < varNames.length; i++) {
            map.put(varNames[i], i);
        }
        return map;
    }

    private static void emitDefaultConstructor(ClassWriter cw) {
        MethodVisitor init = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        init.visitCode();
        init.visitVarInsn(Opcodes.ALOAD, 0);
        init.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        init.visitInsn(Opcodes.RETURN);
        init.visitMaxs(1, 1);
        init.visitEnd();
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

    public static final class BatchResult {
        private final CompiledMathExpression[] expressions;

        BatchResult(CompiledMathExpression[] expressions) {
            this.expressions = expressions;
        }

        public CompiledMathExpression get(int index) {
            return expressions[index];
        }

        public int size() {
            return expressions.length;
        }
    }
}
