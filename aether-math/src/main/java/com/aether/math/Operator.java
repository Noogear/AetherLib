package com.aether.math;

import java.lang.classfile.CodeBuilder;
import java.lang.classfile.Opcode;
import java.lang.constant.MethodTypeDesc;

import static java.lang.constant.ConstantDescs.CD_double;
import static com.aether.math.MathFunction.CD_Math;

import java.util.function.DoubleBinaryOperator;

/**
 * Binary operators with precedence, associativity, constant-folding evaluation, and JVM bytecode emission.
 */
public enum Operator {

    ADD("+", 1, true, Double::sum, CodeBuilder::dadd),
    SUBTRACT("-", 1, true, (l, r) -> l - r, CodeBuilder::dsub),
    MULTIPLY("*", 2, true, (l, r) -> l * r, CodeBuilder::dmul),
    DIVIDE("/", 2, true, (l, r) -> l / r, CodeBuilder::ddiv),
    MODULO("%", 2, true, (l, r) -> l % r, CodeBuilder::drem),
    POWER("^", 3, false, Math::pow, null) {
        @Override
        public void emit(CodeBuilder mv) {
            mv.invokestatic(CD_Math, "pow", MethodTypeDesc.of(CD_double, CD_double, CD_double));
        }
    },

    EQ("==", 0, true, (l, r) -> l == r ? 1.0 : 0.0, null) {
        @Override
        public void emit(CodeBuilder mv) {
            MathNodeEmitter.emitCompare(mv, Opcode.DCMPL, Opcode.IFNE);
        }
    },
    NEQ("!=", 0, true, (l, r) -> l != r ? 1.0 : 0.0, null) {
        @Override
        public void emit(CodeBuilder mv) {
            MathNodeEmitter.emitCompare(mv, Opcode.DCMPL, Opcode.IFEQ);
        }
    },
    GT(">", 0, true, (l, r) -> l > r ? 1.0 : 0.0, null) {
        @Override
        public void emit(CodeBuilder mv) {
            MathNodeEmitter.emitCompare(mv, Opcode.DCMPL, Opcode.IFLE);
        }
    },
    LT("<", 0, true, (l, r) -> l < r ? 1.0 : 0.0, null) {
        @Override
        public void emit(CodeBuilder mv) {
            MathNodeEmitter.emitCompare(mv, Opcode.DCMPG, Opcode.IFGE);
        }
    },
    GTE(">=", 0, true, (l, r) -> l >= r ? 1.0 : 0.0, null) {
        @Override
        public void emit(CodeBuilder mv) {
            MathNodeEmitter.emitCompare(mv, Opcode.DCMPL, Opcode.IFLT);
        }
    },
    LTE("<=", 0, true, (l, r) -> l <= r ? 1.0 : 0.0, null) {
        @Override
        public void emit(CodeBuilder mv) {
            MathNodeEmitter.emitCompare(mv, Opcode.DCMPG, Opcode.IFGT);
        }
    },

    AND("&&", -1, true, (l, r) -> (l != 0.0 && r != 0.0) ? 1.0 : 0.0, null) {
        @Override
        public void emit(CodeBuilder mv) {
            throw new UnsupportedOperationException("AND is emitted via MathNodeEmitter");
        }
    },
    OR("||", -2, true, (l, r) -> (l != 0.0 || r != 0.0) ? 1.0 : 0.0, null) {
        @Override
        public void emit(CodeBuilder mv) {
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
    private final java.util.function.Consumer<CodeBuilder> instruction;

    Operator(String symbol, int precedence, boolean leftAssociative, DoubleBinaryOperator evaluator, java.util.function.Consumer<CodeBuilder> instruction) {
        this.symbol = symbol;
        this.precedence = precedence;
        this.leftAssociative = leftAssociative;
        this.evaluator = evaluator;
        this.instruction = instruction;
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

    public void emit(CodeBuilder mv) {
        instruction.accept(mv);
    }
}
