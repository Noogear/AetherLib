package com.aether.math;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class MathEngineTest {

    @AfterEach
    void tearDown() {
        MathEngine.setMaxCacheSize(0);
        MathEngine.clearCache();
        MathFunction.unregister("probe_side_effect");
        MathFunction.unregister("double_it");
    }

    @Test
    void evaluatesFourToSixInputsWithPrimitiveSignatures() {
        var four = (MathEngine.Expr4) MathEngine.compile("a + d", "a", "b", "c", "d");
        var five = (MathEngine.Expr5) MathEngine.compile("b - x", "a", "b", "c", "d", "x");
        var six = (MathEngine.Expr6) MathEngine.compile("a + b + c + d + x + f", "a", "b", "c", "d", "x", "f");
        var constant = (MathEngine.Expr6) MathEngine.compile("2", "a", "b", "c", "d", "e", "f");
        assertEquals(5.0, four.eval(1, 2, 3, 4));
        assertEquals(-3.0, five.eval(1, 2, 3, 4, 5));
        assertEquals(21.0, six.eval(1, 2, 3, 4, 5, 6));
        assertEquals(21.0, six.evaluate(1, 2, 3, 4, 5, 6));
        assertEquals(2.0, constant.eval(1, 2, 3, 4, 5, 6));
    }

    @Test
    void supportsExpPowLog2SignumSumBatchSafeReferencedVarsAndMethodHandleCustomFunc() {
        var e = (MathEngine.Expr2) MathEngine.compile("exp(a) + pow(2, b) + log2(8) + signum(-5)", "a", "b");
        assertEquals(Math.exp(1.0) + 8.0 + 3.0 - 1.0, e.eval(1.0, 3.0), 1e-9);

        var summed = (MathEngine.Expr1) MathEngine.compile("sum(i, 1, n, i * 2)", "n");
        assertEquals(30.0, summed.eval(5.0), 1e-9);

        var safeBatch = MathEngine.compileBatchSafe(new String[]{"a / b", "sqrt(a)"}, "a", "b");
        assertEquals(0.0, safeBatch.get(0).evaluate(10.0, 0.0), 1e-9);
        assertEquals(0.0, safeBatch.get(1).evaluate(-4.0, 1.0), 1e-9);

        var spec = FormulaSpec.of("base * exp(-k * (stock - median) / median) + sum(i, 1, 3, i)");
        assertEquals(java.util.Set.of("base", "k", "stock", "median"), spec.referencedVariables());

        MathFunction.register("double_it", (double x) -> x * 2.0, false);
        var custom = (MathEngine.Expr1) MathEngine.compile("double_it(x) + 1", "x");
        assertEquals(11.0, custom.eval(5.0), 1e-9);
    }

    @Test
    void specializedInterfacesAndArithmetic() {
        var e0 = (MathEngine.Expr0) MathEngine.compile("2 + 3 * 4 - 2^3");
        assertEquals(6.0, e0.eval(), 1e-9);

        var e1 = (MathEngine.Expr1) MathEngine.compile("x * x * x + x^4 - --x", "x");
        assertEquals(8.0 + 16.0 - 2.0, e1.eval(2.0), 1e-9);

        var e2 = (MathEngine.Expr2) MathEngine.compile("{hp} / {max} * 100", "hp", "max");
        assertEquals(60.0, e2.eval(60.0, 100.0), 1e-9);

        var e3 = (MathEngine.Expr3) MathEngine.compile("clamp(lerp(a, b, t), 0, 100)", "a", "b", "t");
        assertEquals(50.0, e3.eval(0.0, 100.0, 0.5), 1e-9);
        assertEquals(100.0, e3.eval(0.0, 200.0, 0.8), 1e-9);
    }

    @Test
    void arrayPathWithRepeatedVariableCaching() {
        var expr = MathEngine.compile("(a + a + b) * (c + d + a) - b", "a", "b", "c", "d");
        // (2+2+3) * (4+5+2) - 3 = 7 * 11 - 3 = 74
        assertEquals(74.0, expr.evaluate(2.0, 3.0, 4.0, 5.0), 1e-9);
    }

    @Test
    void compileBatchUsesLambdaMetafactoryCorrectly() {
        MathEngine.BatchResult batch = MathEngine.compileBatch(
                new String[]{
                        "{hp} / {max} * 100",
                        "{hp} > 0 ? 1 : 0",
                        "{max} - {hp}",
                        "42"
                },
                "hp", "max"
        );
        assertEquals(4, batch.size());
        assertEquals(60.0, batch.get(0).evaluate(60.0, 100.0), 1e-9);
        assertEquals(1.0, batch.get(1).evaluate(60.0, 100.0), 1e-9);
        assertEquals(0.0, batch.get(1).evaluate(0.0, 100.0), 1e-9);
        assertEquals(40.0, batch.get(2).evaluate(60.0, 100.0), 1e-9);
        assertEquals(42.0, batch.get(3).evaluate(60.0, 100.0), 1e-9);
    }

    @Test
    void nanComparisonsMatchIeee754Semantics() {
        var lt = (MathEngine.Expr2) MathEngine.compile("a < b", "a", "b");
        var lte = (MathEngine.Expr2) MathEngine.compile("a <= b", "a", "b");
        var gt = (MathEngine.Expr2) MathEngine.compile("a > b", "a", "b");
        var gte = (MathEngine.Expr2) MathEngine.compile("a >= b", "a", "b");
        var eq = (MathEngine.Expr2) MathEngine.compile("a == b", "a", "b");
        var neq = (MathEngine.Expr2) MathEngine.compile("a != b", "a", "b");

        assertEquals(0.0, lt.eval(Double.NaN, 5.0));
        assertEquals(0.0, lte.eval(Double.NaN, 5.0));
        assertEquals(0.0, gt.eval(Double.NaN, 5.0));
        assertEquals(0.0, gte.eval(Double.NaN, 5.0));
        assertEquals(0.0, eq.eval(Double.NaN, Double.NaN));
        assertEquals(1.0, neq.eval(Double.NaN, Double.NaN));
    }

    @Test
    void variableDefaultFallbackOnNaN() {
        var expr = (MathEngine.Expr1) MathEngine.compile("{bonus:-10} * 2", "bonus");
        assertEquals(20.0, expr.eval(Double.NaN), 1e-9);
        assertEquals(10.0, expr.eval(5.0), 1e-9);
    }

    @Test
    void shortCircuitAndTernarySkipUntakenBranch() {
        AtomicInteger calls = new AtomicInteger();
        MathFunction.register("probe_side_effect", x -> {
            calls.incrementAndGet();
            return x;
        }, false);

        var andExpr = (MathEngine.Expr1) MathEngine.compile("x > 0 && probe_side_effect(1)", "x");
        assertEquals(0.0, andExpr.eval(0.0));
        assertEquals(0, calls.get());
        assertEquals(1.0, andExpr.eval(5.0));
        assertEquals(1, calls.get());

        var ternary = (MathEngine.Expr1) MathEngine.compile("x > 0 ? 10 : probe_side_effect(20)", "x");
        assertEquals(10.0, ternary.eval(1.0));
        assertEquals(1, calls.get());
        assertEquals(20.0, ternary.eval(0.0));
        assertEquals(2, calls.get());
    }

    @Test
    void customFunctionsAndBuiltins() {
        MathFunction.register("double_it", x -> x * 2.0);
        var expr = (MathEngine.Expr1) MathEngine.compile("double_it(x) + map(x, 0, 10, 0, 100)", "x");
        assertEquals(60.0, expr.eval(5.0), 1e-9);

        var randExpr = (MathEngine.Expr1) MathEngine.compile("rand(x)", "x");
        double v = randExpr.eval(10.0);
        assertTrue(v >= 0.0 && v < 10.0);
    }

    @Test
    void parseErrorProvidesDiagnosticCaret() {
        MathParseException ex = assertThrows(MathParseException.class, () -> MathEngine.compile("1 + (2 * 3"));
        assertTrue(ex.getMessage().contains("Mismatched parentheses"));
        assertTrue(ex.getMessage().contains("^"));
    }

    @Test
    void lruCacheEvictsOldEntries() {
        MathEngine.setMaxCacheSize(2);
        MathEngine.compile("x + 1", "x");
        MathEngine.compile("x + 2", "x");
        MathEngine.compile("x + 3", "x");
        assertEquals(2, MathEngine.cacheSize());

        MathEngine.setMaxCacheSize(0);
        assertTrue(MathEngine.getMaxCacheSize() > 0);
        var first = MathEngine.compile("x * 7 + 3", "x");
        var second = MathEngine.compile("x * 7 + 3", "x");
        assertSame(first, second);
    }

    @Test
    void generatedClassFileBytecodeVerifiesCleanly() {
        var cf = java.lang.classfile.ClassFile.of();
        assertTrue(cf.verify(MathEngine.compileSpecializedBytesForTest("sin(x) + {y:-2} > 0 ? x / y : sqrt(x)", true, "x", "y")).isEmpty());
        assertTrue(cf.verify(MathEngine.compileSpecializedBytesForTest("(a + a + b) * (c + d + a) - b", false, "a", "b", "c", "d")).isEmpty());
    }

    @Test
    void tauUnarySmoothstepAndSafeModeAvoidNaN() {
        var tauExpr = (MathEngine.Expr0) MathEngine.compile("tau / pi");
        assertEquals(2.0, tauExpr.eval(), 1e-9);

        var smooth1 = (MathEngine.Expr1) MathEngine.compile("smoothstep(x)", "x");
        assertEquals(0.0, smooth1.eval(-0.5), 1e-9);
        assertEquals(0.5, smooth1.eval(0.5), 1e-9);
        assertEquals(1.0, smooth1.eval(1.5), 1e-9);

        var safeDiv = (MathEngine.Expr2) MathEngine.compileSafe("a / b", "a", "b");
        assertEquals(0.0, safeDiv.eval(10.0, 0.0), 1e-9);
        assertEquals(5.0, safeDiv.eval(10.0, 2.0), 1e-9);

        var safeSqrt = (MathEngine.Expr1) MathEngine.compileSafe("sqrt(x)", "x");
        assertEquals(0.0, safeSqrt.eval(-9.0), 1e-9);
        assertEquals(3.0, safeSqrt.eval(9.0), 1e-9);

        var safeFolded = (MathEngine.Expr0) MathEngine.compileSafe("1 / 0 + sqrt(-4)");
        assertEquals(0.0, safeFolded.eval(), 1e-9);

        // Standard IEEE-754 compile remains unaffected and cached separately
        var ieeeDiv = (MathEngine.Expr2) MathEngine.compile("a / b", "a", "b");
        assertTrue(Double.isInfinite(ieeeDiv.eval(10.0, 0.0)));

        // Unary minus inside function args, parens, ternary branches, and uppercase PI/TAU constants
        var negArgs = (MathEngine.Expr2) MathEngine.compileSafe(
                "clamp(a - 1, -1, 1) + abs(-b) + (a > 0 ? -2 : -3) + (-1)",
                "a", "b"
        );
        assertEquals(0.0 + 4.0 - 2.0 - 1.0, negArgs.eval(1.0, 4.0), 1e-9);

        var upperConst = (MathEngine.Expr3) MathEngine.compileSafe(
                "sin(p * TAU * 2) * -18 * env + cos(p * PI)",
                "t", "p", "env"
        );
        assertEquals(Math.sin(0.25 * Math.PI * 4.0) * -18.0 * 0.5 + Math.cos(0.25 * Math.PI),
                upperConst.eval(0.0, 0.25, 0.5), 1e-9);
    }

    public record FormulaHolder(FormulaSpec heal) {
    }

    @Test
    void formulaCodecsValidateAtLoadTimeAndEvaluate(@org.junit.jupiter.api.io.TempDir java.nio.file.Path tempDir) throws Exception {
        java.nio.file.Path file = tempDir.resolve("formula.yml");
        java.nio.file.Files.writeString(file, "heal: '2 + (level - 1) * 1.5'\n");
        var cm = com.aether.config.core.ConfigManager.builder()
                .format(com.aether.config.yaml.YamlFormat.create())
                .codecs(r -> r.register(FormulaSpec.class, FormulaCodecs.forVariables("level")))
                .strictMode(true)
                .build();
        var loaded = cm.load(FormulaHolder.class, file).get();
        assertEquals(5.0, loaded.heal().evaluate(3.0), 1e-9);

        java.nio.file.Path badFile = tempDir.resolve("bad_formula.yml");
        java.nio.file.Files.writeString(badFile, "heal: '2 + (unknownVar * 3'\n");
        assertThrows(com.aether.config.diagnostic.ConfigException.class, () -> cm.load(FormulaHolder.class, badFile));
    }
}
