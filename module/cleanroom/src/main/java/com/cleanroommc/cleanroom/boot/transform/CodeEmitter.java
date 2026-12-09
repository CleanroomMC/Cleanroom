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

import java.lang.constant.ClassDesc;
import java.util.function.Consumer;

/**
 * Emits JVM instructions using names and descriptors.
 * <p>
 * Parameters are loaded by index, and the emitter works out their slots, so {@code long} and {@code double} need no
 * special care. Its API uses no {@code java.lang.constant}, {@code java.lang.classfile} or ASM types.
 */
public interface CodeEmitter {

    // Stack & miscellaneous
    default CodeEmitter nop() {
        return instruction(Op.NOP);
    }

    default CodeEmitter pop() {
        return instruction(Op.POP);
    }

    default CodeEmitter pop2() {
        return instruction(Op.POP2);
    }

    default CodeEmitter dup() {
        return instruction(Op.DUP);
    }

    default CodeEmitter dupX1() {
        return instruction(Op.DUP_X1);
    }

    default CodeEmitter dupX2() {
        return instruction(Op.DUP_X2);
    }

    default CodeEmitter dup2() {
        return instruction(Op.DUP2);
    }

    default CodeEmitter dup2X1() {
        return instruction(Op.DUP2_X1);
    }

    default CodeEmitter dup2X2() {
        return instruction(Op.DUP2_X2);
    }

    default CodeEmitter swap() {
        return instruction(Op.SWAP);
    }

    default CodeEmitter athrow() {
        return instruction(Op.ATHROW);
    }

    default CodeEmitter arrayLength() {
        return instruction(Op.ARRAYLENGTH);
    }

    default CodeEmitter monitorEnter() {
        return instruction(Op.MONITORENTER);
    }

    default CodeEmitter monitorExit() {
        return instruction(Op.MONITOREXIT);
    }

    // Constants
    default CodeEmitter pushNull() {
        return instruction(Op.ACONST_NULL);
    }

    default CodeEmitter pushBoolean(boolean value) {
        return instruction(value ? Op.ICONST_1 : Op.ICONST_0);
    }

    CodeEmitter pushInt(int value);

    CodeEmitter pushLong(long value);

    CodeEmitter pushFloat(float value);

    CodeEmitter pushDouble(double value);

    /**
     * Pushes a constant ({@code Integer}, {@code Long}, {@code Float}, {@code Double}, {@code String},
     * {@link Descriptor.ClassConstant}, {@link Descriptor.MethodTypeConstant}, or {@link Descriptor.MethodHandle}).
     */
    CodeEmitter pushConstant(Object value);

    CodeEmitter pushClass(String internalName);

    default CodeEmitter pushDefault(String typeDescriptor) {
        return switch (typeDescriptor) {
            case Descriptor.VOID -> this;
            case Descriptor.BOOLEAN, Descriptor.BYTE, Descriptor.SHORT, Descriptor.CHAR, Descriptor.INT -> pushInt(0);
            case Descriptor.LONG -> pushLong(0L);
            case Descriptor.FLOAT -> pushFloat(0F);
            case Descriptor.DOUBLE -> pushDouble(0D);
            default -> pushNull();
        };
    }

    // Raw opcode emission (0-operand or simple int-operand)
    CodeEmitter instruction(Op op);

    CodeEmitter bipush(int value);

    CodeEmitter sipush(int value);

    CodeEmitter iinc(int slot, int delta);

    // Locals
    CodeEmitter loadLocal(String typeDescriptor, int slot);

    CodeEmitter storeLocal(String typeDescriptor, int slot);

    default CodeEmitter aload(int slot) {
        return loadLocal(Descriptor.OBJECT, slot);
    }

    default CodeEmitter astore(int slot) {
        return storeLocal(Descriptor.OBJECT, slot);
    }

    default CodeEmitter iload(int slot) {
        return loadLocal(Descriptor.INT, slot);
    }

    default CodeEmitter istore(int slot) {
        return storeLocal(Descriptor.INT, slot);
    }

    default CodeEmitter lload(int slot) {
        return loadLocal(Descriptor.LONG, slot);
    }

    default CodeEmitter lstore(int slot) {
        return storeLocal(Descriptor.LONG, slot);
    }

    default CodeEmitter fload(int slot) {
        return loadLocal(Descriptor.FLOAT, slot);
    }

    default CodeEmitter fstore(int slot) {
        return storeLocal(Descriptor.FLOAT, slot);
    }

    default CodeEmitter dload(int slot) {
        return loadLocal(Descriptor.DOUBLE, slot);
    }

    default CodeEmitter dstore(int slot) {
        return storeLocal(Descriptor.DOUBLE, slot);
    }

    /**
     * Loads {@code this} (slot 0) on an instance method.
     */
    default CodeEmitter loadThis() {
        return aload(0);
    }

    /**
     * Loads logical parameter {@code index} of the enclosing method, accounting for {@code this} and
     * category-2 {@code long}/{@code double} parameters.
     */
    CodeEmitter loadParam(int logicalIndex);

    /**
     * Allocates a fresh local variable slot for the given type descriptor. Using this marks the method for frame
     * recomputation.
     */
    int allocateLocal(String typeDescriptor);

    default int allocateObjectLocal() {
        return allocateLocal(Descriptor.OBJECT);
    }

    default int allocateIntLocal() {
        return allocateLocal(Descriptor.INT);
    }

    // Arrays
    CodeEmitter newArray(String componentTypeDescriptor);

    CodeEmitter arrayLoad(String componentTypeDescriptor);

    CodeEmitter arrayStore(String componentTypeDescriptor);

    // Types
    CodeEmitter newObject(String internalName);

