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

import com.cleanroommc.cleanroom.boot.bedrock.AnnotationMatch.Target;

import org.jspecify.annotations.Nullable;

import java.lang.annotation.ElementType;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Finds where an annotation is, from {@link SourceIndex#annotated(Class)}.
 *
 * <pre>{@code
 * for (AnnotationMatch found : index.annotated(Plugin.class).onClasses()) {
 *     plugins.add(found.type().construct(IPlugin.class));
 * }
 * }</pre>
 *
 * It looks everywhere until a filter such as {@link #onClasses} names a place, and several of those add up. An annotation
 * nested in another one, as a repeated annotation is, counts where the outer one is. A class's matches come in the order
 * class, record components, fields, methods.
 */
public final class AnnotationQuery extends IndexQuery<AnnotationMatch, AnnotationQuery> {

    private final String descriptor;
    /**
     * Empty for everywhere
     */
    private final Set<ElementType> places;

    AnnotationQuery(SourceIndex index, String descriptor) {
        this(index, Scope.all(), descriptor, Set.of());
    }

    private AnnotationQuery(SourceIndex index, Scope<AnnotationMatch> scope, String descriptor,
            Set<ElementType> places) {
        super(index, scope);
        this.descriptor = descriptor;
        this.places = places;
    }

    /**
     * On classes and interfaces, and on packages, whose class is their {@code package-info}.
     */
    public AnnotationQuery onClasses() {
        return on(ElementType.TYPE);
    }

    public AnnotationQuery onFields() {
        return on(ElementType.FIELD);
    }

    /**
     * On methods and constructors.
     */
    public AnnotationQuery onMethods() {
        return on(ElementType.METHOD);
    }

    /**
     * On the parameters of methods and constructors.
     */
    public AnnotationQuery onParameters() {
        return on(ElementType.PARAMETER);
    }

    public AnnotationQuery onRecordComponents() {
        return on(ElementType.RECORD_COMPONENT);
    }

    /**
     * On the use of a type, in a signature or inside a method.
     */
    public AnnotationQuery onTypeUses() {
        return on(ElementType.TYPE_USE);
    }

    @Override
    AnnotationQuery with(Scope<AnnotationMatch> scope) {
        return new AnnotationQuery(index, scope, descriptor, places);
    }

    @Override
    Stream<AnnotationMatch> search(List<SourceIndex.Held> searched) {
        return searched.stream().flatMap(held -> held.code().annotatedBy(descriptor).stream().boxed().flatMap(at -> {
            ClassMatch type = match(held, at);
            return type == null ? Stream.empty() : new Visit(type).matches().stream();
        }));
    }

    private AnnotationQuery on(ElementType place) {
        Set<ElementType> added = EnumSet.of(place);
        added.addAll(places);
        return new AnnotationQuery(index, scope, descriptor, added);
    }

    private final class Visit {

        private final ClassMatch type;
        private final List<AnnotationMatch> out = new ArrayList<>();

        Visit(ClassMatch type) {
            this.type = type;
        }

        List<AnnotationMatch> matches() {
            ClassInfo info = type.info();
            if (info == null) {
                return out;
            }
            visit(ElementType.TYPE, new Target.OnClass(), info.annotations(), info.typeAnnotations());
            for (ClassInfo.Member component : info.recordComponents()) {
                visit(ElementType.RECORD_COMPONENT, new Target.OnRecordComponent(component), component.annotations(),
                        component.typeAnnotations());
            }
            for (ClassInfo.Member field : info.fields()) {
                if (keeps(field)) {
                    visit(ElementType.FIELD, new Target.OnField(field), field.annotations(), field.typeAnnotations());
                }
            }
            for (ClassInfo.Member method : info.methods()) {
                if (keeps(method)) {
                    visit(ElementType.METHOD, new Target.OnMethod(method), method.annotations(),
                            method.typeAnnotations());
                    for (int i = 0; i < method.parameters().size(); i++) {
                        for (ClassInfo.Annotation annotation : method.parameters().get(i)) {
                            visit(ElementType.PARAMETER, new Target.OnParameter(method, i), annotation, null);
                        }
                    }
                }
            }
            return out;
        }

        private void visit(ElementType place, Target target, List<ClassInfo.Annotation> annotations,
                List<ClassInfo.TypeAnnotation> typeAnnotations) {
            for (ClassInfo.Annotation annotation : annotations) {
                visit(place, target, annotation, null);
            }
            for (ClassInfo.TypeAnnotation annotation : typeAnnotations) {
                visit(ElementType.TYPE_USE, new Target.OnTypeUse(target.member(), annotation), annotation.annotation(),
                        null);
            }
        }

        private void visit(ElementType place, Target target, ClassInfo.Annotation annotation,
                ClassInfo.@Nullable Annotation outermost) {
            if (!places.isEmpty() && !places.contains(place)) {
                return;
            }
            if (annotation.descriptor().equals(descriptor)) {
                out.add(new AnnotationMatch(type, target, annotation, outermost));
            }
            ClassInfo.Annotation outer = outermost == null ? annotation : outermost;
            for (ClassInfo.Annotation nested : annotation.nested()) {
                visit(place, target, nested, outer);
            }
        }

    }

}
