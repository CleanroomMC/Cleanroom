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

import java.lang.annotation.Annotation;
import java.lang.classfile.ClassFile;
import java.util.BitSet;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * Finds classes, from {@link SourceIndex#classes()}. A class has to meet every condition.
 *
 * <pre>{@code
 * index.classes().subtypesOf(IBauble.class).concrete().forEach(found -> log(found.name()));
 * }</pre>
 *
 * Every name can be binary or internal. Production holds Minecraft's classes under obfuscated names, and a condition on
 * a class finds it under both.
 */
public final class ClassQuery extends IndexQuery<ClassMatch, ClassQuery> {

    /**
     * Each answers for one search, so a condition that reads the whole index does it once per search
     */
    private final List<Supplier<Function<SourceIndex.Held, BitSet>>> conditions;
    private final List<Function<CodeIndex, BitSet>> usesConditions;

    ClassQuery(SourceIndex index) {
        this(index, Scope.all(), List.of(), List.of());
    }

    private ClassQuery(SourceIndex index, Scope<ClassMatch> scope,
            List<Supplier<Function<SourceIndex.Held, BitSet>>> conditions,
            List<Function<CodeIndex, BitSet>> usesConditions) {
        super(index, scope);
        this.conditions = conditions;
        this.usesConditions = usesConditions;
    }

    private static boolean holds(List<ClassInfo.Annotation> annotations, String descriptor) {
        return annotations.stream()
                .anyMatch(annotation -> annotation.descriptor().equals(descriptor)
                        || holds(annotation.nested(), descriptor));
    }

    /**
     * The classes that meet every condition the scan recorded enough for.
     */
    private static BitSet recorded(SourceIndex.Held held, List<Function<SourceIndex.Held, BitSet>> conditions) {
        BitSet found = new BitSet();
        found.set(0, held.code().classes().size());
        conditions.forEach(condition -> found.and(condition.apply(held)));
        return found;
    }

    /**
     * Only classes that extend or implement the type, directly or through other classes the sources hold. The type itself
     * is left out, and links through classes no source holds, such as the JDK's, aren't followed.
     */
    public ClassQuery subtypesOf(Class<?> type) {
        return subtypesOf(type.getName());
    }

    public ClassQuery subtypesOf(String type) {
        return subtypes(type, true);
    }

    /**
     * Only classes that name the type as their superclass or in their {@code implements} clause.
     */
    public ClassQuery directSubtypesOf(Class<?> type) {
        return directSubtypesOf(type.getName());
    }

    public ClassQuery directSubtypesOf(String type) {
        return subtypes(type, false);
    }

    /**
     * Only classes with the annotation on themselves, or inside another one there, as a repeated annotation is.
     * {@link SourceIndex#annotated} finds the ones on members.
     */
    public ClassQuery annotatedWith(Class<? extends Annotation> type) {
        return annotatedWith(type.getName());
    }

    public ClassQuery annotatedWith(String type) {
        String descriptor = SourceIndex.descriptor(type);
        return condition(() -> held -> held.code().annotatedBy(descriptor)).where(found -> {
            ClassInfo info = found.info();
            return info != null && holds(info.annotations(), descriptor);
        });
    }

    /**
     * Only classes that aren't interfaces or abstract.
     */
    public ClassQuery concrete() {
        return where(found -> {
            ClassInfo.Header header = found.header();
            return header != null && (header.access() & (ClassFile.ACC_INTERFACE | ClassFile.ACC_ABSTRACT)) == 0;
        });
    }

    /**
     * Only classes whose code, members or their descriptors name the type.
     * <p>
     * The first condition of this kind reads the classes again, see {@link SourceIndex#uses(SourceScan)}. Name the
     * sources with {@link #in} or {@link #of} where they are known.
     */
    public ClassQuery referencing(Class<?> type) {
        return referencing(type.getName());
    }

    public ClassQuery referencing(String type) {
        return usesCondition(code -> either(type, name -> code.referencing(name)));
    }

    /**
     * Only classes whose code uses any field or method of the type, see {@link #referencing}.
     */
    public ClassQuery using(String owner) {
        return using(owner, null, null);
    }

    public ClassQuery using(String owner, String name) {
        return using(owner, Objects.requireNonNull(name), null);
    }

    /**
     * Only classes whose code uses the field or method, see {@link #referencing}. Member names and descriptors match as
     * the class files hold them, so production mods name Minecraft's members by SRG name.
     *
     * @param owner      the class the code names, which can inherit the member
     * @param descriptor such as {@code (I)V}, null for any
     */
    public ClassQuery using(String owner, @Nullable String name, @Nullable String descriptor) {
        return usesCondition(code -> either(owner, type -> code.using(type, name, descriptor)));
    }

    /**
     * Only classes with {@code text} as a whole string literal, see {@link #referencing}.
     */
    public ClassQuery mentioning(String text) {
        return usesCondition(code -> code.mentioning(text));
    }

    @Override
    ClassQuery with(Scope<ClassMatch> scope) {
        return new ClassQuery(index, scope, conditions, usesConditions);
    }

    @Override
    Stream<ClassMatch> search(List<SourceIndex.Held> searched) {
        List<Function<SourceIndex.Held, BitSet>> recorded = conditions.stream().map(Supplier::get).toList();
        if (!usesConditions.isEmpty()) {
            index.readUses(searched.stream().filter(held -> !recorded(held, recorded).isEmpty()).toList());
        }
        return searched.stream().flatMap(held -> {
            BitSet found = recorded(held, recorded);
            if (!usesConditions.isEmpty() && !found.isEmpty()) {
                CodeIndex uses = index.uses(held);
                usesConditions.forEach(condition -> found.and(condition.apply(uses)));
            }
            return found.stream().mapToObj(at -> match(held, at)).filter(Objects::nonNull);
        });
    }

    private ClassQuery subtypes(String type, boolean indirect) {
        return condition(() -> {
            List<BitSet> found = index.subtypes(type, indirect);
            return held -> found.get(held.place());
        });
    }

    private ClassQuery condition(Supplier<Function<SourceIndex.Held, BitSet>> condition) {
        return new ClassQuery(index, scope, Scope.append(conditions, condition), usesConditions);
    }

    private ClassQuery usesCondition(Function<CodeIndex, BitSet> condition) {
        return new ClassQuery(index, scope, conditions, Scope.append(usesConditions, condition));
    }

    private BitSet either(String type, Function<String, BitSet> search) {
        String internal = type.replace('.', '/');
        String stored = index.stored(internal);
        BitSet found = search.apply(internal);
        if (!stored.equals(internal)) {
            found.or(search.apply(stored));
        }
        return found;
    }

}
