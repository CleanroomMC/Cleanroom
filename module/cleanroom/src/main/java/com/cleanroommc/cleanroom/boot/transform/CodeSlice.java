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

import java.util.Iterator;
import java.util.List;

/**
 * Immutable slice of instruction snapshots extracted from a method body by {@link CodeSearch#slice}.
 */
public final class CodeSlice implements Iterable<InstructionView> {

    private static final CodeSlice EMPTY = new CodeSlice(List.of());

    private final List<InstructionView> instructions;

    CodeSlice(List<InstructionView> instructions) {
        this.instructions = instructions;
    }

    public static CodeSlice empty() {
        return EMPTY;
    }

    public boolean isEmpty() {
        return instructions.isEmpty();
    }

    public int size() {
        return instructions.size();
    }

    public List<InstructionView> instructions() {
        return instructions;
    }

    @Override
    public Iterator<InstructionView> iterator() {
        return instructions.iterator();
    }

    /**
     * @throws IllegalStateException when the slice holds a jump, a switch or an {@code invokedynamic}, whose targets
     *                               and bootstraps mean nothing outside their method and class
     */
    public void emitTo(CodeEmitter emitter) {
        for (int i = 0, n = instructions.size(); i < n; i++) {
            InstructionView instruction = instructions.get(i);
            Op op = instruction.op();
            if (op.isBranch() || op == Op.TABLESWITCH || op == Op.LOOKUPSWITCH || op == Op.INVOKEDYNAMIC) {
                throw new IllegalStateException(op + " at index " + i + " of a code slice can't be copied");
            }
            emitter.emitOriginal(instruction);
        }
    }

}
