package com.aether.math;

import org.objectweb.asm.MethodVisitor;

/**
 * Strategy interface for pushing a variable's {@code double} value onto the JVM operand stack.
 */
@FunctionalInterface
public interface VariableEmitter {
    void emit(MathNode.VariableNode var, MethodVisitor mv);
}
