/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.transform.internal;

import com.cleanroommc.cleanroom.boot.transform.InstructionView;
import com.cleanroommc.cleanroom.boot.transform.LabelRef;
import com.cleanroommc.cleanroom.boot.transform.Op;

import org.jspecify.annotations.Nullable;

/**
 * An {@link InstructionView} that a walk over a method's code refills for each instruction.
 */
public abstract class InsnCursor implements InstructionView {

    protected Op op = Op.NOP;
    protected @Nullable String owner;
    protected @Nullable String memberName;
    protected @Nullable String memberDescriptor;
    protected boolean isInterfaceCall;
    protected @Nullable Object constantValue;
    protected int intValue;
    protected int varSlot;
    protected int increment;
    protected @Nullable String typeName;
    protected @Nullable LabelRef branchTarget;

    @Override
    public Op op() {
        return op;
    }

    @Override
    public @Nullable String owner() {
        return owner;
    }

    @Override
    public @Nullable String memberName() {
        return memberName;
    }

    @Override
    public @Nullable String memberDescriptor() {
        return memberDescriptor;
    }

    @Override
    public boolean isInterfaceCall() {
        return isInterfaceCall;
    }

    @Override
    public @Nullable Object constantValue() {
        return constantValue;
    }

    @Override
    public int intValue() {
        return intValue;
    }

    @Override
    public int varSlot() {
        return varSlot;
    }

    @Override
    public int increment() {
        return increment;
    }

    @Override
    public @Nullable String typeName() {
        return typeName;
    }

    @Override
    public @Nullable LabelRef branchTarget() {
        return branchTarget;
    }

    @Override
    public InstructionView snapshot() {
        return new Snapshot(op, owner, memberName, memberDescriptor, isInterfaceCall, constantValue, intValue, varSlot,
                increment, typeName, branchTarget);
    }

    /**
     * Forgets every operand of the previous instruction.
     */
    protected void clear() {
        owner = null;
        memberName = null;
        memberDescriptor = null;
        isInterfaceCall = false;
        constantValue = null;
        intValue = 0;
        varSlot = -1;
        increment = 0;
        typeName = null;
        branchTarget = null;
    }

}
