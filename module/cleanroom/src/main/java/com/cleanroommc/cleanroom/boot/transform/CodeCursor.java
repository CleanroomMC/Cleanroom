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

/**
 * Stateful streaming instruction transformer for complex multi-instruction or control-flow edits.
 * One fresh instance is created per visited method body via {@link MethodEditor#code(java.util.function.Supplier)}.
 */
@FunctionalInterface
public interface CodeCursor {

    /**
     * Called before the first instruction in the method body.
     */
    default void start(CodeEmitter emitter) { }

    /**
     * Called for each instruction in order. {@code instruction} is a flyweight valid only during this invocation.
     * Call {@code emitter.emitOriginal(instruction)} to forward the instruction unchanged.
     */
    void accept(InstructionView instruction, CodeEmitter emitter);

    /**
     * Called once after the last instruction in the method body (for flushing held state).
     */
    default void end(CodeEmitter emitter) { }

}
