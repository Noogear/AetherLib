package com.aether.math;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Sealed AST representation for zero-boxing mathematical expression compilation.
 */
public sealed interface MathNode permits
        MathNode.LiteralNode,
        MathNode.VariableNode,
        MathNode.BinaryNode,
        MathNode.UnaryNode,
        MathNode.FunctionNode,
        MathNode.TernaryNode,
        MathNode.CustomFunctionNode,
        MathNode.SumNode {

    /** Negative sentinel base for loop-bound variables inside {@link SumNode}. */
    int LOOP_VAR_INDEX_BASE = -100;

    static List<String> collectVarNames(MathNode root) {
        List<String> vars = new ArrayList<>();
        collectVarNamesInto(root, vars, Set.of());
        return vars;
    }

    private static void collectVarNamesInto(MathNode node, List<String> list, Set<String> boundLoopVars) {
        switch (node) {
            case LiteralNode ignored -> {
            }
            case VariableNode v -> {
                if (!boundLoopVars.contains(v.name())) {
                    list.add(v.name());
                }
            }
            case UnaryNode u -> collectVarNamesInto(u.operand(), list, boundLoopVars);
            case BinaryNode b -> {
                collectVarNamesInto(b.left(), list, boundLoopVars);
                collectVarNamesInto(b.right(), list, boundLoopVars);
            }
            case FunctionNode f -> {
                for (MathNode arg : f.arguments()) collectVarNamesInto(arg, list, boundLoopVars);
            }
            case TernaryNode t -> {
                collectVarNamesInto(t.condition(), list, boundLoopVars);
                collectVarNamesInto(t.trueExpr(), list, boundLoopVars);
                collectVarNamesInto(t.falseExpr(), list, boundLoopVars);
            }
            case CustomFunctionNode cf -> {
                for (MathNode arg : cf.arguments()) collectVarNamesInto(arg, list, boundLoopVars);
            }
            case SumNode s -> {
                collectVarNamesInto(s.startExpr(), list, boundLoopVars);
                collectVarNamesInto(s.endExpr(), list, boundLoopVars);
                Set<String> inner = new HashSet<>(boundLoopVars);
                inner.add(s.loopVar());
                collectVarNamesInto(s.body(), list, inner);
            }
        }
    }

    static int[] countUsages(MathNode root, int varCount) {
        int[] counts = new int[varCount];
        countUsagesInto(root, counts);
        return counts;
    }

    private static void countUsagesInto(MathNode node, int[] counts) {
        switch (node) {
            case LiteralNode ignored -> {
            }
            case VariableNode v -> {
                if (v.index() >= 0 && v.index() < counts.length) {
                    counts[v.index()]++;
                }
            }
            case UnaryNode u -> countUsagesInto(u.operand(), counts);
            case BinaryNode b -> {
                countUsagesInto(b.left(), counts);
                countUsagesInto(b.right(), counts);
            }
            case FunctionNode f -> {
                for (MathNode arg : f.arguments()) countUsagesInto(arg, counts);
            }
            case TernaryNode t -> {
                countUsagesInto(t.condition(), counts);
                countUsagesInto(t.trueExpr(), counts);
                countUsagesInto(t.falseExpr(), counts);
            }
            case CustomFunctionNode cf -> {
                for (MathNode arg : cf.arguments()) countUsagesInto(arg, counts);
            }
            case SumNode s -> {
                countUsagesInto(s.startExpr(), counts);
                countUsagesInto(s.endExpr(), counts);
                countUsagesInto(s.body(), counts);
            }
        }
    }

    record LiteralNode(double value) implements MathNode {
    }

    record VariableNode(String name, int index, double defaultVal) implements MathNode {
        public VariableNode(String name) {
            this(name, -1, Double.NaN);
        }

        public VariableNode(String name, double defaultVal) {
            this(name, -1, defaultVal);
        }

        public VariableNode(String name, int index) {
            this(name, index, Double.NaN);
        }

        public boolean hasDefault() {
            return !Double.isNaN(defaultVal);
        }
    }

    record BinaryNode(MathNode left, MathNode right, Operator op) implements MathNode {
    }

    record UnaryNode(MathNode operand, boolean isNegation) implements MathNode {
    }

    record FunctionNode(MathFunction function, List<MathNode> arguments) implements MathNode {
    }

    record TernaryNode(MathNode condition, MathNode trueExpr, MathNode falseExpr) implements MathNode {
    }

    record CustomFunctionNode(String name, List<MathNode> arguments, boolean foldable) implements MathNode {
    }

    /** Bounded discrete summation {@code sum(loopVar, start, end, body)} with loop nesting depth. */
    record SumNode(String loopVar, int depth, MathNode startExpr, MathNode endExpr, MathNode body) implements MathNode {
    }
}
