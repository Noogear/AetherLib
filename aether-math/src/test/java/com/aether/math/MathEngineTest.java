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
    void supportsExpPowLog2SignumAndReferencedVars() {
        var e = (MathEngine.Expr2) MathEngine.compile("exp(a) + pow(2, b) + log2(8) + signum(-5)", "a", "b");
        assertEquals(Math.exp(1.0) + 8.0 + 3.0 - 1.0, e.eval(1.0, 3.0), 1e-9);

        var spec = FormulaSpec.of("base * exp(-k * (stock - median) / median)");
        assertEquals(java.util.Set.of("base", "k", "stock", "median"), spec.referencedVariables());

        var powFast = (MathEngine.Expr1) MathEngine.compile("x^5 + x^-1 + x^0.5", "x");
        assertEquals(1024.0 + 0.25 + 2.0, powFast.eval(4.0), 1e-9);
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
    void shortCircuitAndBuiltins() {
        var andExpr = (MathEngine.Expr1) MathEngine.compile("x > 0 && x < 10", "x");
        assertEquals(0.0, andExpr.eval(0.0));
        assertEquals(1.0, andExpr.eval(5.0));

        var ternary = (MathEngine.Expr1) MathEngine.compile("x > 0 ? 10 : 20", "x");
        assertEquals(10.0, ternary.eval(1.0));
        assertEquals(20.0, ternary.eval(0.0));

        var expr = (MathEngine.Expr1) MathEngine.compile("map(x, 0, 10, 0, 100)", "x");
        assertEquals(50.0, expr.eval(5.0), 1e-9);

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

    @Test
    void supportsVariadicRandAndMetaspaceSafeConstantBinding() {
        var r0 = (MathEngine.Expr0) MathEngine.compileSafe("rand()");
        double v0 = r0.eval();
        assertTrue(v0 >= 0.0 && v0 < 1.0);

        var r2 = (MathEngine.Expr0) MathEngine.compileSafe("rand(6, 9)");
        for (int i = 0; i < 32; i++) {
            double v2 = r2.eval();
            assertTrue(v2 >= 6.0 && v2 < 9.0, "out of range: " + v2);
        }

        MathEngine.clearCache();
        var folded = MathEngine.tryFoldConstant("(8 + level * 3.5) * mult", java.util.Map.of("level", 3.0, "mult", 1.25), true);
        assertTrue(folded.isPresent());
        assertEquals(23.125, folded.getAsDouble(), 1e-9);
        assertEquals(0, MathEngine.cacheSize());

        // Constant-bound dynamic formulas share ONE hidden class regardless of player constant count
        for (int i = 1; i <= 50; i++) {
            var bound = (MathEngine.Expr1) MathEngine.bindConstants(
                    "8 + level * 3.5 + power * mult",
                    java.util.Map.of("level", (double) i, "mult", 0.5 + i * 0.01),
                    true,
                    "power"
            );
            assertEquals(8 + i * 3.5 + 10.0 * (0.5 + i * 0.01), bound.eval(10.0), 1e-9);
        }
        assertEquals(1, MathEngine.cacheSize());

        // Branch folded to constant emits zero classes
        var deadBranch = (MathEngine.Expr1) FormulaSpec.of("level >= 5 ? power * 2 : 0")
                .bindConstants(java.util.Map.of("level", 3.0), "power");
        assertEquals(0.0, deadBranch.eval(999.0), 1e-9);
        assertEquals(1, MathEngine.cacheSize());
    }
}
