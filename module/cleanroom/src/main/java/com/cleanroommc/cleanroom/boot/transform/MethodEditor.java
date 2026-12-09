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

import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Fluent editor for one or more selected methods. Every call records a transformation rule against the active
 * {@link ClassEditor} without parsing the class body up front.
 */
public interface MethodEditor {

    MethodEditor addFlags(int flags);

    MethodEditor removeFlags(int flags);

    default MethodEditor makePublic() {
        return removeFlags(Access.PRIVATE | Access.PROTECTED).addFlags(Access.PUBLIC);
    }

    default MethodEditor makeSynchronized() {
        return addFlags(Access.SYNCHRONIZED);
    }

    /**
     * Changes the declared descriptor of the matched method(s).
     */
    MethodEditor changeDescriptor(String newDescriptor);

    MethodEditor annotations(Consumer<AnnotationEditor> edit);

    /**
     * Replaces the entire method body with instructions emitted by {@code body}.
     */
    MethodEditor replaceBody(Consumer<CodeEmitter> body);

    /**
     * Replaces the entire method body with instructions emitted by {@code body}, receiving the current method view.
     */
    MethodEditor replaceBody(BiConsumer<MemberView.MethodView, CodeEmitter> body);

    default MethodEditor returnVoid() {
        return replaceBody(CodeEmitter::returnVoid);
    }

    default MethodEditor returnNull() {
        return replaceBody(code -> code.pushNull().areturn());
    }

    default MethodEditor returnBoolean(boolean value) {
        return replaceBody(code -> code.pushBoolean(value).ireturn());
    }

    default MethodEditor returnInt(int value) {
        return replaceBody(code -> code.pushInt(value).ireturn());
    }

    default MethodEditor returnConstant(Object value) {
        return replaceBody(code -> {
            code.pushConstant(value);
            if (value instanceof Integer) {
                code.ireturn();
            } else if (value instanceof Long) {
                code.lreturn();
            } else if (value instanceof Float) {
                code.freturn();
            } else if (value instanceof Double) {
                code.dreturn();
            } else {
                code.areturn();
            }
        });
    }

    /**
     * Replaces the method body with a call forwarding {@code this} (for instance methods) and all parameters
     * (handling category-2 {@code long}/{@code double} slots) to the given static target, returning its result.
     */
    MethodEditor delegateToStatic(String ownerInternalName, String methodName, String targetDescriptor);

    /**
     * Forces recomputation of {@code maxStack} and {@code maxLocals} even if no instructions are edited.
     */
    MethodEditor recomputeMaxs();

    /**
     * Forces full stack-map frame recomputation for the matched method(s).
     */
    MethodEditor recomputeFrames();

    /**
     * Injects instructions at the very start of the method body.
     */
    MethodEditor atEntry(Consumer<CodeEmitter> emit);

    /**
     * Injects instructions at the very start of the method body, with access to the current method metadata.
     */
    MethodEditor atEntry(BiConsumer<MemberView.MethodView, CodeEmitter> emit);

    /**
     * Injects a guard at method entry: emits {@code condition}, branches past {@code onReject} when {@code passBranch}
     * succeeds, otherwise executes {@code onReject} (typically an early return).
     */
    default MethodEditor guardEntry(Consumer<CodeEmitter> condition, Op passBranch, Consumer<CodeEmitter> onReject) {
        Op rejectBranch = passBranch.requireInverse();
        return atEntry(code -> {
            condition.accept(code);
            code.ifThen(rejectBranch, onReject);
        });
    }

    /**
     * Injects instructions immediately before every normal return instruction.
     */
    MethodEditor beforeReturns(Consumer<CodeEmitter> emit);

    /**
     * Calls the emitter before each normal return and passes it the return instruction.
     */
    MethodEditor beforeReturns(BiConsumer<InstructionView, CodeEmitter> emit);

    /**
     * Transforms every normal return value by invoking a unary static hook {@code hookOwner.hookName: hookDescriptor}
     * immediately before the return instruction.
     */
    MethodEditor mapReturnValue(String hookOwnerInternalName, String hookName, String hookDescriptor);

    /**
     * Selects individual instruction sites matching {@code match}.
     */
    SiteBuilder on(InstructionMatch match);

    /**
     * Selects an instruction occurring after an anchor instruction matching {@code anchor}.
     */
    AfterBuilder after(InstructionMatch anchor);

    /**
     * Selects a contiguous 2-instruction sequence.
     */
    SequenceBuilder sequence(InstructionMatch first, InstructionMatch second);

    /**
     * Selects a region starting at {@code start} and ending at {@code end} within the same method body.
     */
    BetweenBuilder between(InstructionMatch start, InstructionMatch end);

    /**
     * Registers a custom stateful per-method instruction cursor (escape hatch for arbitrary edits).
     */
    MethodEditor code(Supplier<CodeCursor> factory);

    /**
     * Shortcut for redirecting every invocation matching {@code match} to a static method.
     */
    default MethodEditor redirectCallToStatic(InstructionMatch match, String ownerInternalName, String name,
            String descriptor) {
        return on(match).redirectToStatic(ownerInternalName, name, descriptor);
    }

