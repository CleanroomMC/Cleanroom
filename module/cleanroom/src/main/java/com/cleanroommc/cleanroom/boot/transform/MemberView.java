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

import com.cleanroommc.cleanroom.util.Named;

import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;

/**
 * Immutable backend-neutral metadata views for fields, methods, and annotations.
 */
public final class MemberView {

    private MemberView() { }

    static boolean hasAnnotation(List<AnnotationView> annotations, String descriptor) {
        for (AnnotationView ann : annotations) {
            if (ann.descriptor().equals(descriptor)) {
                return true;
            }
        }
        return false;
    }

    public record AnnotationView(String descriptor, boolean visible, Map<String, Object> values) {

        public @Nullable String stringValue(String element) {
            return values.get(element) instanceof String s ? s : null;
        }

        public boolean hasElement(String element) {
            return values.containsKey(element);
        }

    }

    public record FieldView(int flags, String name, String descriptor, List<AnnotationView> annotations)
            implements Named {

        public boolean isPublic() {
            return Access.isPublic(flags);
        }

        public boolean isStatic() {
            return Access.isStatic(flags);
        }

        public boolean isFinal() {
            return Access.isFinal(flags);
        }

        public boolean hasAnnotation(String annotationDescriptor) {
            return MemberView.hasAnnotation(annotations, annotationDescriptor);
        }

    }

    public static final class MethodView implements Named {

        private final int flags;
        private final String name;
        private final String descriptor;
        private final List<AnnotationView> annotations;
        private final byte[] classBytes;
        private final int codeStart;
        private final int codeLength;

        private @Nullable CodeSearch cachedCode;

        public MethodView(int flags, String name, String descriptor, List<AnnotationView> annotations,
                byte[] classBytes, int codeStart, int codeLength) {
            this.flags = flags;
            this.name = name;
            this.descriptor = descriptor;
            this.annotations = annotations;
            this.classBytes = classBytes;
            this.codeStart = codeStart;
            this.codeLength = codeLength;
        }

        public int flags() {
            return flags;
        }

        @Override
        public String name() {
            return name;
        }

        public String descriptor() {
            return descriptor;
        }

        public List<AnnotationView> annotations() {
            return annotations;
        }

        public boolean isPublic() {
            return Access.isPublic(flags);
        }

        public boolean isStatic() {
            return Access.isStatic(flags);
        }

        public boolean isFinal() {
            return Access.isFinal(flags);
        }

        public boolean isAbstract() {
            return Access.isAbstract(flags);
        }

        public boolean isNative() {
            return Access.isNative(flags);
        }

        public boolean isSynchronized() {
            return Access.isSynchronized(flags);
        }

        public boolean isConstructor() {
            return name.equals(Descriptor.INIT);
        }

        public boolean isStaticInitializer() {
            return name.equals(Descriptor.CLINIT);
        }

        public boolean hasCode() {
            return codeStart >= 0;
        }

        public boolean hasAnnotation(String annotationDescriptor) {
            return MemberView.hasAnnotation(annotations, annotationDescriptor);
        }

        /**
         * Returns a lazy bytecode search helper over this method's {@code Code} attribute.
         */
        public CodeSearch code() {
            CodeSearch s = cachedCode;
            if (s == null) {
                cachedCode = s = CodeSearch.of(classBytes, codeStart, codeLength);
            }
            return s;
        }

    }

}
