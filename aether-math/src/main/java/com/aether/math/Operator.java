package com.aether.math;

import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.util.function.DoubleBinaryOperator;

/**
 * Binary operators with precedence, associativity, constant-folding evaluation, and JVM bytecode emission.
 */
public enum Operator {

    ADD("+", 1, true, Double::sum, Opcodes.DADD),
    SUBTRACT("-", 1, true, (l, r) -> l - r, Opcodes.DSUB),
    MULTIPLY("*", 2, true, (l, r) -> l * r, Opcodes.DMUL),
    DIVIDE("/", 2, true, (l, r) -> l / r, Opcodes.DDIV),
    MODULO("%", 2, true, (l, r) -> l % r, Opcodes.DREM),
    POWER("^", 3, false, Math::pow, -1) {
        @Override
        public void emit(MethodVisitor mv) {
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Math", "pow", "(DD)D", false);
        }
    },

    EQ("==", 0, true, (l, r) -> l == r ? 1.0 : 0.0, -1) {
        @Override
        public void emit(MethodVisitor mv) {
            MathNodeEmitter.emitCompare(mv, Opcodes.DCMPL, Opcodes.IFEQ);
        }
    },
    NEQ("!=", 0, true, (l, r) -> l != r ? 1.0 : 0.0, -1) {
        @Override
        public void emit(MethodVisitor mv) {
            MathNodeEmitter.emitCompare(mv, Opcodes.DCMPL, Opcodes.IFNE);
        }
    },
    GT(">", 0, true, (l, r) -> l > r ? 1.0 : 0.0, -1) {
        @Override
        public void emit(MethodVisitor mv) {
            MathNodeEmitter.emitCompare(mv, Opcodes.DCMPL, Opcodes.IFGT);
        }
    },
    LT("<", 0, true, (l, r) -> l < r ? 1.0 : 0.0, -1) {
        @Override
        public void emit(MethodVisitor mv) {
            MathNodeEmitter.emitCompare(mv, Opcodes.DCMPG, Opcodes.IFLT);
        }
    },
    GTE(">=", 0, true, (l, r) -> l >= r ? 1.0 : 0.0, -1) {
        @Override
        public void emit(MethodVisitor mv) {
            MathNodeEmitter.emitCompare(mv, Opcodes.DCMPL, Opcodes.IFGE);
        }
    },
    LTE("<=", 0, true, (l, r) -> l <= r ? 1.0 : 0.0, -1) {
        @Override
        public void emit(MethodVisitor mv) {
            MathNodeEmitter.emitCompare(mv, Opcodes.DCMPG, Opcodes.IFLE);
        }
    },

    AND("&&", -1, true, (l, r) -> (l != 0.0 && r != 0.0) ? 1.0 : 0.0, -1) {
        @Override
        public void emit(MethodVisitor mv) {
            throw new UnsupportedOperationException("AND is emitted via MathNodeEmitter");
        }
    },
    OR("||", -2, true, (l, r) -> (l != 0.0 || r != 0.0) ? 1.0 : 0.0, -1) {
        @Override
        public void emit(MethodVisitor mv) {
            throw new UnsupportedOperationException("OR is emitted via MathNodeEmitter");
        }
    };

    public enum Category {
        ARITHMETIC, COMPARISON, BOOLEAN
    }

    private final String symbol;
    private final int precedence;
    private final boolean leftAssociative;
    private final DoubleBinaryOperator evaluator;
    private final int opcode;

    Operator(String symbol, int precedence, boolean leftAssociative, DoubleBinaryOperator evaluator, int opcode) {
        this.symbol = symbol;
        this.precedence = precedence;
        this.leftAssociative = leftAssociative;
        this.evaluator = evaluator;
        this.opcode = opcode;
    }

    public Category category() {
        if (precedence > 0) return Category.ARITHMETIC;
        if (precedence == 0) return Category.COMPARISON;
        return Category.BOOLEAN;
    }

    public boolean isArithmetic() {
        return precedence > 0;
    }

    public static boolean isArithmeticSymbolChar(char c) {
        return c == '+' || c == '-' || c == '*' || c == '/' || c == '^' || c == '%';
    }

    public static Operator fromSymbol(String s) {
        if (s == null) return null;
        return switch (s) {
            case "+" -> ADD;
            case "-" -> SUBTRACT;
            case "*" -> MULTIPLY;
            case "/" -> DIVIDE;
            case "%" -> MODULO;
            case "^" -> POWER;
            case "==" -> EQ;
            case "!=" -> NEQ;
            case ">" -> GT;
            case "<" -> LT;
            case ">=" -> GTE;
            case "<=" -> LTE;
            case "&&" -> AND;
            case "||" -> OR;
            default -> null;
        };
    }

    public static Operator fromSymbol(char c) {
        return switch (c) {
            case '+' -> ADD;
            case '-' -> SUBTRACT;
            case '*' -> MULTIPLY;
            case '/' -> DIVIDE;
            case '%' -> MODULO;
            case '^' -> POWER;
            case '>' -> GT;
            case '<' -> LT;
            default -> null;
        };
    }

    public String getSymbol() {
        return symbol;
    }

    public int getPrecedence() {
        return precedence;
    }

    public boolean isLeftAssociative() {
        return leftAssociative;
    }

    public double apply(double l, double r) {
        return evaluator.applyAsDouble(l, r);
    }

    public void emit(MethodVisitor mv) {
        mv.visitInsn(opcode);
    }
}
