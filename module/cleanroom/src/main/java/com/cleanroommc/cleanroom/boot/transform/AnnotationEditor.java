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

import java.util.Map;
import java.util.function.UnaryOperator;

/**
 * Fluent editor for class, field, or method annotations (including recursive string-value rewriting).
 */
public interface AnnotationEditor {

    /**
     * Recursively rewrites string element values across all annotations (including nested annotations and arrays)
     * matching {@code oldValue} to {@code newValue}.
     */
    AnnotationEditor replaceStringValue(String oldValue, String newValue);

    /**
     * Recursively transforms every string element value inside annotations using {@code mapper}.
     */
    AnnotationEditor mapStringValues(UnaryOperator<String> mapper);

    /**
     * Removes all annotations with the given descriptor.
     */
    AnnotationEditor remove(String annotationDescriptor);

    /**
     * Replaces annotations matching {@code oldDescriptor} with {@code newDescriptor}, preserving element values.
     */
    AnnotationEditor replace(String oldDescriptor, String newDescriptor);

    /**
     * Adds an annotation with the given descriptor, runtime visibility, and element values.
     */
    AnnotationEditor add(String annotationDescriptor, boolean visible, Map<String, Object> values);

}