    CodeEmitter checkCast(String internalName);

    CodeEmitter instanceOf(String internalName);

    // Fields
    CodeEmitter getStatic(String owner, String name, String descriptor);

    CodeEmitter putStatic(String owner, String name, String descriptor);

    CodeEmitter getField(String owner, String name, String descriptor);

    CodeEmitter putField(String owner, String name, String descriptor);

    // Invocations
    CodeEmitter invokeStatic(String owner, String name, String descriptor, boolean isInterface);

    default CodeEmitter invokeStatic(String owner, String name, String descriptor) {
        return invokeStatic(owner, name, descriptor, false);
    }

    CodeEmitter invokeVirtual(String owner, String name, String descriptor);

    CodeEmitter invokeInterface(String owner, String name, String descriptor);

    CodeEmitter invokeSpecial(String owner, String name, String descriptor, boolean isInterface);

    default CodeEmitter invokeSpecial(String owner, String name, String descriptor) {
        return invokeSpecial(owner, name, descriptor, false);
    }

    default CodeEmitter invokeConstructor(String owner, String descriptor) {
        return invokeSpecial(owner, Descriptor.INIT, descriptor, false);
    }

    CodeEmitter invokeDynamic(String name, String descriptor, Descriptor.MethodHandle bootstrap,
            Object... bootstrapArgs);

    default CodeEmitter invokeDynamic(String name, String descriptor, String bootstrapOwner, String bootstrapName,
            String bootstrapDescriptor, Object... bootstrapArgs) {
        return invokeDynamic(name, descriptor, Descriptor.staticHandle(bootstrapOwner, bootstrapName,
                        bootstrapDescriptor),
                bootstrapArgs);
    }

    // Returns
    default CodeEmitter returnVoid() {
        return instruction(Op.RETURN);
    }

    CodeEmitter returnValue(String typeDescriptor);

    default CodeEmitter areturn() {
        return returnValue(Descriptor.OBJECT);
    }

    default CodeEmitter ireturn() {
        return returnValue(Descriptor.INT);
    }

    default CodeEmitter lreturn() {
        return returnValue(Descriptor.LONG);
    }

    default CodeEmitter freturn() {
        return returnValue(Descriptor.FLOAT);
    }

    default CodeEmitter dreturn() {
        return returnValue(Descriptor.DOUBLE);
    }

    // Labels & Control Flow
    LabelRef newLabel();

    CodeEmitter bind(LabelRef label);

    CodeEmitter jump(Op branchOp, LabelRef target);

    default CodeEmitter gotoLabel(LabelRef target) {
        return jump(Op.GOTO, target);
    }

    default CodeEmitter ifEq(LabelRef target) {
        return jump(Op.IFEQ, target);
    }

    default CodeEmitter ifNe(LabelRef target) {
        return jump(Op.IFNE, target);
    }

    default CodeEmitter ifNull(LabelRef target) {
        return jump(Op.IFNULL, target);
    }

    default CodeEmitter ifNonNull(LabelRef target) {
        return jump(Op.IFNONNULL, target);
    }

    default CodeEmitter ifThen(Op branchOp, Consumer<CodeEmitter> body) {
        Op inverted = branchOp.requireInverse();
        LabelRef skip = newLabel();
        jump(inverted, skip);
        body.accept(this);
        return bind(skip);
    }

    default CodeEmitter ifThenElse(Op branchOp, Consumer<CodeEmitter> thenBody, Consumer<CodeEmitter> elseBody) {
        Op inverted = branchOp.requireInverse();
        LabelRef elseLabel = newLabel();
        LabelRef endLabel = newLabel();
        jump(inverted, elseLabel);
        thenBody.accept(this);
        jump(Op.GOTO, endLabel);
        bind(elseLabel);
        elseBody.accept(this);
        return bind(endLabel);
    }

    /**
     * Emits a try-catch block catching {@code exceptionInternalName} (or {@code null} for catch-all/finally).
     */
    CodeEmitter tryCatch(@Nullable String exceptionInternalName, Consumer<CodeEmitter> tryBody,
            Consumer<CodeEmitter> handlerBody);

    /**
     * Emits the original instruction represented by {@code instruction} (useful inside replacement/cursor callbacks).
     */
    CodeEmitter emitOriginal(InstructionView instruction);

    /**
     * Emits all instructions stored in a {@link CodeCapture} previously populated by
     * {@link MethodEditor.BetweenBuilder#liftTo}.
     */
    CodeEmitter emitCapture(CodeCapture capture);

    /**
     * Emits all instructions from a {@link CodeSlice}.
     */
    default CodeEmitter emitSlice(CodeSlice slice) {
        slice.emitTo(this);
        return this;
    }

    // Boxing / Unboxing
    default CodeEmitter box(String primitiveDescriptor) {
        String boxed = Descriptor.boxedType(primitiveDescriptor);
        if (boxed.equals(primitiveDescriptor) || primitiveDescriptor.equals(Descriptor.VOID)) {
            return this;
        }
        return invokeStatic(Descriptor.internalName(boxed), "valueOf", "(" + primitiveDescriptor + ")" + boxed);
    }

    default CodeEmitter unbox(String primitiveDescriptor) {
        String boxed = Descriptor.boxedType(primitiveDescriptor);
        if (boxed.equals(primitiveDescriptor) || primitiveDescriptor.equals(Descriptor.VOID)) {
            return this;
        }
        String owner = Descriptor.internalName(boxed);
        // `int.class` is named "int", so its accessor is intValue
        String accessor = ClassDesc.ofDescriptor(primitiveDescriptor).displayName() + "Value";
        return checkCast(owner).invokeVirtual(owner, accessor, "()" + primitiveDescriptor);
    }

}
