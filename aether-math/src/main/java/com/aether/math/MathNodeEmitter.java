package com.aether.math;

import java.lang.classfile.CodeBuilder;
import java.lang.classfile.Label;
import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.lang.constant.MethodTypeDesc;

import static java.lang.constant.ConstantDescs.CD_double;

/**
 * Unified {@link MathNode} to JVM bytecode emitter with integer-power expansion, short-circuit
 * logic, IEEE-754 NaN-safe comparisons, and {@code {var:-default}} NaN fallback.
 */
public final class MathNodeEmitter {

    private MathNodeEmitter() {
    }

    public static VariableEmitter slotBased(int[] varSlots) {
        return slotBased(varSlots, 1);
    }

    public static VariableEmitter slotBased(int[] varSlots, int arrayLocalSlot) {
        return (var, mv) -> {
            int slot = varSlots[var.index()];
            if (slot >= 0) {
                mv.dload(slot);
            } else {
                mv.aload(arrayLocalSlot);
                mv.loadConstant(var.index());
                mv.daload();
            }
            if (var.hasDefault()) {
                Label ok = mv.newLabel();
                mv.dup2();
                mv.dup2();
                mv.dcmpl();
                mv.ifeq(ok);
                mv.pop2();
                mv.loadConstant(var.defaultVal());
                mv.labelBinding(ok);
            }
        };
    }

    public static void emit(MathNode node, CodeBuilder mv, VariableEmitter varEmitter) {
        emit(node, mv, varEmitter, false);
    }

    public static void emit(MathNode node, CodeBuilder mv, VariableEmitter varEmitter, boolean safeMath) {
        switch (node) {
            case MathNode.LiteralNode lit -> mv.loadConstant(lit.value());

            case MathNode.VariableNode v -> varEmitter.emit(v, mv);

            case MathNode.UnaryNode u -> {
                emit(u.operand(), mv, varEmitter, safeMath);
                if (u.isNegation()) mv.dneg();
            }

            case MathNode.BinaryNode b -> emitBinary(b, mv, varEmitter, safeMath);

            case MathNode.FunctionNode f -> {
                for (MathNode arg : f.arguments()) emit(arg, mv, varEmitter, safeMath);
                if (safeMath && f.function() == MathFunction.SQRT) {
                    mv.invokestatic(MathFunction.CD_FUNCTION, "safeSqrt", MethodTypeDesc.of(CD_double, CD_double));
                } else {
                    f.function().emit(mv, f.arguments().size());
                }
            }

            case MathNode.TernaryNode t -> {
                Label falseLabel = mv.newLabel();
                Label endLabel = mv.newLabel();
                emit(t.condition(), mv, varEmitter, safeMath);
                mv.dconst_0();
                mv.dcmpl();
                mv.ifeq(falseLabel);
                emit(t.trueExpr(), mv, varEmitter, safeMath);
                mv.goto_(endLabel);
                mv.labelBinding(falseLabel);
                emit(t.falseExpr(), mv, varEmitter, safeMath);
                mv.labelBinding(endLabel);
            }

            case MathNode.CustomFunctionNode cf -> {
                mv.loadConstant(cf.name());
                int argCount = cf.arguments().size();
                if (argCount <= 3) {
                    for (MathNode arg : cf.arguments()) emit(arg, mv, varEmitter, safeMath);
                } else {
                    mv.loadConstant(argCount);
                    mv.newarray(TypeKind.DOUBLE);
                    for (int i = 0; i < argCount; i++) {
                        mv.dup();
                        mv.loadConstant(i);
                        emit(cf.arguments().get(i), mv, varEmitter, safeMath);
                        mv.dastore();
                    }
                }
                MathFunction.emitCustom(mv, argCount);
            }
        }
    }

    private static void emitBinary(MathNode.BinaryNode b, CodeBuilder mv, VariableEmitter varEmitter, boolean safeMath) {
        if (b.op() == Operator.POWER && b.right() instanceof MathNode.LiteralNode(double value)) {
            if (value == 2.0) {
                emit(b.left(), mv, varEmitter, safeMath);
                mv.dup2();
                mv.dmul();
                return;
            } else if (value == 3.0) {
                emit(b.left(), mv, varEmitter, safeMath);
                mv.dup2();
                mv.dup2();
                mv.dmul();
                mv.dmul();
                return;
            } else if (value == 4.0) {
                emit(b.left(), mv, varEmitter, safeMath);
                mv.dup2();
                mv.dmul();
                mv.dup2();
                mv.dmul();
                return;
            }
        }

        if (b.op() == Operator.AND) {
            Label falseLabel = mv.newLabel();
            Label endLabel = mv.newLabel();
            emit(b.left(), mv, varEmitter, safeMath);
            mv.dconst_0();
            mv.dcmpl();
            mv.ifeq(falseLabel);
            emit(b.right(), mv, varEmitter, safeMath);
            mv.dconst_0();
            mv.dcmpl();
            mv.ifeq(falseLabel);
            mv.dconst_1();
            mv.goto_(endLabel);
            mv.labelBinding(falseLabel);
            mv.dconst_0();
            mv.labelBinding(endLabel);
            return;
        }

        if (b.op() == Operator.OR) {
            Label trueLabel = mv.newLabel();
            Label endLabel = mv.newLabel();
            emit(b.left(), mv, varEmitter, safeMath);
            mv.dconst_0();
            mv.dcmpl();
            mv.ifne(trueLabel);
            emit(b.right(), mv, varEmitter, safeMath);
            mv.dconst_0();
            mv.dcmpl();
            mv.ifne(trueLabel);
            mv.dconst_0();
            mv.goto_(endLabel);
            mv.labelBinding(trueLabel);
            mv.dconst_1();
            mv.labelBinding(endLabel);
            return;
        }

        emit(b.left(), mv, varEmitter, safeMath);
        emit(b.right(), mv, varEmitter, safeMath);
        if (safeMath && b.op() == Operator.DIVIDE) {
            mv.invokestatic(MathFunction.CD_FUNCTION, "safeDiv", MethodTypeDesc.of(CD_double, CD_double, CD_double));
        } else if (safeMath && b.op() == Operator.MODULO) {
            mv.invokestatic(MathFunction.CD_FUNCTION, "safeMod", MethodTypeDesc.of(CD_double, CD_double, CD_double));
        } else {
            b.op().emit(mv);
        }
    }

    static void emitCompare(CodeBuilder mv, Opcode cmpOpcode, Opcode falseJumpOpcode) {
        mv.with(java.lang.classfile.instruction.OperatorInstruction.of(cmpOpcode));
        Label falseLabel = mv.newLabel();
        Label endLabel = mv.newLabel();
        mv.branch(falseJumpOpcode, falseLabel);
        mv.dconst_1();
        mv.goto_(endLabel);
        mv.labelBinding(falseLabel);
        mv.dconst_0();
        mv.labelBinding(endLabel);
    }
}
