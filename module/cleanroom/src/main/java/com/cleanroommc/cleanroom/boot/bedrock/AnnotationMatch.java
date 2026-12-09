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

import org.jspecify.annotations.Nullable;

/**
 * An annotation an {@link AnnotationQuery} found.
 *
 * @param type       the class it is on or in
 * @param target     what it is on
 * @param annotation the annotation as written, without the defaults {@link #complete} fills in
 * @param outermost  the annotation it is nested in, null when it is on the target itself
 */
public record AnnotationMatch(ClassMatch type,
        Target target,
        ClassInfo.Annotation annotation,
        ClassInfo.@Nullable Annotation outermost) {

    /**
     * The annotation with the defaults of the elements it doesn't set, see {@link SourceIndex#complete}.
     */
    public ClassInfo.Annotation complete() {
        return type.index().complete(annotation);
    }

    /**
     * The source the class is in.
     */
    public SourceScan source() {
        return type.source();
    }

    /**
     * What an annotation is on, for a {@code switch} that handles every place.
     */
    public sealed interface Target {

        /**
         * The field, method or record component it is on or in, null on the class itself.
         */
        default ClassInfo.@Nullable Member member() {
            return null;
        }

        /**
         * The class itself, or a package through its {@code package-info}.
         */
        record OnClass() implements Target { }

        record OnField(ClassInfo.Member member) implements Target { }

        /**
         * A method or a constructor.
         */
        record OnMethod(ClassInfo.Member member) implements Target { }

        /**
         * @param index the parameter's place in {@link ClassInfo.Member#parameters}
         */
        record OnParameter(ClassInfo.Member member, int index) implements Target { }

        record OnRecordComponent(ClassInfo.Member member) implements Target { }

        /**
         * @param member the member whose signature or code uses the type, null for the class's own signature
         * @param use    where the type is used
         */
        record OnTypeUse(ClassInfo.@Nullable Member member, ClassInfo.TypeAnnotation use) implements Target { }

    }

}
