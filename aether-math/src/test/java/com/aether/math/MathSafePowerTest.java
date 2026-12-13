package com.aether.math;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MathSafePowerTest {

    @AfterEach
    void tearDown() {
        MathEngine.clearCache();
    }

    @Test
    void compileSafeGuardsSpecializedPowerOps() {
        var inv = (MathEngine.Expr1) MathEngine.compileSafe("x^-1", "x");
        var invSq = (MathEngine.Expr1) MathEngine.compileSafe("x^-2", "x");
        var sqrtPow = (MathEngine.Expr1) MathEngine.compileSafe("x^0.5", "x");

        assertEquals(0.0, inv.eval(0.0), 1e-9);
        assertEquals(0.25, inv.eval(4.0), 1e-9);

        assertEquals(0.0, invSq.eval(0.0), 1e-9);
        assertEquals(0.0625, invSq.eval(4.0), 1e-9);

        assertEquals(0.0, sqrtPow.eval(-4.0), 1e-9);
        assertEquals(2.0, sqrtPow.eval(4.0), 1e-9);
    }
}
