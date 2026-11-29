package com.aether.math;

import java.util.ArrayList;
import java.util.List;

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
        MathNode.CustomFunctionNode {

    static List<String> collectVarNames(MathNode root) {
        List<String> vars = new ArrayList<>();
        collectVarNamesInto(root, vars);
        return vars;
    }

    private static void collectVarNamesInto(MathNode node, List<String> list) {
        switch (node) {
            case LiteralNode ignored -> {
            }
            case VariableNode v -> list.add(v.name());
            case UnaryNode u -> collectVarNamesInto(u.operand(), list);
            case BinaryNode b -> {
                collectVarNamesInto(b.left(), list);
                collectVarNamesInto(b.right(), list);
            }
            case FunctionNode f -> {
                for (MathNode arg : f.arguments()) collectVarNamesInto(arg, list);
            }
            case TernaryNode t -> {
                collectVarNamesInto(t.condition(), list);
                collectVarNamesInto(t.trueExpr(), list);
                collectVarNamesInto(t.falseExpr(), list);
            }
            case CustomFunctionNode cf -> {
                for (MathNode arg : cf.arguments()) collectVarNamesInto(arg, list);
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
}
