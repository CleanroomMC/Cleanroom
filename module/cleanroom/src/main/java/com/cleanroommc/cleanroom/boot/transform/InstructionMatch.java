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

import com.cleanroommc.cleanroom.util.Logical;

import org.jspecify.annotations.Nullable;

import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;

/**
 * Matches one JVM instruction. {@link Logical} combines matches.
 * <p>
 * Prefer the factory methods over a lambda. They retain information the planner uses to skip classes and to pick a
 * backend.
 */
@FunctionalInterface
public interface InstructionMatch extends Logical<InstructionMatch> {

    static InstructionMatch any() {
        return Any.INSTANCE;
    }

    static InstructionMatch opcode(Op op) {
        return new ExactOp(Objects.requireNonNull(op));
    }

    static InstructionMatch opcodes(Op... ops) {
        EnumSet<Op> set = EnumSet.noneOf(Op.class);
        for (Op op : ops) {
            set.add(Objects.requireNonNull(op));
        }
        return set.size() == 1 ? new ExactOp(set.iterator().next()) : new OpSet(set);
    }

    static InstructionMatch anyReturn() {
        return KindMatch.ANY_RETURN;
    }

    static InstructionMatch anyValueReturn() {
        return KindMatch.ANY_VALUE_RETURN;
    }

    static InstructionMatch anyBranch() {
        return KindMatch.ANY_BRANCH;
    }

    static InstructionMatch conditionalBranch() {
        return KindMatch.CONDITIONAL_BRANCH;
    }

    static InstructionMatch branch(Op op) {
        return new ExactOp(op);
    }

    static InstructionMatch anyLoadConstant() {
        return KindMatch.ANY_LOAD_CONSTANT;
    }

    static InstructionMatch anyInvoke() {
        return KindMatch.ANY_INVOKE;
    }

    static InstructionMatch anyFieldRead() {
        return KindMatch.ANY_FIELD_READ;
    }

    static InstructionMatch anyFieldWrite() {
        return KindMatch.ANY_FIELD_WRITE;
    }

    static InstructionMatch arrayLoad() {
        return KindMatch.ARRAY_LOAD;
    }

    static InstructionMatch arrayStore() {
        return KindMatch.ARRAY_STORE;
    }

    static InstructionMatch call(@Nullable Op op, @Nullable String ownerInternalName, @Nullable String name,
            @Nullable String descriptor, @Nullable Boolean isInterface) {
        return new MemberMatch(false, op, isInterface,
                ownerInternalName == null ? null : Descriptor.internalName(ownerInternalName), name, descriptor);
    }

    static InstructionMatch staticCall(String ownerInternalName, String name, String descriptor) {
        return call(Op.INVOKESTATIC, ownerInternalName, name, descriptor, null);
    }

    static InstructionMatch staticCall(String ownerInternalName, String name) {
        return call(Op.INVOKESTATIC, ownerInternalName, name, null, null);
    }

    static InstructionMatch virtualCall(String ownerInternalName, String name, String descriptor) {
        return call(Op.INVOKEVIRTUAL, ownerInternalName, name, descriptor, false);
    }

    static InstructionMatch interfaceCall(String ownerInternalName, String name, String descriptor) {
        return call(Op.INVOKEINTERFACE, ownerInternalName, name, descriptor, true);
    }

    static InstructionMatch specialCall(String ownerInternalName, String name, String descriptor) {
        return call(Op.INVOKESPECIAL, ownerInternalName, name, descriptor, null);
    }

    static InstructionMatch constructorCall(String ownerInternalName, String descriptor) {
        return call(Op.INVOKESPECIAL, ownerInternalName, Descriptor.INIT, descriptor, false);
    }

    static InstructionMatch constructorCall(String ownerInternalName) {
        return call(Op.INVOKESPECIAL, ownerInternalName, Descriptor.INIT, null, false);
    }

    static InstructionMatch callNamed(String name) {
        return call(null, null, name, null, null);
    }

    static InstructionMatch callNamed(String ownerInternalName, String name) {
        return call(null, ownerInternalName, name, null, null);
    }

