/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.bedrock;

import com.cleanroommc.cleanroom.util.Named;

import java.util.List;

/**
 * What one class's code uses, from its constant pool. Parts the index left out are empty.
 *
 * @param types   the internal name of every other class the code, the members and their descriptors name, with
 *                {@link IndexPart#REFERENCES}. An array counts as its element class
 * @param members every field and method the code uses, its own included, with {@link IndexPart#MEMBER_REFERENCES}
 * @param strings every string literal, with {@link IndexPart#STRINGS}
 */
public record ClassUses(List<String> types, List<MemberUse> members, List<String> strings) {

    static final ClassUses NONE = new ClassUses(List.of(), List.of(), List.of());

    /**
     * @param owner the internal name of the class the code names, which can inherit the member
     */
    public record MemberUse(String owner, String name, String descriptor) implements Named {

        public boolean isMethod() {
            return descriptor.startsWith("(");
        }

    }

}
