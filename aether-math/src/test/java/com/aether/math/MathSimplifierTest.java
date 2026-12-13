package com.aether.math;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class MathSimplifierTest {

    @Test
    void flattensSumsProductsAugmentsAndLikeTerms() {
        MathNode n1 = MathEngine.parseCanonical(
                "((6 + level * 2.5 + x * 0.2 + x * 0.1 + 4) * 1.25) * 1.2",
                Map.of("level", 2.0),
                true
        );
        // (6 + 5 + 4 + 0.3 * x) * 1.5 = 0.45 * x + 22.5
        var fn = MathEngine.compileCanonical(n1, true, "x");
        assertEquals(22.5 + 0.45 * 20.0, fn.evaluate(20.0), 1e-9);
        assertInstanceOf(MathNode.BinaryNode.class, n1);
        var sum = (MathNode.BinaryNode) n1;
        assertEquals(Operator.ADD, sum.op());
        assertEquals(22.5, ((MathNode.LiteralNode) sum.right()).value(), 1e-9);
        var prod = (MathNode.BinaryNode) sum.left();
        assertEquals(Operator.MULTIPLY, prod.op());
        assertEquals(0.45, ((MathNode.LiteralNode) prod.left()).value(), 1e-9);
        assertEquals("x", ((MathNode.VariableNode) prod.right()).name());
    }

    @Test
    void collapsesDivisionLerpClampAndDeadTernaryBranch() {
        MathNode div = MathEngine.parseCanonical("(x / 4) / 2.5", Map.of(), true);
        var divFn = MathEngine.compileCanonical(div, true, "x");
        assertEquals(1.0, divFn.evaluate(10.0), 1e-9);

        MathNode clamped = MathEngine.parseCanonical("min(100, max(10, min(80, max(20, x))))", Map.of(), true);
        assertInstanceOf(MathNode.FunctionNode.class, clamped);
        var cf = (MathNode.FunctionNode) clamped;
        assertEquals(MathFunction.CLAMP, cf.function());
        assertEquals(20.0, ((MathNode.LiteralNode) cf.arguments().get(1)).value(), 1e-9);
        assertEquals(80.0, ((MathNode.LiteralNode) cf.arguments().get(2)).value(), 1e-9);

        MathNode dead = MathEngine.parseCanonical("level >= 3 ? x * 2 : dead_var * 99", Map.of("level", 5.0), true);
        assertEquals(java.util.List.of("x"), MathNode.collectVarNames(dead));
        assertEquals(14.0, MathEngine.compileCanonical(dead, true, "x").evaluate(7.0), 1e-9);

        MathNode lerp = MathEngine.parseCanonical("lerp(10, 30, t)", Map.of(), true);
        assertEquals(20.0, MathEngine.compileCanonical(lerp, true, "t").evaluate(0.5), 1e-9);
    }

    @Test
    void doesNotMergeImpureRandCalls() {
        MathNode n = MathEngine.parseCanonical("rand(1) - rand(1)", Map.of(), true);
        assertFalse(n instanceof MathNode.LiteralNode, "Two distinct rand() calls must not cancel out");
    }

    @Test
    void bindConstantsSharesSingleHiddenClassShapeAcrossDistinctValues() {
        MathEngine.clearCache();
        for (int lv = 1; lv <= 30; lv++) {
            var e = MathEngine.bindConstants("sqrt(x + level * 2) + level * 3", Map.of("level", (double) lv), true, "x");
            assertEquals(Math.sqrt(10.0 + lv * 2.0) + lv * 3.0, e.evaluate(10.0), 1e-9);
        }
        assertEquals(1, MathEngine.cacheSize());
    }
}