    static InstructionMatch callOn(String ownerInternalName) {
        return call(null, ownerInternalName, null, null, null);
    }

    static InstructionMatch fieldRead(String ownerInternalName, String name, String descriptor) {
        return new MemberMatch(true, null, true, Descriptor.internalName(ownerInternalName), name,
                Descriptor.type(descriptor));
    }

    static InstructionMatch fieldReadNamed(String name) {
        return new MemberMatch(true, null, true, null, name, null);
    }

    static InstructionMatch staticFieldRead(String ownerInternalName, String name, String descriptor) {
        return new MemberMatch(true, Op.GETSTATIC, true, Descriptor.internalName(ownerInternalName), name,
                Descriptor.type(descriptor));
    }

    static InstructionMatch instanceFieldRead(String ownerInternalName, String name, String descriptor) {
        return new MemberMatch(true, Op.GETFIELD, true, Descriptor.internalName(ownerInternalName), name,
                Descriptor.type(descriptor));
    }

    static InstructionMatch fieldWrite(String ownerInternalName, String name, String descriptor) {
        return new MemberMatch(true, null, false, Descriptor.internalName(ownerInternalName), name,
                Descriptor.type(descriptor));
    }

    static InstructionMatch fieldWriteNamed(String name) {
        return new MemberMatch(true, null, false, null, name, null);
    }

    static InstructionMatch staticFieldWrite(String ownerInternalName, String name, String descriptor) {
        return new MemberMatch(true, Op.PUTSTATIC, false, Descriptor.internalName(ownerInternalName), name,
                Descriptor.type(descriptor));
    }

    static InstructionMatch instanceFieldWrite(String ownerInternalName, String name, String descriptor) {
        return new MemberMatch(true, Op.PUTFIELD, false, Descriptor.internalName(ownerInternalName), name,
                Descriptor.type(descriptor));
    }

    static InstructionMatch fieldNamed(String name) {
        return new MemberMatch(true, null, null, null, name, null);
    }

    static InstructionMatch constant(Object value) {
        return new ConstMatch(Objects.requireNonNull(value), false);
    }

    static InstructionMatch anyStringConstant() {
        return KindMatch.ANY_STRING_CONSTANT;
    }

    static InstructionMatch stringConstant(String value) {
        return new ConstMatch(Objects.requireNonNull(value), true);
    }

    static InstructionMatch stringConstantIn(Set<String> values) {
        Set<String> copy = Set.copyOf(values);
        return new StringSetMatch(copy);
    }

    static InstructionMatch stringConstantIn(String... values) {
        return new StringSetMatch(Set.of(values));
    }

    static InstructionMatch intConstant(int value) {
        return new IntConstMatch(value);
    }

    static InstructionMatch floatConstant(float value) {
        return new ConstMatch(value, false);
    }

    static InstructionMatch longConstant(long value) {
        return new ConstMatch(value, false);
    }

    static InstructionMatch doubleConstant(double value) {
        return new ConstMatch(value, false);
    }

    static InstructionMatch classConstant(String internalName) {
        return new ConstMatch(Descriptor.classConstant(internalName), false);
    }

    static InstructionMatch allocation(String internalName) {
        return new TypeMatch(Op.NEW, Descriptor.internalName(internalName));
    }

    static InstructionMatch checkCast(String internalName) {
        return new TypeMatch(Op.CHECKCAST, Descriptor.internalName(internalName));
    }

    static InstructionMatch instanceOf(String internalName) {
        return new TypeMatch(Op.INSTANCEOF, Descriptor.internalName(internalName));
    }

    static InstructionMatch typeCheck(String internalName) {
        return new TypeMatch(null, Descriptor.internalName(internalName));
    }

    static InstructionMatch loadLocal(int slot) {
        return instruction -> instruction.isLoad() && instruction.varSlot() == slot;
    }

    static InstructionMatch storeLocal(int slot) {
        return instruction -> instruction.isStore() && instruction.varSlot() == slot;
    }

