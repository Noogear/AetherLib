package com.aether.math;

import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Bytecode-compiling mathematical expression engine backed by Java 21 hidden classes and
 * lock-free bounded caching.
 */
public final class MathEngine {

    private static final AtomicInteger CLASS_COUNTER = new AtomicInteger(0);
    private static final MethodHandles.Lookup LOOKUP = MethodHandles.lookup();
    private static final String GENERATED_PKG = MathEngine.class.getPackageName().replace('.', '/');
    private static final String EXPR_INTERFACE = Type.getInternalName(CompiledMathExpression.class);
    private static final String EVAL_DESC = "([D)D";

    private static final ConcurrentHashMap<String, BatchResult> BATCH_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, CompiledMathExpression> COMPILE_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentLinkedQueue<String> CACHE_ORDER = new ConcurrentLinkedQueue<>();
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
        evictIfNeeded();
    }

    public static void clearCache() {
        COMPILE_CACHE.clear();
        CACHE_ORDER.clear();
        BATCH_CACHE.clear();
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
        CompiledMathExpression existing = COMPILE_CACHE.get(cacheKey);
        if (existing != null) {
            return existing;
        }
        CompiledMathExpression compiled = doCompile(expression, varNames, safeMath);
        CompiledMathExpression raced = COMPILE_CACHE.putIfAbsent(cacheKey, compiled);
        if (raced != null) {
            return raced;
        }
        if (maxCacheCapacity > 0) {
            CACHE_ORDER.offer(cacheKey);
            evictIfNeeded();
        }
        return compiled;
    }

    private static void evictIfNeeded() {
        int cap = maxCacheCapacity;
        if (cap <= 0) {
            return;
        }
        while (COMPILE_CACHE.size() > cap) {
            String oldest = CACHE_ORDER.poll();
            if (oldest == null) {
                // Fallback if entries were inserted while capacity was 0
                var it = COMPILE_CACHE.keySet().iterator();
                if (it.hasNext()) {
                    COMPILE_CACHE.remove(it.next());
                } else {
                    break;
                }
            } else {
                COMPILE_CACHE.remove(oldest);
            }
        }
    }

    private static CompiledMathExpression doCompile(String expression, String[] varNames, boolean safeMath) {
        Map<String, Integer> indexMap = buildIndexMap(varNames);
        MathNode root = MathParser.parseWithIndex(expression, indexMap, safeMath);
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
            return compileSpecialized(root, varCount, safeMath);
        }
        return compileArray(root, varCount, safeMath);
    }

    private static CompiledMathExpression compileSpecialized(MathNode root, int varCount, boolean safeMath) {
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
        MathNodeEmitter.emit(root, mv, MathNodeEmitter.slotBased(varSlots, 1), safeMath);
        mv.visitInsn(Opcodes.DRETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();

        cw.visitEnd();
        return defineHiddenInstance(cw.toByteArray());
    }

    private static CompiledMathExpression compileArray(MathNode root, int varCount, boolean safeMath) {
        int[] varSlots = allocateCachedSlots(root, varCount, 2);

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
        emitSlotPreloads(mv, varSlots, 1);
        MathNodeEmitter.emit(root, mv, MathNodeEmitter.slotBased(varSlots, 1), safeMath);
        mv.visitInsn(Opcodes.DRETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();

        cw.visitEnd();
        return defineHiddenInstance(cw.toByteArray());
    }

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
        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, methodName, EVAL_DESC, null, null);
        mv.visitCode();
        if (root instanceof MathNode.LiteralNode(double value)) {
            MathASMUtils.emitDoubleConst(mv, value);
        } else {
            int[] varSlots = allocateCachedSlots(root, varCount, 1);
            emitSlotPreloads(mv, varSlots, 0);
            MathNodeEmitter.emit(root, mv, MathNodeEmitter.slotBased(varSlots, 0));
        }
        mv.visitInsn(Opcodes.DRETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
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

    private static void emitSlotPreloads(MethodVisitor mv, int[] varSlots, int arrayLocalSlot) {
        for (int i = 0; i < varSlots.length; i++) {
            if (varSlots[i] >= 0) {
                mv.visitVarInsn(Opcodes.ALOAD, arrayLocalSlot);
                MathASMUtils.emitIntConst(mv, i);
                mv.visitInsn(Opcodes.DALOAD);
                mv.visitVarInsn(Opcodes.DSTORE, varSlots[i]);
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
