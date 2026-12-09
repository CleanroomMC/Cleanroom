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

/**
 * Backend-neutral representation of every standard JVM bytecode opcode (JVMS §6.5).
 */
public enum Op {

    NOP(1),
    ACONST_NULL(1),
    ICONST_M1(1),
    ICONST_0(1),
    ICONST_1(1),
    ICONST_2(1),
    ICONST_3(1),
    ICONST_4(1),
    ICONST_5(1),
    LCONST_0(1),
    LCONST_1(1),
    FCONST_0(1),
    FCONST_1(1),
    FCONST_2(1),
    DCONST_0(1),
    DCONST_1(1),
    BIPUSH(2),
    SIPUSH(3),
    LDC(2),
    LDC_W(3),
    LDC2_W(3),
    ILOAD(2),
    LLOAD(2),
    FLOAD(2),
    DLOAD(2),
    ALOAD(2),
    ILOAD_0(1),
    ILOAD_1(1),
    ILOAD_2(1),
    ILOAD_3(1),
    LLOAD_0(1),
    LLOAD_1(1),
    LLOAD_2(1),
    LLOAD_3(1),
    FLOAD_0(1),
    FLOAD_1(1),
    FLOAD_2(1),
    FLOAD_3(1),
    DLOAD_0(1),
    DLOAD_1(1),
    DLOAD_2(1),
    DLOAD_3(1),
    ALOAD_0(1),
    ALOAD_1(1),
    ALOAD_2(1),
    ALOAD_3(1),
    IALOAD(1),
    LALOAD(1),
    FALOAD(1),
    DALOAD(1),
    AALOAD(1),
    BALOAD(1),
    CALOAD(1),
    SALOAD(1),
    ISTORE(2),
    LSTORE(2),
    FSTORE(2),
    DSTORE(2),
    ASTORE(2),
    ISTORE_0(1),
    ISTORE_1(1),
    ISTORE_2(1),
    ISTORE_3(1),
    LSTORE_0(1),
    LSTORE_1(1),
    LSTORE_2(1),
    LSTORE_3(1),
    FSTORE_0(1),
    FSTORE_1(1),
    FSTORE_2(1),
    FSTORE_3(1),
    DSTORE_0(1),
    DSTORE_1(1),
    DSTORE_2(1),
    DSTORE_3(1),
    ASTORE_0(1),
    ASTORE_1(1),
    ASTORE_2(1),
    ASTORE_3(1),
    IASTORE(1),
    LASTORE(1),
    FASTORE(1),
    DASTORE(1),
    AASTORE(1),
    BASTORE(1),
    CASTORE(1),
    SASTORE(1),
    POP(1),
    POP2(1),
    DUP(1),
    DUP_X1(1),
    DUP_X2(1),
    DUP2(1),
    DUP2_X1(1),
    DUP2_X2(1),
    SWAP(1),
    IADD(1),
    LADD(1),
    FADD(1),
    DADD(1),
    ISUB(1),
    LSUB(1),
    FSUB(1),
    DSUB(1),
    IMUL(1),
    LMUL(1),
    FMUL(1),
    DMUL(1),
    IDIV(1),
    LDIV(1),
    FDIV(1),
    DDIV(1),
    IREM(1),
    LREM(1),
    FREM(1),
    DREM(1),
    INEG(1),
    LNEG(1),
    FNEG(1),
    DNEG(1),
    ISHL(1),
    LSHL(1),
    ISHR(1),
    LSHR(1),
    IUSHR(1),
    LUSHR(1),
    IAND(1),
    LAND(1),
    IOR(1),
    LOR(1),
    IXOR(1),
    LXOR(1),
    IINC(3),
    I2L(1),
    I2F(1),
    I2D(1),
    L2I(1),
    L2F(1),
    L2D(1),
    F2I(1),
    F2L(1),
    F2D(1),
    D2I(1),
    D2L(1),
    D2F(1),
    I2B(1),
    I2C(1),
    I2S(1),
    LCMP(1),
    FCMPL(1),
    FCMPG(1),
    DCMPL(1),
    DCMPG(1),
    IFEQ(3),
    IFNE(3),
    IFLT(3),
    IFGE(3),
    IFGT(3),
    IFLE(3),
    IF_ICMPEQ(3),
    IF_ICMPNE(3),
    IF_ICMPLT(3),
    IF_ICMPGE(3),
    IF_ICMPGT(3),
    IF_ICMPLE(3),
    IF_ACMPEQ(3),
    IF_ACMPNE(3),
    GOTO(3),
    JSR(3),
    RET(2),
    TABLESWITCH(-1),
    LOOKUPSWITCH(-1),
    IRETURN(1),
    LRETURN(1),
    FRETURN(1),
    DRETURN(1),
    ARETURN(1),
    RETURN(1),
    GETSTATIC(3),
    PUTSTATIC(3),
    GETFIELD(3),
    PUTFIELD(3),
    INVOKEVIRTUAL(3),
    INVOKESPECIAL(3),
    INVOKESTATIC(3),
    INVOKEINTERFACE(5),
    INVOKEDYNAMIC(5),
    NEW(3),
    NEWARRAY(2),
    ANEWARRAY(3),
    ARRAYLENGTH(1),
    ATHROW(1),
    CHECKCAST(3),
    INSTANCEOF(3),
    MONITORENTER(1),
    MONITOREXIT(1),
    WIDE(-1),
    MULTIANEWARRAY(4),
    IFNULL(3),
    IFNONNULL(3),
    GOTO_W(5),
    JSR_W(5);