    static InstructionMatch anyStore() {
        return KindMatch.ANY_STORE;
    }

    static InstructionMatch anyLoad() {
        return KindMatch.ANY_LOAD;
    }

    /**
     * Extracts a conservative {@link PoolFilter} required for {@code match} to match any instruction in a class,
     * or {@code null} if no pool requirement can be inferred.
     */
    static @Nullable PoolFilter impliedPoolFilter(InstructionMatch match) {
        return switch (match) {
            case MemberMatch m -> {
                if (m.owner == null) {
                    yield m.name != null ? PoolFilter.containsUtf8(m.name) : null;
                }
                if (m.name == null) {
                    yield PoolFilter.containsClass(m.owner);
                }
                if (m.descriptor == null) {
                    yield m.field
                            ? PoolFilter.containsFieldRef(m.owner, m.name)
                            : PoolFilter.containsMethodRef(m.owner, m.name);
                }
                yield m.field
                        ? PoolFilter.containsFieldRef(m.owner, m.name, m.descriptor)
                        : PoolFilter.containsMethodRef(m.owner, m.name, m.descriptor);
            }
            case ConstMatch c when c.value instanceof String s -> PoolFilter.containsStringLiteral(s);
            case ConstMatch c when c.value instanceof Descriptor.ClassConstant cc ->
                    PoolFilter.containsClass(cc.internalName());
            case StringSetMatch s ->
                    s.values.isEmpty()
                            ? PoolFilter.none()
                            : PoolFilter.containsAnyUtf8(s.values.toArray(String[]::new));
            case TypeMatch t -> PoolFilter.containsClass(t.internalName);
            case And a -> {
                PoolFilter l = impliedPoolFilter(a.left);
                PoolFilter r = impliedPoolFilter(a.right);
                if (l != null && r != null) {
                    yield l.and(r);
                }
                yield l != null ? l : r;
            }
            case Or o -> {
                PoolFilter l = impliedPoolFilter(o.left);
                PoolFilter r = impliedPoolFilter(o.right);
                yield l != null && r != null ? l.or(r) : null;
            }
            default -> null;
        };
    }

    /**
     * Returns the exact opcode matched when this predicate matches a single fixed opcode with no other conditions,
     * or {@code null} otherwise.
     */
    static @Nullable Op exactOpcodeOrNull(InstructionMatch match) {
        return match instanceof ExactOp e ? e.op : null;
    }

    /**
     * Returns the exact string constant matched when this predicate matches a single {@code LDC String},
     * or {@code null} otherwise.
     */
    static @Nullable String exactStringConstantOrNull(InstructionMatch match) {
        return match instanceof ConstMatch c && c.value instanceof String s ? s : null;
    }

    /**
     * Returns the exact int constant matched when this predicate matches an int constant value, or {@code null}.
     */
    static @Nullable Integer exactIntConstantOrNull(InstructionMatch match) {
        return match instanceof IntConstMatch i ? i.value : null;
    }

    boolean test(InstructionView instruction);

    @Override
    default InstructionMatch and(InstructionMatch other) {
        return new And(this, Objects.requireNonNull(other, "other"));
    }

    @Override
    default InstructionMatch or(InstructionMatch other) {
        return new Or(this, Objects.requireNonNull(other, "other"));
    }

    @Override
    default InstructionMatch not() {
        return new Not(this);
    }

    enum Any implements InstructionMatch {

        INSTANCE;

        @Override
        public boolean test(InstructionView instruction) {
            return true;
        }

    }

    enum KindMatch implements InstructionMatch {

        ANY_RETURN,
        ANY_VALUE_RETURN,
        ANY_BRANCH,
        CONDITIONAL_BRANCH,
        ANY_LOAD_CONSTANT,
        ANY_INVOKE,
        ANY_FIELD_READ,
        ANY_FIELD_WRITE,
        ARRAY_LOAD,
        ARRAY_STORE,
        ANY_LOAD,
        ANY_STORE,
        ANY_STRING_CONSTANT;

