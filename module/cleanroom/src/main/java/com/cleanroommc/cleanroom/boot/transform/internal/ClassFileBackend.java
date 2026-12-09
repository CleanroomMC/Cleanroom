/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.transform.internal;

import com.cleanroommc.cleanroom.boot.transform.Descriptor;
import com.cleanroommc.cleanroom.boot.transform.MemberView.AnnotationView;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.AddedAnnotation;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.AnnotationRule;

import org.jspecify.annotations.Nullable;

import java.lang.classfile.AccessFlags;
import java.lang.classfile.Annotation;
import java.lang.classfile.AnnotationElement;
import java.lang.classfile.AnnotationValue;
import java.lang.classfile.AttributedElement;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassBuilder;
import java.lang.classfile.ClassElement;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassFileBuilder;
import java.lang.classfile.ClassFileElement;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CompoundElement;
import java.lang.classfile.FieldModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.attribute.RuntimeInvisibleAnnotationsAttribute;
import java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute;
import java.lang.constant.ClassDesc;
import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Removes and edits members with the JDK's ClassFile API.
 * It copies code and untouched members as they are. A plan with any other edit goes to {@link AsmBackend}.
 */
public final class ClassFileBackend {

    private ClassFileBackend() { }

    public static byte[] apply(ClassFile classFile, CompiledPlan plan, byte[] input) {
        MemberEdits edits = new MemberEdits(plan, input);
        boolean[] dirty = { false };
        byte[] out = classFile.transformClass(classFile.parse(input), new ClassTransform() {

            private int fields;
            private int methods;

            @Override
            public void accept(ClassBuilder builder, ClassElement element) {
                switch (element) {
                    case FieldModel field -> editField(builder, field, fields++, edits, dirty);
                    case MethodModel method -> editMethod(builder, method, methods++, edits, dirty);
                    default -> builder.with(element);
                }
            }

        });
        return dirty[0] ? out : input;
    }

    private static void editField(ClassBuilder builder, FieldModel field, int index, MemberEdits edits,
            boolean[] dirty) {
        int flags = field.flags().flagsMask();
        String type = field.fieldType().stringValue();
        if (!edits.keepsField(index, flags, field.fieldName().stringValue(), type)) {
            dirty[0] = true;
            return;
        }
        List<Annotation> visible = rewrite(field, edits.annotations, true);
        List<Annotation> invisible = rewrite(field, edits.annotations, false);
        if (edits.flags == flags && edits.descriptor.equals(type) && visible == null && invisible == null) {
            builder.with(field);
            return;
        }
        dirty[0] = true;
        builder.withField(field.fieldName(), builder.constantPool().utf8Entry(edits.descriptor), fb -> {
            fb.withFlags(edits.flags);
            copy(field, fb, visible, invisible);
        });
    }

    private static void editMethod(ClassBuilder builder, MethodModel method, int index, MemberEdits edits,
            boolean[] dirty) {
        int flags = method.flags().flagsMask();
        if (!edits.keepsMethod(index, flags, method.methodName().stringValue(), method.methodType().stringValue())) {
            dirty[0] = true;
            return;
        }
        List<Annotation> visible = rewrite(method, edits.annotations, true);
        List<Annotation> invisible = rewrite(method, edits.annotations, false);
        if (edits.flags == flags && visible == null && invisible == null) {
            builder.with(method);
            return;
        }
        dirty[0] = true;
        builder.withMethod(method.methodName(), method.methodType(), edits.flags, mb -> copy(method, mb, visible,
                        invisible));
    }

    /**
     * Writes a member's elements except its flags, with the rewritten annotations in place of the old ones.
     */
    @SuppressWarnings("unchecked")
    private static <E extends ClassFileElement> void copy(CompoundElement<E> member, ClassFileBuilder<E, ?> builder,
            @Nullable List<Annotation> visible, @Nullable List<Annotation> invisible) {
        for (E element : member) {
            switch (element) {
                case AccessFlags _ -> { }
                case RuntimeVisibleAnnotationsAttribute _ when visible != null -> { }
                case RuntimeInvisibleAnnotationsAttribute _ when invisible != null -> { }
                default -> builder.with(element);
            }
        }
        if (visible != null && !visible.isEmpty()) {
            builder.with((E) RuntimeVisibleAnnotationsAttribute.of(visible));
        }
        if (invisible != null && !invisible.isEmpty()) {
            builder.with((E) RuntimeInvisibleAnnotationsAttribute.of(invisible));
        }
    }

