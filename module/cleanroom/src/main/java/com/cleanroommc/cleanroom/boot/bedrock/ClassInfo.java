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

import org.jspecify.annotations.Nullable;

import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.Utf8Entry;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * One class as the code index recorded it. Parts the index left out are empty or null. What the class's code uses is in
 * {@link ClassUses}.
 *
 * @param deprecated whether the class carries the {@code Deprecated} attribute, with {@link IndexPart#DEPRECATIONS}
 */
public record ClassInfo(Header header,
        @Nullable String signature,
        @Nullable String sourceFile,
        @Nullable String enclosingClass,
        @Nullable String enclosingMethod,
        List<InnerClass> innerClasses,
        @Nullable String nestHost,
        List<String> nestMembers,
        List<String> permittedSubclasses,
        List<Member> recordComponents,
        List<Annotation> annotations,
        List<TypeAnnotation> typeAnnotations,
        List<Member> fields,
        List<Member> methods,
        boolean deprecated) implements Named {

    /**
     * What Mixin's metadata reads of a class: its header, signature, enclosing class, inner classes, nest, and each member's access,
     * name and descriptor.
     */
    public static ClassInfo shape(ClassModel model) {
        List<InnerClass> inner = model.findAttribute(Attributes.innerClasses())
                .map(attribute -> attribute.classes()
                        .stream()
                        .map(info -> new InnerClass(info.innerClass().asInternalName(),
                                info.outerClass().map(ClassEntry::asInternalName).orElse(null),
                                info.innerName().map(Utf8Entry::stringValue).orElse(null),
                                info.flagsMask()))
                        .toList())
                .orElse(List.of());
        return new ClassInfo(Header.of(model),
                model.findAttribute(Attributes.signature())
                        .map(attribute -> attribute.signature().stringValue())
                        .orElse(null),
                null,
                model.findAttribute(Attributes.enclosingMethod())
                        .map(attribute -> attribute.enclosingClass().asInternalName())
                        .orElse(null),
                null, inner,
                model.findAttribute(Attributes.nestHost())
                        .map(attribute -> attribute.nestHost().asInternalName())
                        .orElse(null),
                model.findAttribute(Attributes.nestMembers())
                        .map(attribute -> attribute.nestMembers().stream().map(ClassEntry::asInternalName).toList())
                        .orElse(List.of()),
                List.of(), List.of(), List.of(), List.of(), model.fields()
                        .stream()
                        .map(field -> member(field.flags().flagsMask(), field.fieldName(), field.fieldType()))
                        .toList(),
                model.methods()
                        .stream()
                        .map(method -> member(method.flags().flagsMask(), method.methodName(), method.methodType()))
                        .toList(),
                false);
    }

    /**
     * Shapes stay for the whole run, and their names and descriptors repeat across classes, so they are interned.
     */
    private static Member member(int access, Utf8Entry name, Utf8Entry descriptor) {
        return new Member(access, name.stringValue().intern(), descriptor.stringValue().intern(), null, null, List.of(),
                List.of(), List.of(), List.of(), List.of(), false);
    }

    private static boolean sameMembers(List<Member> these, List<Member> those) {
        if (these.size() != those.size()) {
            return false;
        }
        for (int i = 0; i < these.size(); i++) {
            Member one = these.get(i);
            Member two = those.get(i);
            if (one.access() != two.access()
                    || !one.name().equals(two.name())
                    || !one.descriptor().equals(two.descriptor())) {
                return false;
            }
        }
        return true;
    }

    private static @Nullable Annotation find(List<Annotation> annotations, String descriptor) {
        for (Annotation annotation : annotations) {
            if (annotation.descriptor.equals(descriptor)) {
                return annotation;
            }
        }
        return null;
    }

    /**
     * The binary name, such as {@code com.example.Foo$Bar}.
     */
    @Override
    public String name() {
        return header.name();
    }

    /**
     * The internal name, such as {@code com/example/Foo$Bar}.
     */
    public String internalName() {
        return header.internalName();
    }

    /**
     * The first annotation of the type on the class itself.
     *
     * @param descriptor such as {@code Lnet/minecraftforge/fml/common/Mod;}
     */
    public @Nullable Annotation annotation(String descriptor) {
        return find(annotations, descriptor);
    }

    /**
     * Whether {@code other} has the parts {@link #shape} records in common with this class. An index without
     * {@link IndexPart#SIGNATURES} never matches a class that has one.
     */
    public boolean sameShape(ClassInfo other) {
        return header.equals(other.header)
                && Objects.equals(signature, other.signature)
                && Objects.equals(enclosingClass, other.enclosingClass)
                && innerClasses.equals(other.innerClasses)
                && Objects.equals(nestHost, other.nestHost)
                && nestMembers.equals(other.nestMembers)
                && sameMembers(fields, other.fields)
                && sameMembers(methods, other.methods);
    }

    /**
     * @param internalName such as {@code com/example/Foo$Bar}, as {@code superName} and {@code interfaces} are too
     * @param superName null only for {@code java/lang/Object} and {@code module-info}
     */
    public record Header(String internalName,
            int access,
            int major,
            int minor,
            @Nullable String superName,
            List<String> interfaces) implements Named {

        public static Header of(ClassModel model) {
            return new Header(model.thisClass().asInternalName(), model.flags().flagsMask(), model.majorVersion(),
                    model.minorVersion(), model.superclass().map(ClassEntry::asInternalName).orElse(null),
                    model.interfaces().stream().map(ClassEntry::asInternalName).toList());
        }

        /**
         * The binary name, such as {@code com.example.Foo$Bar}.
         */
        @Override
        public String name() {
            return internalName.replace('/', '.');
        }

        public boolean isInterface() {
            return (access & ClassFile.ACC_INTERFACE) != 0;
        }

    }

    /**
     * @param internalName such as {@code com/example/Foo$Bar}
     * @param outer        the outer class's internal name, null for local and anonymous classes
     * @param simpleName   null for anonymous classes
     */
    public record InnerClass(String internalName, @Nullable String outer, @Nullable String simpleName, int access)
            implements Named {

        /**
         * The binary name, such as {@code com.example.Foo$Bar}.
         */
        @Override
        public String name() {
            return internalName.replace('/', '.');
        }

    }

    /**
     * A field, method or record component. A record component's access is 0.
     *
     * @param constant       a field's {@code ConstantValue}, or an annotation element's default, with
     *                       {@link IndexPart#CONSTANTS}
     * @param parameters     each parameter's annotations, with {@link IndexPart#PARAMETER_ANNOTATIONS}. Compilers leave
     *                       out parameters they added, so it can be shorter than the descriptor
     * @param parameterNames each parameter's name, with {@link IndexPart#PARAMETER_NAMES}, empty unless the class was
     *                       compiled with {@code -parameters}
     * @param deprecated     whether it carries the {@code Deprecated} attribute, with {@link IndexPart#DEPRECATIONS}
     */
    public record Member(int access,
            String name,
            String descriptor,
            @Nullable String signature,
            @Nullable Object constant,
            List<String> exceptions,
            List<Annotation> annotations,
            List<TypeAnnotation> typeAnnotations,
            List<List<Annotation>> parameters,
            List<ParameterName> parameterNames,
            boolean deprecated) implements Named {

        /**
         * The first annotation of the type on the member itself.
         *
         * @param descriptor such as {@code Lnet/minecraftforge/fml/common/Mod$Instance;}
         */
        public @Nullable Annotation annotation(String descriptor) {
            return find(annotations, descriptor);
        }

        public boolean isMethod() {
            return descriptor.startsWith("(");
        }

        public boolean isStatic() {
            return (access & ClassFile.ACC_STATIC) != 0;
        }

    }

    /**
     * @param name   null when the compiler recorded none
     * @param access {@code final}, {@code synthetic} and {@code mandated} flags
     */
    public record ParameterName(@Nullable String name, int access) { }

    /**
     * Visible annotations come before invisible ones, each in class file order.
     * <p>
     * The typed getters answer null, or an empty list, for an element the annotation doesn't set. The annotation type's
     * defaults come from {@link SourceIndex#complete}. An element that holds an array takes a single value too, as Java
     * source does.
     *
     * @param values by element name, in class file order. A value is a {@link String}, a boxed primitive, a {@link TypeValue},
     *               an {@link EnumValue}, a nested {@link Annotation} or a {@link List} of these
     */
    public record Annotation(String descriptor, boolean visible, Map<String, Object> values) implements Named {

        /**
         * The annotation type's binary name, such as {@code net.minecraftforge.fml.common.Mod}.
         */
        @Override
        public String name() {
            return TypeValue.binary(descriptor);
        }

        /**
         * @throws ClassCastException where the caller uses the value, when the element isn't of {@code fallback}'s type
         */
        @SuppressWarnings("unchecked")
        public <T> T get(String element, T fallback) {
            Object value = values.get(element);
            return value == null ? fallback : (T) value;
        }

        public @Nullable String string(String element) {
            return (String) values.get(element);
        }

        public List<String> strings(String element) {
            return list(element);
        }

        /**
         * The binary name of a {@code Class} element, such as {@code java.lang.String}.
         */
        public @Nullable String type(String element) {
            return values.get(element) instanceof TypeValue value ? value.name() : null;
        }

        public List<String> types(String element) {
            return this.<TypeValue>list(element).stream().map(TypeValue::name).toList();
        }

        /**
         * The name of an enum element's constant.
         */
        public @Nullable String constant(String element) {
            return values.get(element) instanceof EnumValue value ? value.name() : null;
        }

        public List<String> constants(String element) {
            return this.<EnumValue>list(element).stream().map(EnumValue::name).toList();
        }

        public @Nullable Annotation annotation(String element) {
            return (Annotation) values.get(element);
        }

        public List<Annotation> annotations(String element) {
            return list(element);
        }

        /**
         * The annotations directly inside this one's elements, as a repeated annotation's container holds them.
         */
        public List<Annotation> nested() {
            return values.values()
                    .stream()
                    .flatMap(value -> value instanceof List<?> list ? list.stream() : Stream.of(value))
                    .filter(Annotation.class::isInstance)
                    .map(Annotation.class::cast)
                    .toList();
        }

        /**
         * @return the elements of an array, or a single value alone
         */
        @SuppressWarnings("unchecked")
        public <T> List<T> list(String element) {
            Object value = values.get(element);
            return value == null ? List.of() : value instanceof List<?> list ? (List<T>) list : List.of((T) value);
        }

    }

    /**
     * An annotation on a type use in a class, field, method or record component signature, or inside a method's body.
     *
     * @param target the JVMS {@code target_type}, such as {@link java.lang.classfile.TypeAnnotation.TargetInfo#TARGET_FIELD}
     * @param index  the type parameter, supertype, formal parameter, {@code throws} or exception table index the target
     *               names, a local variable's slot or an instruction's offset, else 0
     * @param bound  the bound index of a type parameter bound target or the type argument index of a cast or call, else 0
     * @param path   the type path in ASM's {@code TypePath} string form, empty for the whole type
     */
    public record TypeAnnotation(int target, int index, int bound, String path, Annotation annotation) {

        /**
         * Whether the type is used inside the method's body and not in its signature.
         */
        public boolean inCode() {
            return target >= 0x40;
        }

    }

    public record TypeValue(String descriptor) implements Named {

        private static String binary(String descriptor) {
            return descriptor.startsWith("L") && descriptor.endsWith(";")
                    ? descriptor.substring(1, descriptor.length() - 1).replace('/', '.')
                    : descriptor;
        }

        /**
         * The class's binary name. A primitive or an array stays a descriptor.
         */
        @Override
        public String name() {
            return binary(descriptor);
        }

    }

    public record EnumValue(String descriptor, String name) implements Named { }

}