        @Override
        public boolean test(InstructionView instruction) {
            Op op = instruction.op();
            return switch (this) {
                case ANY_RETURN -> op.isReturn();
                case ANY_VALUE_RETURN -> op.isValueReturn();
                case ANY_BRANCH -> op.isBranch();
                case CONDITIONAL_BRANCH -> op.isConditionalBranch();
                case ANY_LOAD_CONSTANT -> op == Op.LDC || op == Op.LDC_W || op == Op.LDC2_W;
                case ANY_INVOKE -> op.isInvoke();
                case ANY_FIELD_READ -> op.isFieldRead();
                case ANY_FIELD_WRITE -> op.isFieldWrite();
                case ARRAY_LOAD -> op.isArrayLoad();
                case ARRAY_STORE -> op.isArrayStore();
                case ANY_LOAD -> op.isLoad();
                case ANY_STORE -> op.isStore();
                case ANY_STRING_CONSTANT -> instruction.stringValue() != null;
            };
        }

    }

    record ExactOp(Op op) implements InstructionMatch {

        @Override
        public boolean test(InstructionView instruction) {
            return instruction.op() == op;
        }

    }

    record OpSet(EnumSet<Op> ops) implements InstructionMatch {

        @Override
        public boolean test(InstructionView instruction) {
            return ops.contains(instruction.op());
        }

    }

    /**
     * A call or a field access. A {@code null} component matches anything, and {@code variant} means
     * {@code isInterface} for a call and {@code isRead} for a field.
     */
    record MemberMatch(boolean field,
            @Nullable Op op,
            @Nullable Boolean variant,
            @Nullable String owner,
            @Nullable String name,
            @Nullable String descriptor) implements InstructionMatch {

        @Override
        public boolean test(InstructionView instruction) {
            Op actual = instruction.op();
            if (field ? !actual.isField() : !actual.isInvoke()) {
                return false;
            }
            if (op != null && actual != op) {
                return false;
            }
            if (variant != null && variant != (field ? actual.isFieldRead() : instruction.isInterfaceCall())) {
                return false;
            }
            if (owner != null && !owner.equals(instruction.owner())) {
                return false;
            }
            if (name != null && !name.equals(instruction.memberName())) {
                return false;
            }
            return descriptor == null || descriptor.equals(instruction.memberDescriptor());
        }

    }

    record ConstMatch(Object value, boolean stringOnly) implements InstructionMatch {

        @Override
        public boolean test(InstructionView instruction) {
            if (!instruction.isConstant()) {
                return false;
            }
            if (stringOnly) {
                Op op = instruction.op();
                if (op != Op.LDC && op != Op.LDC_W) {
                    return false;
                }
            }
            return value.equals(instruction.constantValue());
        }

    }

    record StringSetMatch(Set<String> values) implements InstructionMatch {

        @Override
        public boolean test(InstructionView instruction) {
            String s = instruction.stringValue();
            return s != null && values.contains(s);
        }

    }

    record IntConstMatch(int value) implements InstructionMatch {

        @Override
        public boolean test(InstructionView instruction) {
            return instruction.hasIntValue(value);
        }

    }

    record TypeMatch(@Nullable Op op, String internalName) implements InstructionMatch {

        @Override
        public boolean test(InstructionView instruction) {
            if (op != null) {
                if (instruction.op() != op) {
                    return false;
                }
            } else if (!instruction.isType()) {
                return false;
            }
            return internalName.equals(instruction.typeName());
        }

    }

    record And(InstructionMatch left, InstructionMatch right) implements InstructionMatch {

        @Override
        public boolean test(InstructionView instruction) {
            return left.test(instruction) && right.test(instruction);
        }

    }

    record Or(InstructionMatch left, InstructionMatch right) implements InstructionMatch {

        @Override
        public boolean test(InstructionView instruction) {
            return left.test(instruction) || right.test(instruction);
        }

    }

    record Not(InstructionMatch inner) implements InstructionMatch {

        @Override
        public boolean test(InstructionView instruction) {
            return !inner.test(instruction);
        }

    }

}
