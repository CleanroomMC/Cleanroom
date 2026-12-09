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

import java.util.function.UnaryOperator;

/**
 * Fluent editor for remapping internal class names, types, descriptors, and string constants.
 */
public interface RemapEditor {

    RemapEditor type(String fromInternalName, String toInternalName);

    RemapEditor packagePrefix(String fromPrefix, String toPrefix);

    RemapEditor types(UnaryOperator<String> mapper);

    RemapEditor methodName(String ownerInternalName, String oldName, String descriptor, String newName);

    RemapEditor fieldName(String ownerInternalName, String oldName, String descriptor, String newName);

    RemapEditor remapStringConstants(boolean enabled);

    RemapEditor mapStringConstants(UnaryOperator<String> mapper);

    RemapEditor dropInnerClass(String internalName);

}
