package com.aether.math.bound;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class BoundNumberAndFormulaBinderTest {

    private record Scope(double x, double y) {}

    private static BoundNumber.DoubleInput<Scope> resolve(String name, Map<String, Double> consts) {
        return switch (name) {
            case "x" -> Scope::x;
            case "y" -> Scope::y;
            default -> {
                double v = consts.getOrDefault(name, 0.0);
                yield _ -> v;
            }
        };
    }

    @Test
    void unitParserHandlesDurationsAndFormulaSugar() {
        assertEquals(80L, UnitParser.parseTicks("4s", 0L, false));
        assertEquals(10L, UnitParser.parseTicks("500ms", 0L, false));
        assertEquals(1200L, UnitParser.parseTicks("1m", 0L, false));
        assertEquals(2500L, UnitParser.parseMillis("2.5s", 0L));
        assertEquals(200L, UnitParser.parseMillis("4t", 0L));
        assertEquals("rand(6, 9) + level * 2.5", UnitParser.normalizeFormula("6~9 + level * 2.5", false));
        assertEquals("min(0.6, 0.15 + level * 0.08)", UnitParser.normalizeFormula("min(60%, 15% + level * 8%)", false));
        assertEquals("max(80.0, 200.0 - level * 20.0)", UnitParser.normalizeFormula("max(4s, 10s - level * 1s)", true));
        assertEquals("kb_res - 1", UnitParser.normalizeFormula("kb-res - 1", false));
    }

    @Test
    void formulaBinderSpecializesConstAffineClampAndNonlinearForms() {
        Scope s = new Scope(10.0, 4.0);

        BoundNumber<Scope> constant = FormulaBinder.bind("2 + 3 * level", 0.0, false, Map.of("level", 4.0), BoundNumberAndFormulaBinderTest::resolve);
        assertInstanceOf(BoundNumber.Const.class, constant);
        assertEquals(14.0, constant.eval(s), 1e-9);

        BoundNumber<Scope> affine1 = FormulaBinder.bind("x * 2 + 5", 0.0, false, Map.of(), BoundNumberAndFormulaBinderTest::resolve);
        assertInstanceOf(BoundNumber.Affine1.class, affine1);
        assertEquals(25.0, affine1.eval(s), 1e-9);

        BoundNumber<Scope> clamped = FormulaBinder.bind("clamp(x * 3, 0, 20)", 0.0, false, Map.of(), BoundNumberAndFormulaBinderTest::resolve);
        assertInstanceOf(BoundNumber.ClampAffine1.class, clamped);
        assertEquals(20.0, clamped.eval(s), 1e-9);

        BoundNumber<Scope> affine2 = FormulaBinder.bind("x * 2 + y * 3 + 1", 0.0, false, Map.of(), BoundNumberAndFormulaBinderTest::resolve);
        assertInstanceOf(BoundNumber.Affine2.class, affine2);
        assertEquals(33.0, affine2.eval(s), 1e-9);

        BoundNumber<Scope> nonlinear = FormulaBinder.bind("sqrt(x + 6) + y % 3", 0.0, false, Map.of(), BoundNumberAndFormulaBinderTest::resolve);
        assertInstanceOf(BoundNumber.CompiledN.class, nonlinear);
        assertEquals(5.0, nonlinear.eval(s), 1e-9);

        BoundNumber<Scope> scaled = affine1.scaledBy(2.0).clamped(0.0, 40.0);
        assertInstanceOf(BoundNumber.ClampAffine1.class, scaled);
        assertEquals(40.0, scaled.eval(s), 1e-9);
    }
}
