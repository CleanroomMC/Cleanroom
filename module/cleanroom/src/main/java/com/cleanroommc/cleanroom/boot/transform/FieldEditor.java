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

import java.util.function.Consumer;

/**
 * Fluent editor for matching field declarations.
 */
public interface FieldEditor {

    FieldEditor addFlags(int flags);

    FieldEditor removeFlags(int flags);

    default FieldEditor makePublic() {
        return removeFlags(Access.PRIVATE | Access.PROTECTED).addFlags(Access.PUBLIC);
    }

    default FieldEditor removeFinal() {
        return removeFlags(Access.FINAL);
    }

    /**
     * Changes the declared type descriptor of the matched field(s).
     */
    FieldEditor changeType(String newDescriptor);

    FieldEditor annotations(Consumer<AnnotationEditor> edit);

    FieldEditor remove();

}