    /**
     * One visibility's annotations after every rule, or {@code null} if the rules leave them as they are.
     */
    private static @Nullable List<Annotation> rewrite(AttributedElement member, @Nullable List<AnnotationRule> rules,
            boolean visible) {
        if (rules == null) {
            return null;
        }
        List<Annotation> present = visible
                ? member.findAttribute(Attributes.runtimeVisibleAnnotations())
                        .map(RuntimeVisibleAnnotationsAttribute::annotations)
                        .orElse(List.of())
                : member.findAttribute(Attributes.runtimeInvisibleAnnotations())
                        .map(RuntimeInvisibleAnnotationsAttribute::annotations)
                        .orElse(List.of());
        boolean[] changed = { false };
        List<Annotation> out = new ArrayList<>(present.size() + 1);
        for (Annotation annotation : present) {
            Annotation next = annotation;
            for (int i = 0; next != null && i < rules.size(); i++) {
                AnnotationRule rule = rules.get(i);
                if (rule.removedDescriptors().contains(next.className().stringValue())) {
                    changed[0] = true;
                    next = null;
                } else {
                    next = rewriteAnnotation(next, rule, changed);
                }
            }
            if (next != null) {
                out.add(next);
            }
        }
        for (AnnotationRule rule : rules) {
            for (AddedAnnotation added : rule.addedAnnotations()) {
                if (added.visible() == visible) {
                    changed[0] = true;
                    out.add(toAnnotation(added.descriptor(), added.values()));
                }
            }
        }
        return changed[0] ? out : null;
    }

    private static Annotation toAnnotation(String descriptor, Map<String, Object> values) {
        List<AnnotationElement> elements = new ArrayList<>(values.size());
        for (var entry : values.entrySet()) {
            elements.add(AnnotationElement.of(entry.getKey(), toAnnotationValue(entry.getValue())));
        }
        return Annotation.of(ClassDesc.ofDescriptor(descriptor), elements);
    }

    private static AnnotationValue toAnnotationValue(Object value) {
        return switch (value) {
            case String s -> AnnotationValue.ofString(s);
            case Boolean b -> AnnotationValue.ofBoolean(b);
            case Byte b -> AnnotationValue.ofByte(b);
            case Character c -> AnnotationValue.ofChar(c);
            case Short s -> AnnotationValue.ofShort(s);
            case Integer i -> AnnotationValue.ofInt(i);
            case Long l -> AnnotationValue.ofLong(l);
            case Float f -> AnnotationValue.ofFloat(f);
            case Double d -> AnnotationValue.ofDouble(d);
            case Descriptor.ClassConstant cc ->
                    AnnotationValue.ofClass(ClassDesc.ofDescriptor(Descriptor.type(cc.internalName())));
            case AnnotationView nested ->
                    AnnotationValue.ofAnnotation(toAnnotation(nested.descriptor(), nested.values()));
            case List<?> list ->
                    AnnotationValue.ofArray(list.stream().map(ClassFileBackend::toAnnotationValue).toList());
            default -> {
                if (!value.getClass().isArray()) {
                    throw new IllegalArgumentException("Unsupported annotation element value: " + value);
                }
                List<AnnotationValue> out = new ArrayList<>(Array.getLength(value));
                for (int i = 0; i < Array.getLength(value); i++) {
                    out.add(toAnnotationValue(Array.get(value, i)));
                }
                yield AnnotationValue.ofArray(out);
            }
        };
    }

    private static Annotation rewriteAnnotation(Annotation ann, AnnotationRule rule, boolean[] dirty) {
        String origDesc = ann.className().stringValue();
        String mappedDesc = rule.rewriteDescriptor(origDesc);
        ClassDesc targetSym = ann.classSymbol();
        if (mappedDesc != null && !mappedDesc.equals(origDesc)) {
            targetSym = ClassDesc.ofDescriptor(mappedDesc);
            dirty[0] = true;
        }
        List<AnnotationElement> elements = ann.elements();
        List<AnnotationElement> out = null;
        for (int i = 0; i < elements.size(); i++) {
            AnnotationElement elem = elements.get(i);
            AnnotationValue next = rewriteValue(elem.value(), rule, dirty);
            if (next != elem.value()) {
                if (out == null) {
                    out = new ArrayList<>(elements.subList(0, i));
                }
                out.add(AnnotationElement.of(elem.name(), next));
            } else if (out != null) {
                out.add(elem);
            }
        }
        if (out == null && mappedDesc == null) {
            return ann;
        }
        return Annotation.of(targetSym, out == null ? elements : out);
    }

    private static AnnotationValue rewriteValue(AnnotationValue value, AnnotationRule rule, boolean[] dirty) {
        return switch (value) {
            case AnnotationValue.OfString s -> {
                String rewritten = rule.rewriteString(s.stringValue());
                if (rewritten != null) {
                    dirty[0] = true;
                    yield AnnotationValue.ofString(rewritten);
                }
                yield value;
            }
            case AnnotationValue.OfArray arr -> {
                List<AnnotationValue> vals = arr.values();
                List<AnnotationValue> out = null;
                for (int i = 0; i < vals.size(); i++) {
                    AnnotationValue v = vals.get(i);
                    AnnotationValue next = rewriteValue(v, rule, dirty);
                    if (next != v) {
                        if (out == null) {
                            out = new ArrayList<>(vals.subList(0, i));
                        }
                        out.add(next);
                    } else if (out != null) {
                        out.add(v);
                    }
                }
                yield out == null ? value : AnnotationValue.ofArray(out);
            }
            case AnnotationValue.OfAnnotation nested -> {
                Annotation next = rewriteAnnotation(nested.annotation(), rule, dirty);
                yield next == nested.annotation() ? value : AnnotationValue.ofAnnotation(next);
            }
            default -> value;
        };
    }

}
