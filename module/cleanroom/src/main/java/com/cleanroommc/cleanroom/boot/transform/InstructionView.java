/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.transform;

import org.jspecify.annotations.Nullable;

import java.util.Objects;

/**
 * Backend-neutral view of a single JVM bytecode instruction.
 * <p>
 * During streaming transformation this instance may be a reusable flyweight cursor invalidated when the callback
 * returns. Call {@link #snapshot()} to retain an immutable copy across instructions.
 */
public interface InstructionView {

    Op op();

    default int opcode() {
        return op().bytecode();
    }

    default boolean isInvoke() {
        return op().isInvoke();
    }

    default boolean isField() {
        return op().isField();
    }

    default boolean isConstant() {
        return op().isConstant();
    }

    default boolean isLoad() {
        return op().isLoad();
    }

    default boolean isStore() {
        return op().isStore();
    }

    default boolean isVar() {
        return isLoad() || isStore() || op() == Op.IINC || op() == Op.RET;
    }

    default boolean isType() {
        Op op = op();
        return op == Op.NEW
                || op == Op.ANEWARRAY
                || op == Op.CHECKCAST
                || op == Op.INSTANCEOF
                || op == Op.MULTIANEWARRAY;
    }

    default boolean isBranch() {
        return op().isBranch();
    }

    default boolean isReturn() {
        return op().isReturn();
    }

    default boolean isIntOperand() {
        Op op = op();
        return op == Op.BIPUSH || op == Op.SIPUSH || op == Op.NEWARRAY;
    }

    default boolean isInvokeDynamic() {
        return op() == Op.INVOKEDYNAMIC;
    }

    @Nullable
    String owner();

    @Nullable
    String memberName();

    @Nullable
    String memberDescriptor();

    boolean isInterfaceCall();

    @Nullable
    Object constantValue();

    default boolean hasConstantValue(@Nullable Object expected) {
        return Objects.equals(constantValue(), expected);
    }

    default boolean hasIntValue(int expected) {
        return isIntConstantValue() && intValue() == expected;
    }

    default boolean isIntConstantValue() {
        Op op = op();
        if (op.isIntConstant()) {
            return true;
        }
        if (op == Op.LDC || op == Op.LDC_W) {
            return constantValue() instanceof Integer;
        }
        return false;
    }

    int intValue();

    default @Nullable String stringValue() {
        return constantValue() instanceof String s ? s : null;
    }

    default @Nullable String classConstant() {
        return constantValue() instanceof Descriptor.ClassConstant cc ? cc.internalName() : null;
    }

    int varSlot();

    int increment();

    @Nullable
    String typeName();

    @Nullable
    LabelRef branchTarget();

    /**
     * Returns an immutable copy valid outside the current streaming callback.
     */
    InstructionView snapshot();

    /**
     * Immutable captured instruction value.
     */
    record Snapshot(Op op,
            @Nullable String owner,
            @Nullable String memberName,
            @Nullable String memberDescriptor,
            boolean isInterfaceCall,
            @Nullable Object constantValue,
            int intValue,
            int varSlot,
            int increment,
            @Nullable String typeName,
            @Nullable LabelRef branchTarget) implements InstructionView {

        @Override
        public InstructionView snapshot() {
            return this;
        }

    }

}
