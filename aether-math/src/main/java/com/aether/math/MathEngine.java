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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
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

    /**
     * Attempts to fold {@code expression} completely into a constant given {@code constants},
     * emitting <strong>zero</strong> bytecode hidden classes.
     */
    public static OptionalDouble tryFoldConstant(String expression, Map<String, Double> constants, boolean safeMath) {
        MathNode parsed = MathParser.parseAndFold(expression, safeMath);
        MathNode folded = MathSimplifier.canonicalize(parsed, constants, safeMath);
        if (folded instanceof MathNode.LiteralNode(double value)) {
            return OptionalDouble.of(value);
        }
        return OptionalDouble.empty();
    }

    /**
     * Parses, substitutes {@code constants}, and algebraically canonicalizes {@code expression}
     * in a single pass without emitting any bytecode.
     */
    public static MathNode parseCanonical(String expression, Map<String, Double> constants, boolean safeMath) {
        MathNode parsed = MathParser.parseAndFold(expression, safeMath);
        return MathSimplifier.canonicalize(parsed, constants, safeMath);
    }

    /**
     * Partially evaluates and algebraically simplifies {@code expression} against {@code constants},
     * compiling the <em>folded</em> canonical AST with lifted constant slots so constant sub-trees
     * are never recomputed at runtime and Metaspace stays flat across all player constant values.
     */
    public static CompiledMathExpression bindConstants(
            String expression,
            Map<String, Double> constants,
            boolean safeMath,
            String... dynamicVarNames
    ) {
        MathNode folded = parseCanonical(expression, constants, safeMath);
        return compileCanonical(folded, safeMath, dynamicVarNames);
    }

    /**
     * Compiles an already-parsed, algebraically simplified {@link MathNode} into a cached hidden class
     * parameterized by lifted constant slots (zero redundant parsing, zero per-player hidden class churn).
     */
    public static CompiledMathExpression compileCanonical(
            MathNode canonicalNode,
            boolean safeMath,
            String... dynamicVarNames
    ) {
        int dynCount = dynamicVarNames.length;
        if (canonicalNode instanceof MathNode.LiteralNode(double value)) {
            return constantExpression(value, dynCount);
        }
        Map<String, Integer> dynIndex = buildIndexMap(dynamicVarNames);
        CompiledMathExpression trivial = tryInlineTrivial(canonicalNode, dynIndex, dynCount);
        if (trivial != null) {
            return trivial;
        }
        List<Double> lifted = new ArrayList<>();
        StringBuilder shapeKey = new StringBuilder(64);
        shapeKey.append(safeMath ? "S|" : "F|").append(dynCount).append('|');
        MathNode templated = MathSimplifier.liftConstants(canonicalNode, dynIndex, lifted, shapeKey);
        int constCount = lifted.size();
        int totalVars = dynCount + constCount;
        shapeKey.append('|').append(constCount);
        CompiledMathExpression shape = COMPILE_CACHE.get(shapeKey.toString(),
                _ -> totalVars <= 6 ? compileSpecialized(templated, totalVars, safeMath) : compileArray(templated, totalVars, safeMath));
        if (constCount == 0) {
            return shape;
        }
        double[] constVals = new double[constCount];
        for (int i = 0; i < constCount; i++) constVals[i] = lifted.get(i);
        return wrapBound(shape, constVals, dynCount);
    }

    private static CompiledMathExpression tryInlineTrivial(MathNode node, Map<String, Integer> dynIndex, int dynCount) {
        if (dynCount != 1) return null;
        if (node instanceof MathNode.VariableNode v && !v.hasDefault() && Integer.valueOf(0).equals(dynIndex.get(v.name()))) {
            return (Expr1) d0 -> d0;
        }
        if (node instanceof MathNode.UnaryNode(MathNode.VariableNode v, boolean neg)
                && neg && !v.hasDefault() && Integer.valueOf(0).equals(dynIndex.get(v.name()))) {
            return (Expr1) d0 -> -d0;
        }
        if (node instanceof MathNode.BinaryNode(MathNode.VariableNode v, MathNode.LiteralNode(double c), Operator op)
                && op == Operator.ADD && !v.hasDefault() && Integer.valueOf(0).equals(dynIndex.get(v.name()))) {
            return (Expr1) d0 -> d0 + c;
        }
        if (node instanceof MathNode.BinaryNode(MathNode.LiteralNode(double c), MathNode.VariableNode v, Operator op)
                && op == Operator.MULTIPLY && !v.hasDefault() && Integer.valueOf(0).equals(dynIndex.get(v.name()))) {
            return (Expr1) d0 -> c * d0;
        }
        return null;
    }

    private static CompiledMathExpression constantExpression(double value, int varCount) {
        if (varCount <= 6) {
            return switch (varCount) {
                case 0 -> (Expr0) () -> value;
                case 1 -> (Expr1) (_) -> value;
                case 2 -> (Expr2) (_, _) -> value;
                case 3 -> (Expr3) (_, _, _) -> value;
                case 4 -> (Expr4) (_, _, _, _) -> value;
                case 5 -> (Expr5) (_, _, _, _, _) -> value;
                case 6 -> (Expr6) (_, _, _, _, _, _) -> value;
                default -> throw new AssertionError();
            };
        }
        return (double... _) -> value;
    }

    private static CompiledMathExpression wrapBound(CompiledMathExpression shape, double[] constVals, int dynCount) {
        int constCount = constVals.length;
        int total = dynCount + constCount;
        if (dynCount == 0 && total <= 6) {
            return switch (constCount) {
                case 1 -> { double c0 = constVals[0]; var e = (Expr1) shape; yield (Expr0) () -> e.eval(c0); }
                case 2 -> { double c0 = constVals[0], c1 = constVals[1]; var e = (Expr2) shape; yield (Expr0) () -> e.eval(c0, c1); }
                case 3 -> { double c0 = constVals[0], c1 = constVals[1], c2 = constVals[2]; var e = (Expr3) shape; yield (Expr0) () -> e.eval(c0, c1, c2); }
                case 4 -> { double c0 = constVals[0], c1 = constVals[1], c2 = constVals[2], c3 = constVals[3]; var e = (Expr4) shape; yield (Expr0) () -> e.eval(c0, c1, c2, c3); }
                case 5 -> { double c0 = constVals[0], c1 = constVals[1], c2 = constVals[2], c3 = constVals[3], c4 = constVals[4]; var e = (Expr5) shape; yield (Expr0) () -> e.eval(c0, c1, c2, c3, c4); }
                case 6 -> { double c0 = constVals[0], c1 = constVals[1], c2 = constVals[2], c3 = constVals[3], c4 = constVals[4], c5 = constVals[5]; var e = (Expr6) shape; yield (Expr0) () -> e.eval(c0, c1, c2, c3, c4, c5); }
                default -> throw new AssertionError();
            };
        }
        if (dynCount == 1 && total <= 6) {
            return switch (constCount) {
                case 1 -> { double c0 = constVals[0]; var e = (Expr2) shape; yield (Expr1) (d0) -> e.eval(d0, c0); }
                case 2 -> { double c0 = constVals[0], c1 = constVals[1]; var e = (Expr3) shape; yield (Expr1) (d0) -> e.eval(d0, c0, c1); }
                case 3 -> { double c0 = constVals[0], c1 = constVals[1], c2 = constVals[2]; var e = (Expr4) shape; yield (Expr1) (d0) -> e.eval(d0, c0, c1, c2); }
                case 4 -> { double c0 = constVals[0], c1 = constVals[1], c2 = constVals[2], c3 = constVals[3]; var e = (Expr5) shape; yield (Expr1) (d0) -> e.eval(d0, c0, c1, c2, c3); }
                case 5 -> { double c0 = constVals[0], c1 = constVals[1], c2 = constVals[2], c3 = constVals[3], c4 = constVals[4]; var e = (Expr6) shape; yield (Expr1) (d0) -> e.eval(d0, c0, c1, c2, c3, c4); }
                default -> throw new AssertionError();
            };
        }
        if (dynCount == 2 && total <= 6) {
            return switch (constCount) {
                case 1 -> { double c0 = constVals[0]; var e = (Expr3) shape; yield (Expr2) (d0, d1) -> e.eval(d0, d1, c0); }
                case 2 -> { double c0 = constVals[0], c1 = constVals[1]; var e = (Expr4) shape; yield (Expr2) (d0, d1) -> e.eval(d0, d1, c0, c1); }
                case 3 -> { double c0 = constVals[0], c1 = constVals[1], c2 = constVals[2]; var e = (Expr5) shape; yield (Expr2) (d0, d1) -> e.eval(d0, d1, c0, c1, c2); }
                case 4 -> { double c0 = constVals[0], c1 = constVals[1], c2 = constVals[2], c3 = constVals[3]; var e = (Expr6) shape; yield (Expr2) (d0, d1) -> e.eval(d0, d1, c0, c1, c2, c3); }
                default -> throw new AssertionError();
            };
        }
        if (dynCount == 3 && total <= 6) {
            return switch (constCount) {
                case 1 -> { double c0 = constVals[0]; var e = (Expr4) shape; yield (Expr3) (d0, d1, d2) -> e.eval(d0, d1, d2, c0); }
                case 2 -> { double c0 = constVals[0], c1 = constVals[1]; var e = (Expr5) shape; yield (Expr3) (d0, d1, d2) -> e.eval(d0, d1, d2, c0, c1); }
                case 3 -> { double c0 = constVals[0], c1 = constVals[1], c2 = constVals[2]; var e = (Expr6) shape; yield (Expr3) (d0, d1, d2) -> e.eval(d0, d1, d2, c0, c1, c2); }
                default -> throw new AssertionError();
            };
        }
        double[] frozen = constVals.clone();
        return (double... dynVars) -> {
            double[] buf = new double[dynCount + frozen.length];
            int copyLen = Math.min(dynCount, dynVars.length);
            System.arraycopy(dynVars, 0, buf, 0, copyLen);
            System.arraycopy(frozen, 0, buf, dynCount, frozen.length);
            return shape.evaluate(buf);
        };
    }

    private static CompiledMathExpression compileInternal(String expression, boolean safeMath, String... varNames) {
        String cacheKey = (safeMath ? "safe\0" : "") + expression + '\0' + Arrays.toString(varNames);
        return COMPILE_CACHE.get(cacheKey, _ -> doCompile(expression, varNames, safeMath));
    }

    private static CompiledMathExpression doCompile(String expression, String[] varNames, boolean safeMath) {
        Map<String, Integer> indexMap = buildIndexMap(varNames);
        MathNode parsed = MathParser.parseWithIndex(expression, indexMap, safeMath);
        MathNode root = bindIndices(MathSimplifier.canonicalize(parsed, safeMath), indexMap);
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

    private static MathNode bindIndices(MathNode node, Map<String, Integer> indexMap) {
        return switch (node) {
            case MathNode.LiteralNode lit -> lit;
            case MathNode.VariableNode v -> new MathNode.VariableNode(v.name(), indexMap.getOrDefault(v.name(), v.index()), v.defaultVal());
            case MathNode.UnaryNode u -> new MathNode.UnaryNode(bindIndices(u.operand(), indexMap), u.isNegation());
            case MathNode.BinaryNode b -> new MathNode.BinaryNode(bindIndices(b.left(), indexMap), bindIndices(b.right(), indexMap), b.op());
            case MathNode.FunctionNode f -> {
                List<MathNode> next = new ArrayList<>(f.arguments().size());
                for (MathNode a : f.arguments()) next.add(bindIndices(a, indexMap));
                yield new MathNode.FunctionNode(f.function(), next);
            }
            case MathNode.TernaryNode t -> new MathNode.TernaryNode(
                    bindIndices(t.condition(), indexMap), bindIndices(t.trueExpr(), indexMap), bindIndices(t.falseExpr(), indexMap));
        };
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
