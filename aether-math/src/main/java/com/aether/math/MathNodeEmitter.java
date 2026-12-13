package com.aether.math;

import java.lang.classfile.CodeBuilder;
import java.lang.classfile.Label;
import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.lang.constant.MethodTypeDesc;

import static java.lang.constant.ConstantDescs.CD_double;

/**
 * {@link MathNode} to JVM bytecode emitter with integer-power expansion, short-circuit logic,
 * IEEE-754 NaN-safe comparisons, and {@code {var:-default}} NaN fallback.
 */
public final class MathNodeEmitter {

    private MathNodeEmitter() {}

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
                mv.dconst_0().dcmpl().ifeq(falseLabel);
                emit(t.trueExpr(), mv, varEmitter, safeMath);
                mv.goto_(endLabel).labelBinding(falseLabel);
                emit(t.falseExpr(), mv, varEmitter, safeMath);
                mv.labelBinding(endLabel);
            }
        }
    }

    private static void emitBinary(MathNode.BinaryNode b, CodeBuilder mv, VariableEmitter varEmitter, boolean safeMath) {
        if (b.op() == Operator.POWER && b.right() instanceof MathNode.LiteralNode(double value)) {
            if (value == 2.0) { emit(b.left(), mv, varEmitter, safeMath); mv.dup2().dmul(); return; }
            if (value == 3.0) { emit(b.left(), mv, varEmitter, safeMath); mv.dup2().dup2().dmul().dmul(); return; }
            if (value == 4.0) { emit(b.left(), mv, varEmitter, safeMath); mv.dup2().dmul().dup2().dmul(); return; }
            if (value == -1.0) {
                mv.dconst_1();
                emit(b.left(), mv, varEmitter, safeMath);
                if (safeMath) {
                    mv.invokestatic(MathFunction.CD_FUNCTION, "safeDiv", MethodTypeDesc.of(CD_double, CD_double, CD_double));
                } else {
                    mv.ddiv();
                }
                return;
            }
            if (value == 0.5) {
                emit(b.left(), mv, varEmitter, safeMath);
                if (safeMath) {
                    mv.invokestatic(MathFunction.CD_FUNCTION, "safeSqrt", MethodTypeDesc.of(CD_double, CD_double));
                } else {
                    mv.invokestatic(MathFunction.CD_Math, "sqrt", MethodTypeDesc.of(CD_double, CD_double));
                }
                return;
            }
            if (Double.isFinite(value) && value == Math.rint(value) && value >= -16.0 && value <= 16.0 && value != 0.0) {
                int intExp = (int) value;
                emit(b.left(), mv, varEmitter, safeMath);
                int baseSlot = mv.allocateLocal(TypeKind.DOUBLE);
                mv.dstore(baseSlot);
                int exp = Math.abs(intExp);
                int accSlot = -1;
                while (exp > 0) {
                    if ((exp & 1) != 0) {
                        if (accSlot < 0) {
                            accSlot = mv.allocateLocal(TypeKind.DOUBLE);
                            mv.dload(baseSlot).dstore(accSlot);
                        } else {
                            mv.dload(accSlot).dload(baseSlot).dmul().dstore(accSlot);
                        }
                    }
                    exp >>>= 1;
                    if (exp > 0) mv.dload(baseSlot).dup2().dmul().dstore(baseSlot);
                }
                if (intExp < 0) {
                    mv.dconst_1().dload(accSlot);
                    if (safeMath) {
                        mv.invokestatic(MathFunction.CD_FUNCTION, "safeDiv", MethodTypeDesc.of(CD_double, CD_double, CD_double));
                    } else {
                        mv.ddiv();
                    }
                } else {
                    mv.dload(accSlot);
                }
                return;
            }
        }
        if (b.op() == Operator.AND || b.op() == Operator.OR) {
            boolean isAnd = b.op() == Operator.AND;
            Label shortLabel = mv.newLabel();
            Label endLabel = mv.newLabel();
            emit(b.left(), mv, varEmitter, safeMath);
            mv.dconst_0().dcmpl();
            if (isAnd) mv.ifeq(shortLabel); else mv.ifne(shortLabel);
            emit(b.right(), mv, varEmitter, safeMath);
            mv.dconst_0().dcmpl();
            if (isAnd) mv.ifeq(shortLabel); else mv.ifne(shortLabel);
            if (isAnd) mv.dconst_1(); else mv.dconst_0();
            mv.goto_(endLabel).labelBinding(shortLabel);
            if (isAnd) mv.dconst_0(); else mv.dconst_1();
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
        mv.dconst_1().goto_(endLabel).labelBinding(falseLabel).dconst_0().labelBinding(endLabel);
    }
}
