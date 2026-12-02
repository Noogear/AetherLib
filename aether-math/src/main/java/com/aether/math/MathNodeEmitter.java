package com.aether.math;

import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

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
                mv.visitVarInsn(Opcodes.DLOAD, slot);
            } else {
                mv.visitVarInsn(Opcodes.ALOAD, arrayLocalSlot);
                MathASMUtils.emitIntConst(mv, var.index());
                mv.visitInsn(Opcodes.DALOAD);
            }
            if (var.hasDefault()) {
                Label ok = new Label();
                mv.visitInsn(Opcodes.DUP2);
                mv.visitInsn(Opcodes.DUP2);
                mv.visitInsn(Opcodes.DCMPL);
                mv.visitJumpInsn(Opcodes.IFEQ, ok);
                mv.visitInsn(Opcodes.POP2);
                MathASMUtils.emitDoubleConst(mv, var.defaultVal());
                mv.visitLabel(ok);
            }
        };
    }

    public static void emit(MathNode node, MethodVisitor mv, VariableEmitter varEmitter) {
        emit(node, mv, varEmitter, false);
    }

    public static void emit(MathNode node, MethodVisitor mv, VariableEmitter varEmitter, boolean safeMath) {
        switch (node) {
            case MathNode.LiteralNode lit -> MathASMUtils.emitDoubleConst(mv, lit.value());

            case MathNode.VariableNode v -> varEmitter.emit(v, mv);

            case MathNode.UnaryNode u -> {
                emit(u.operand(), mv, varEmitter, safeMath);
                if (u.isNegation()) mv.visitInsn(Opcodes.DNEG);
            }

            case MathNode.BinaryNode b -> emitBinary(b, mv, varEmitter, safeMath);

            case MathNode.FunctionNode f -> {
                for (MathNode arg : f.arguments()) emit(arg, mv, varEmitter, safeMath);
                if (safeMath && f.function() == MathFunction.SQRT) {
                    mv.visitMethodInsn(Opcodes.INVOKESTATIC, MathFunction.INTERNAL_NAME, "safeSqrt", "(D)D", false);
                } else {
                    f.function().emit(mv, f.arguments().size());
                }
            }

            case MathNode.TernaryNode t -> {
                Label falseLabel = new Label();
                Label endLabel = new Label();
                emit(t.condition(), mv, varEmitter, safeMath);
                mv.visitInsn(Opcodes.DCONST_0);
                mv.visitInsn(Opcodes.DCMPL);
                mv.visitJumpInsn(Opcodes.IFEQ, falseLabel);
                emit(t.trueExpr(), mv, varEmitter, safeMath);
                mv.visitJumpInsn(Opcodes.GOTO, endLabel);
                mv.visitLabel(falseLabel);
                emit(t.falseExpr(), mv, varEmitter, safeMath);
                mv.visitLabel(endLabel);
            }

            case MathNode.CustomFunctionNode cf -> {
                mv.visitLdcInsn(cf.name());
                int argCount = cf.arguments().size();
                if (argCount <= 3) {
                    for (MathNode arg : cf.arguments()) emit(arg, mv, varEmitter, safeMath);
                } else {
                    MathASMUtils.emitIntConst(mv, argCount);
                    mv.visitIntInsn(Opcodes.NEWARRAY, Opcodes.T_DOUBLE);
                    for (int i = 0; i < argCount; i++) {
                        mv.visitInsn(Opcodes.DUP);
                        MathASMUtils.emitIntConst(mv, i);
                        emit(cf.arguments().get(i), mv, varEmitter, safeMath);
                        mv.visitInsn(Opcodes.DASTORE);
                    }
                }
                MathFunction.emitCustom(mv, argCount);
            }
        }
    }

    private static void emitBinary(MathNode.BinaryNode b, MethodVisitor mv, VariableEmitter varEmitter, boolean safeMath) {
        if (b.op() == Operator.POWER && b.right() instanceof MathNode.LiteralNode(double value)) {
            if (value == 2.0) {
                emit(b.left(), mv, varEmitter, safeMath);
                mv.visitInsn(Opcodes.DUP2);
                mv.visitInsn(Opcodes.DMUL);
                return;
            } else if (value == 3.0) {
                emit(b.left(), mv, varEmitter, safeMath);
                mv.visitInsn(Opcodes.DUP2);
                mv.visitInsn(Opcodes.DUP2);
                mv.visitInsn(Opcodes.DMUL);
                mv.visitInsn(Opcodes.DMUL);
                return;
            } else if (value == 4.0) {
                emit(b.left(), mv, varEmitter, safeMath);
                mv.visitInsn(Opcodes.DUP2);
                mv.visitInsn(Opcodes.DMUL);
                mv.visitInsn(Opcodes.DUP2);
                mv.visitInsn(Opcodes.DMUL);
                return;
            }
        }

        if (b.op() == Operator.AND) {
            Label falseLabel = new Label();
            Label endLabel = new Label();
            emit(b.left(), mv, varEmitter, safeMath);
            mv.visitInsn(Opcodes.DCONST_0);
            mv.visitInsn(Opcodes.DCMPL);
            mv.visitJumpInsn(Opcodes.IFEQ, falseLabel);
            emit(b.right(), mv, varEmitter, safeMath);
            mv.visitInsn(Opcodes.DCONST_0);
            mv.visitInsn(Opcodes.DCMPL);
            mv.visitJumpInsn(Opcodes.IFEQ, falseLabel);
            mv.visitInsn(Opcodes.DCONST_1);
            mv.visitJumpInsn(Opcodes.GOTO, endLabel);
            mv.visitLabel(falseLabel);
            mv.visitInsn(Opcodes.DCONST_0);
            mv.visitLabel(endLabel);
            return;
        }

        if (b.op() == Operator.OR) {
            Label trueLabel = new Label();
            Label endLabel = new Label();
            emit(b.left(), mv, varEmitter, safeMath);
            mv.visitInsn(Opcodes.DCONST_0);
            mv.visitInsn(Opcodes.DCMPL);
            mv.visitJumpInsn(Opcodes.IFNE, trueLabel);
            emit(b.right(), mv, varEmitter, safeMath);
            mv.visitInsn(Opcodes.DCONST_0);
            mv.visitInsn(Opcodes.DCMPL);
            mv.visitJumpInsn(Opcodes.IFNE, trueLabel);
            mv.visitInsn(Opcodes.DCONST_0);
            mv.visitJumpInsn(Opcodes.GOTO, endLabel);
            mv.visitLabel(trueLabel);
            mv.visitInsn(Opcodes.DCONST_1);
            mv.visitLabel(endLabel);
            return;
        }

        emit(b.left(), mv, varEmitter, safeMath);
        emit(b.right(), mv, varEmitter, safeMath);
        if (safeMath && b.op() == Operator.DIVIDE) {
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, MathFunction.INTERNAL_NAME, "safeDiv", "(DD)D", false);
        } else if (safeMath && b.op() == Operator.MODULO) {
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, MathFunction.INTERNAL_NAME, "safeMod", "(DD)D", false);
        } else {
            b.op().emit(mv);
        }
    }

    static void emitCompare(MethodVisitor mv, int cmpOpcode, int trueJumpOpcode) {
        mv.visitInsn(cmpOpcode);
        Label falseLabel = new Label();
        Label endLabel = new Label();
        mv.visitJumpInsn(MathASMUtils.invertJump(trueJumpOpcode), falseLabel);
        mv.visitInsn(Opcodes.DCONST_1);
        mv.visitJumpInsn(Opcodes.GOTO, endLabel);
        mv.visitLabel(falseLabel);
        mv.visitInsn(Opcodes.DCONST_0);
        mv.visitLabel(endLabel);
    }
}