    private static final Op[] BY_CODE = values();

    private final int bytecode;
    private final int size;

    // The constants are declared in opcode order without gaps
    Op(int size) {
        this.bytecode = ordinal();
        this.size = size;
    }

    /**
     * Returns the {@link Op} for an unsigned JVM opcode byte, or {@code null} if invalid/reserved.
     */
    public static @Nullable Op fromBytecode(int bytecode) {
        return bytecode >= 0 && bytecode < BY_CODE.length ? BY_CODE[bytecode] : null;
    }

    public int bytecode() {
        return bytecode;
    }

    /**
     * Total instruction byte width (opcode + operands), or {@code -1} for variable-length instructions
     * ({@code TABLESWITCH}, {@code LOOKUPSWITCH}, {@code WIDE}).
     */
    public int size() {
        return size;
    }

    /**
     * Operand byte width (excluding opcode), or {@code -1} for variable-length instructions.
     */
    public int operandWidth() {
        return size < 0 ? -1 : size - 1;
    }

    public boolean isSameWidthAs(Op other) {
        return size > 0 && size == other.size;
    }

    public boolean isReturn() {
        return between(IRETURN, RETURN);
    }

    public boolean isValueReturn() {
        return between(IRETURN, ARETURN);
    }

    public boolean isBranch() {
        return between(IFEQ, JSR) || between(IFNULL, JSR_W);
    }

    public boolean isConditionalBranch() {
        return between(IFEQ, IF_ACMPNE) || this == IFNULL || this == IFNONNULL;
    }

    public boolean isUnconditionalJump() {
        return this == GOTO || this == GOTO_W;
    }

    /**
     * Returns the negated conditional branch opcode, or {@code null} if this opcode is not a conditional branch.
     */
    public @Nullable Op invertBranch() {
        if (!isConditionalBranch()) {
            return null;
        }
        // The opposites differ in the lowest bit, counted from IFEQ (odd) and from IFNULL (even)
        return BY_CODE[bytecode >= IFNULL.bytecode ? bytecode ^ 1 : (bytecode + 1 ^ 1) - 1];
    }

    public boolean isInvoke() {
        return between(INVOKEVIRTUAL, INVOKEINTERFACE);
    }

    public boolean isField() {
        return between(GETSTATIC, PUTFIELD);
    }

    public boolean isFieldRead() {
        return this == GETSTATIC || this == GETFIELD;
    }

    public boolean isFieldWrite() {
        return this == PUTSTATIC || this == PUTFIELD;
    }

    public boolean isLoad() {
        return between(ILOAD, ALOAD_3);
    }

    public boolean isStore() {
        return between(ISTORE, ASTORE_3);
    }

    public boolean isArrayLoad() {
        return between(IALOAD, SALOAD);
    }

    public boolean isArrayStore() {
        return between(IASTORE, SASTORE);
    }

    public boolean isConstant() {
        return between(ACONST_NULL, LDC2_W);
    }

    public boolean isIntConstant() {
        return between(ICONST_M1, ICONST_5) || this == BIPUSH || this == SIPUSH;
    }

    public boolean isTypeCheck() {
        return this == CHECKCAST || this == INSTANCEOF;
    }

    public boolean isStackOp() {
        return between(POP, SWAP);
    }

    public boolean isArithmetic() {
        return between(IADD, LXOR);
    }

    public boolean isConversion() {
        return between(I2L, I2S);
    }

    public boolean isComparison() {
        return between(LCMP, DCMPG);
    }

    public boolean isMonitor() {
        return this == MONITORENTER || this == MONITOREXIT;
    }

    public boolean isThrow() {
        return this == ATHROW;
    }

    public boolean isSwitch() {
        return this == TABLESWITCH || this == LOOKUPSWITCH;
    }

    Op requireInverse() {
        Op inverse = invertBranch();
        if (inverse == null) {
            throw new IllegalArgumentException("Not a conditional branch: " + this);
        }
        return inverse;
    }

    private boolean between(Op first, Op last) {
        return bytecode >= first.bytecode && bytecode <= last.bytecode;
    }

}
