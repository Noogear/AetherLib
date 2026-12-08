package com.aether.math;

import java.lang.classfile.CodeBuilder;
import java.lang.classfile.Label;
import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.DynamicConstantDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodHandle;
import java.util.List;

import static java.lang.constant.ConstantDescs.CD_MethodHandle;
import static java.lang.constant.ConstantDescs.CD_double;

/**
 * Unified {@link MathNode} to JVM bytecode emitter with integer-power expansion, short-circuit
 * logic, IEEE-754 NaN-safe comparisons, bounded {@code sum(i, a, b, expr)} loops, constant-pool
 * {@link MethodHandle} binding for custom functions, and {@code {var:-default}} NaN fallback.
 */
public final class MathNodeEmitter {
    static final long MAX_SUM_ITERATIONS = 10_000L;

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
        emit(node, mv, varEmitter, false, null, new int[16]);
    }

    public static void emit(MathNode node, CodeBuilder mv, VariableEmitter varEmitter, boolean safeMath) {
        emit(node, mv, varEmitter, safeMath, null, new int[16]);
    }

    static void emit(MathNode node, CodeBuilder mv, VariableEmitter varEmitter, boolean safeMath,
                     List<MethodHandle> boundHandles) {
        emit(node, mv, varEmitter, safeMath, boundHandles, new int[16]);
    }

    private static void emit(MathNode node, CodeBuilder mv, VariableEmitter varEmitter, boolean safeMath,
                             List<MethodHandle> boundHandles, int[] loopSlots) {
        switch (node) {
            case MathNode.LiteralNode lit -> mv.loadConstant(lit.value());

            case MathNode.VariableNode v -> {
                if (v.index() <= MathNode.LOOP_VAR_INDEX_BASE) {
                    int depth = MathNode.LOOP_VAR_INDEX_BASE - v.index();
                    mv.lload(loopSlots[depth]);
                    mv.l2d();
                } else {
                    varEmitter.emit(v, mv);
                }
            }

            case MathNode.UnaryNode u -> {
                emit(u.operand(), mv, varEmitter, safeMath, boundHandles, loopSlots);
                if (u.isNegation()) mv.dneg();
            }

            case MathNode.BinaryNode b -> emitBinary(b, mv, varEmitter, safeMath, boundHandles, loopSlots);

            case MathNode.FunctionNode f -> {
                for (MathNode arg : f.arguments()) emit(arg, mv, varEmitter, safeMath, boundHandles, loopSlots);
                if (safeMath && f.function() == MathFunction.SQRT) {
                    mv.invokestatic(MathFunction.CD_FUNCTION, "safeSqrt", MethodTypeDesc.of(CD_double, CD_double));
                } else {
                    f.function().emit(mv, f.arguments().size());
                }
            }

            case MathNode.TernaryNode t -> {
                Label falseLabel = mv.newLabel();
                Label endLabel = mv.newLabel();
                emit(t.condition(), mv, varEmitter, safeMath, boundHandles, loopSlots);
                mv.dconst_0();
                mv.dcmpl();
                mv.ifeq(falseLabel);
                emit(t.trueExpr(), mv, varEmitter, safeMath, boundHandles, loopSlots);
                mv.goto_(endLabel);
                mv.labelBinding(falseLabel);
                emit(t.falseExpr(), mv, varEmitter, safeMath, boundHandles, loopSlots);
                mv.labelBinding(endLabel);
            }

            case MathNode.CustomFunctionNode cf -> emitCustomFunction(cf, mv, varEmitter, safeMath, boundHandles, loopSlots);

            case MathNode.SumNode s -> emitSum(s, mv, varEmitter, safeMath, boundHandles, loopSlots);
        }
    }

    private static void emitCustomFunction(MathNode.CustomFunctionNode cf, CodeBuilder mv,
                                           VariableEmitter varEmitter, boolean safeMath,
                                           List<MethodHandle> boundHandles, int[] loopSlots) {
        int argCount = cf.arguments().size();
        MathFunction.RegisteredFunction reg = boundHandles != null ? MathFunction.lookupCustom(cf.name()) : null;
        if (reg != null && reg.handle() != null) {
            int handleIdx = boundHandles.size();
            boundHandles.add(reg.handle());
            DynamicConstantDesc<MethodHandle> condy = DynamicConstantDesc.ofNamed(
                    ConstantDescs.BSM_CLASS_DATA_AT, "_", CD_MethodHandle, handleIdx);
            mv.ldc(condy);
            if (reg.directPrimitiveArgs()) {
                for (MathNode arg : cf.arguments()) {
                    emit(arg, mv, varEmitter, safeMath, boundHandles, loopSlots);
                }
                ClassDesc[] paramDescs = new ClassDesc[argCount];
                java.util.Arrays.fill(paramDescs, CD_double);
                mv.invokevirtual(CD_MethodHandle, "invokeExact", MethodTypeDesc.of(CD_double, paramDescs));
            } else {
                mv.loadConstant(argCount);
                mv.newarray(TypeKind.DOUBLE);
                for (int i = 0; i < argCount; i++) {
                    mv.dup();
                    mv.loadConstant(i);
                    emit(cf.arguments().get(i), mv, varEmitter, safeMath, boundHandles, loopSlots);
                    mv.dastore();
                }
                mv.invokevirtual(CD_MethodHandle, "invokeExact", MethodTypeDesc.of(CD_double, CD_double.arrayType()));
            }
            return;
        }
        mv.loadConstant(cf.name());
        if (argCount <= 3) {
            for (MathNode arg : cf.arguments()) emit(arg, mv, varEmitter, safeMath, boundHandles, loopSlots);
        } else {
            mv.loadConstant(argCount);
            mv.newarray(TypeKind.DOUBLE);
            for (int i = 0; i < argCount; i++) {
                mv.dup();
                mv.loadConstant(i);
                emit(cf.arguments().get(i), mv, varEmitter, safeMath, boundHandles, loopSlots);
                mv.dastore();
            }
        }
        MathFunction.emitCustom(mv, argCount);
    }

    private static void emitSum(MathNode.SumNode s, CodeBuilder mv, VariableEmitter varEmitter,
                                boolean safeMath, List<MethodHandle> boundHandles, int[] loopSlots) {
        if (s.depth() >= loopSlots.length) {
            throw new IllegalArgumentException("Excessive sum() nesting depth: " + s.depth());
        }
        int idxSlot = mv.allocateLocal(TypeKind.LONG);
        int endSlot = mv.allocateLocal(TypeKind.LONG);
        int accSlot = mv.allocateLocal(TypeKind.DOUBLE);

        emit(s.startExpr(), mv, varEmitter, safeMath, boundHandles, loopSlots);
        mv.d2l();
        mv.lstore(idxSlot);

        emit(s.endExpr(), mv, varEmitter, safeMath, boundHandles, loopSlots);
        mv.d2l();
        // Overflow-safe iteration cap: end = Math.min(end, saturatedAdd(start, MAX_SUM_ITERATIONS - 1))
        Label noOverflow = mv.newLabel();
        Label boundDone = mv.newLabel();
        mv.lload(idxSlot);
        mv.loadConstant(Long.MAX_VALUE - (MAX_SUM_ITERATIONS - 1L));
        mv.lcmp();
        mv.ifle(noOverflow);
        mv.goto_(boundDone);
        mv.labelBinding(noOverflow);
        mv.lload(idxSlot);
        mv.loadConstant(MAX_SUM_ITERATIONS - 1L);
        mv.ladd();
        mv.invokestatic(MathFunction.CD_Math, "min", MethodTypeDesc.of(ConstantDescs.CD_long, ConstantDescs.CD_long, ConstantDescs.CD_long));
        mv.labelBinding(boundDone);
        mv.lstore(endSlot);

        mv.dconst_0();
        mv.dstore(accSlot);

        int prevSlot = loopSlots[s.depth()];
        loopSlots[s.depth()] = idxSlot;

        Label loopStart = mv.newLabel();
        Label loopExit = mv.newLabel();
        mv.labelBinding(loopStart);
        mv.lload(idxSlot);
        mv.lload(endSlot);
        mv.lcmp();
        mv.ifgt(loopExit);

        mv.dload(accSlot);
        emit(s.body(), mv, varEmitter, safeMath, boundHandles, loopSlots);
        mv.dadd();
        mv.dstore(accSlot);

        mv.lload(idxSlot);
        mv.lload(endSlot);
        mv.lcmp();
        mv.ifeq(loopExit);
        mv.lload(idxSlot);
        mv.lconst_1();
        mv.ladd();
        mv.lstore(idxSlot);
        mv.goto_(loopStart);

        mv.labelBinding(loopExit);
        loopSlots[s.depth()] = prevSlot;
        mv.dload(accSlot);
    }

    private static void emitBinary(MathNode.BinaryNode b, CodeBuilder mv, VariableEmitter varEmitter,
                                   boolean safeMath, List<MethodHandle> boundHandles, int[] loopSlots) {
        if (b.op() == Operator.POWER && b.right() instanceof MathNode.LiteralNode(double value)) {
            if (value == 2.0) {
                emit(b.left(), mv, varEmitter, safeMath, boundHandles, loopSlots);
                mv.dup2();
                mv.dmul();
                return;
            } else if (value == 3.0) {
                emit(b.left(), mv, varEmitter, safeMath, boundHandles, loopSlots);
                mv.dup2();
                mv.dup2();
                mv.dmul();
                mv.dmul();
                return;
            } else if (value == 4.0) {
                emit(b.left(), mv, varEmitter, safeMath, boundHandles, loopSlots);
                mv.dup2();
                mv.dmul();
                mv.dup2();
                mv.dmul();
                return;
            } else if (value == -1.0) {
                mv.dconst_1();
                emit(b.left(), mv, varEmitter, safeMath, boundHandles, loopSlots);
                mv.ddiv();
                return;
            } else if (value == 0.5) {
                emit(b.left(), mv, varEmitter, safeMath, boundHandles, loopSlots);
                mv.invokestatic(MathFunction.CD_Math, "sqrt",
                        MethodTypeDesc.of(ConstantDescs.CD_double, ConstantDescs.CD_double));
                return;
            } else if (Double.isFinite(value) && value == Math.rint(value) && value >= -16.0 && value <= 16.0 && value != 0.0) {
                int intExp = (int) value;
                emit(b.left(), mv, varEmitter, safeMath, boundHandles, loopSlots);
                int baseSlot = mv.allocateLocal(TypeKind.DOUBLE);
                mv.dstore(baseSlot);
                int exp = Math.abs(intExp);
                int accSlot = -1;
                while (exp > 0) {
                    if ((exp & 1) != 0) {
                        if (accSlot < 0) {
                            accSlot = mv.allocateLocal(TypeKind.DOUBLE);
                            mv.dload(baseSlot);
                            mv.dstore(accSlot);
                        } else {
                            mv.dload(accSlot);
                            mv.dload(baseSlot);
                            mv.dmul();
                            mv.dstore(accSlot);
                        }
                    }
                    exp >>>= 1;
                    if (exp > 0) {
                        mv.dload(baseSlot);
                        mv.dup2();
                        mv.dmul();
                        mv.dstore(baseSlot);
                    }
                }
                if (intExp < 0) {
                    mv.dconst_1();
                    mv.dload(accSlot);
                    mv.ddiv();
                } else {
                    mv.dload(accSlot);
                }
                return;
            }
        }

        if (b.op() == Operator.AND) {
            Label falseLabel = mv.newLabel();
            Label endLabel = mv.newLabel();
            emit(b.left(), mv, varEmitter, safeMath, boundHandles, loopSlots);
            mv.dconst_0();
            mv.dcmpl();
            mv.ifeq(falseLabel);
            emit(b.right(), mv, varEmitter, safeMath, boundHandles, loopSlots);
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
            emit(b.left(), mv, varEmitter, safeMath, boundHandles, loopSlots);
            mv.dconst_0();
            mv.dcmpl();
            mv.ifne(trueLabel);
            emit(b.right(), mv, varEmitter, safeMath, boundHandles, loopSlots);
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

        emit(b.left(), mv, varEmitter, safeMath, boundHandles, loopSlots);
        emit(b.right(), mv, varEmitter, safeMath, boundHandles, loopSlots);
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