    /**
     * Shortcut for replacing every matching string literal in method bodies.
     */
    default MethodEditor replaceStringConstant(String oldValue, String newValue) {
        return on(InstructionMatch.stringConstant(oldValue)).replaceWithConstant(newValue);
    }

    interface SiteBuilder {

        SiteBuilder all();

        SiteBuilder first();

        SiteBuilder ordinal(int zeroBased);

        SiteBuilder once();

        SiteBuilder expect(int count);

        MethodEditor replaceWith(BiConsumer<InstructionView, CodeEmitter> emit);

        default MethodEditor replaceWith(Consumer<CodeEmitter> emit) {
            return replaceWith((_, code) -> emit.accept(code));
        }

        MethodEditor replaceWithOp(Op replacement);

        MethodEditor replaceWithInt(int value);

        MethodEditor replaceWithConstant(Object value);

        default MethodEditor replaceWithNull() {
            return replaceWithOp(Op.ACONST_NULL);
        }

        MethodEditor insertBefore(BiConsumer<InstructionView, CodeEmitter> emit);

        default MethodEditor insertBefore(Consumer<CodeEmitter> emit) {
            return insertBefore((_, code) -> emit.accept(code));
        }

        MethodEditor insertAfter(BiConsumer<InstructionView, CodeEmitter> emit);

        default MethodEditor insertAfter(Consumer<CodeEmitter> emit) {
            return insertAfter((_, code) -> emit.accept(code));
        }

        MethodEditor remove();

        MethodEditor nop();

        MethodEditor redirectCall(Op invokeOp, String ownerInternalName, String name, String descriptor,
                boolean isInterface);

        default MethodEditor redirectToStatic(String ownerInternalName, String name, String descriptor) {
            return redirectCall(Op.INVOKESTATIC, ownerInternalName, name, descriptor, false);
        }

        default MethodEditor redirectToVirtual(String ownerInternalName, String name, String descriptor) {
            return redirectCall(Op.INVOKEVIRTUAL, ownerInternalName, name, descriptor, false);
        }

        default MethodEditor redirectToInterface(String ownerInternalName, String name, String descriptor) {
            return redirectCall(Op.INVOKEINTERFACE, ownerInternalName, name, descriptor, true);
        }

        /**
         * Inverts a conditional branch while preserving its jump target.
         */
        MethodEditor invertBranch();

        /**
         * Wraps the matched instruction inside a try-catch block catching {@code exceptionInternalName}
         * (or {@code null} for catch-all).
         */
        MethodEditor wrapTryCatch(@Nullable String exceptionInternalName,
                BiConsumer<InstructionView, CodeEmitter> wrapBody, Consumer<CodeEmitter> handlerBody);

    }

    interface AfterBuilder {

        /**
         * Matches the very next instruction (skipping labels/lines/frames by default).
         */
        SiteBuilder next(InstructionMatch target);

        /**
         * Stays armed after the anchor until a subsequent instruction matches {@code target}.
         */
        SiteBuilder nextMatching(InstructionMatch target);

        /**
         * Requires strict adjacency even with respect to non-instruction pseudo-elements (labels/line numbers).
         */
        AfterBuilder strictRaw();

        /**
         * Disarms after {@code maxInstructions} instructions if {@code target} has not matched.
         */
        AfterBuilder within(int maxInstructions);

    }

    interface SequenceBuilder {

        /**
         * Requires strict adjacency (do not skip labels/lines/frames between the two instructions).
         */
        SequenceBuilder strictRaw();

        SequenceBuilder once();

        MethodEditor replaceBoth(BiConsumer<InstructionView, CodeEmitter> emitFirst, Consumer<CodeEmitter> emitSecond);

        default MethodEditor replaceBoth(Consumer<CodeEmitter> replacement) {
            return replaceBoth((_, code) -> replacement.accept(code), _ -> { });
        }

        MethodEditor replaceFirstWithOp(Op replacement);

        MethodEditor replaceFirstWithInt(int value);

        MethodEditor replaceSecondWithOp(Op replacement);

        MethodEditor replaceSecondWithInt(int value);

        MethodEditor replaceSecond(BiConsumer<InstructionView, CodeEmitter> emit);

        MethodEditor removeBoth();

    }

    interface BetweenBuilder {

        /**
         * Excludes the matching {@code start} and {@code end} instructions from the region (default is inclusive).
         */
        BetweenBuilder exclusive();

        /**
         * Deletes every instruction inside the matched region (preserving labels/frames outside or as configured).
         */
        MethodEditor dropInstructions();

        /**
         * Replaces every instruction inside the matched region with {@code NOP} to preserve try-block boundaries.
         */
        MethodEditor replaceWithNops();

        /**
         * Replaces the matched region with instructions emitted by {@code replacement}.
         */
        MethodEditor replaceWith(Consumer<CodeEmitter> replacement);

        /**
         * Lifts instructions in the matched region into {@code capture} and replaces the original region with a single
         * {@code NOP} (keeping enclosing try-catch ranges non-empty).
         *
         * @param abortOnLabel when {@code true}, aborts lifting and leaves the original region untouched if a branch
         *                     label target appears inside the region
         */
        MethodEditor liftTo(CodeCapture capture, boolean abortOnLabel);

    }

}
