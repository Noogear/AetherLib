package com.aether.math;

import java.lang.classfile.CodeBuilder;

/**
 * Strategy interface for pushing a variable's {@code double} value onto the JVM operand stack.
 */
@FunctionalInterface
public interface VariableEmitter {
    void emit(MathNode.VariableNode var, CodeBuilder mv);
}
