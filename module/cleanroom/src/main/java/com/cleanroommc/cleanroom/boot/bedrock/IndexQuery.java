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

import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * A search over every source's classes that loads none of them. It starts from {@link SourceIndex#classes()} or
 * {@link SourceIndex#annotated(Class)}, narrows through its filters, and runs once a terminal such as {@link #forEach}
 * or {@link #list} asks for matches.
 * <p>
 * It finds what this launch can load:
 * <ul>
 *     <li>a class several sources hold is found once, in the source it loads from, see {@link #everyCopy}</li>
 *     <li>classes and members whose {@code @SideOnly} names the other side are left out, see {@link #everySide}</li>
 *     <li>sources whose mods Cleanroom skips are left out, see {@link #everySource}</li>
 * </ul>
 * Matches come by source in {@link SourceIndex#sources()} order, then by class name.
 *
 * @param <M> what it finds
 * @param <Q> the query's own type. A query never changes, and every filter returns a new one
 */
public abstract sealed class IndexQuery<M, Q extends IndexQuery<M, Q>> implements Iterable<M> permits ClassQuery,
        AnnotationQuery {

    final SourceIndex index;
    final Scope<M> scope;

    IndexQuery(SourceIndex index, Scope<M> scope) {
        this.index = index;
        this.scope = scope;
    }

    /**
     * Only classes the source holds. Calling this or {@link #of} again adds sources.
     */
    public Q in(SourceScan source) {
        return with(scope.in(Set.of(source.source())));
    }

    /**
     * Only classes in the source that declares the mod. An id nothing declares finds nothing.
     */
    public Q of(String modId) {
        SourceScan source = index.mods().source(modId);
        return source == null ? with(scope.in(Set.of())) : in(source);
    }

    /**
     * Only classes in the package or below it. Calling it again adds packages.
     *
     * @param name such as {@code com.example.items}
     */
    public Q under(String name) {
        return with(scope.under(name.replace('.', '/') + "/"));
    }

    /**
     * Only matches the filter keeps. Several filters all have to.
     */
    public Q where(Predicate<? super M> filter) {
        return with(scope.where(filter));
    }

    /**
     * Also classes that never load, because another source holds the same one or a binary patch removes them.
     */
    public Q everyCopy() {
        return with(scope.widen(true, false, false));
    }

    /**
     * Also classes and members {@code @SideOnly} keeps on the other side.
     */
    public Q everySide() {
        return with(scope.widen(false, true, false));
    }

    /**
     * Also sources whose mods Cleanroom skips, see {@link DeclaredMods#skipped}.
     */
    public Q everySource() {
        return with(scope.widen(false, false, true));
    }

    public Stream<M> stream() {
        List<SourceIndex.Held> searched = index.held()
                .stream()
                .filter(held -> scope.sources == null || scope.sources.contains(held.scan().source()))
                .filter(held -> scope.everySource || !index.mods().skipped(held.scan().source()))
                .toList();
        return search(searched).filter(scope.where);
    }

    public List<M> list() {
        return stream().toList();
    }

    public Optional<M> first() {
        return stream().findFirst();
    }

    /**
     * Whether it finds anything.
     */
    public boolean any() {
        return stream().findAny().isPresent();
    }

    @Override
    public Iterator<M> iterator() {
        return stream().iterator();
    }

    /**
     * The same query with another scope.
     */
    abstract Q with(Scope<M> scope);

    /**
     * Every match in the sources, before {@link #where} filters them.
     */
    abstract Stream<M> search(List<SourceIndex.Held> searched);

    /**
     * The class at {@code at}, or null when a filter leaves it out.
     */
    @Nullable
    ClassMatch match(SourceIndex.Held held, int at) {
        String stored = held.code().classes().get(at);
        if (!scope.everyCopy && !index.loads(held, at, stored)) {
            return null;
        }
        if (!scope.packages.isEmpty()) {
            String named = index.named(stored);
            if (scope.packages.stream().noneMatch(named::startsWith)) {
                return null;
            }
        }
        ClassMatch match = new ClassMatch(index, held, at, stored);
        if (!scope.everySide && held.code().hasAnnotation(at, SourceIndex.SIDE_ONLY)) {
            ClassInfo info = match.info();
            if (info != null && !index.loadsHere(info.annotation(SourceIndex.SIDE_ONLY))) {
                return null;
            }
        }
        return match;
    }

    boolean keeps(ClassInfo.Member member) {
        return scope.everySide || index.loadsHere(member.annotation(SourceIndex.SIDE_ONLY));
    }

    /**
     * What the filters every query shares have narrowed it to.
     *
     * @param sources  null for every source
     * @param packages internal names ending with {@code /}, empty for every package
     */
    record Scope<M>(@Nullable Set<Source> sources,
            List<String> packages,
            Predicate<M> where,
            boolean everyCopy,
            boolean everySide,
            boolean everySource) {

        static <M> Scope<M> all() {
            return new Scope<>(null, List.of(), _ -> true, false, false, false);
        }

        /**
         * @return {@code list} with {@code added} at its end
         */
        static <T> List<T> append(List<T> list, T added) {
            return Stream.concat(list.stream(), Stream.of(added)).toList();
        }

        Scope<M> in(Set<Source> added) {
            Set<Source> all = sources == null
                    ? added
                    : Stream.concat(sources.stream(), added.stream()).collect(Collectors.toUnmodifiableSet());
            return new Scope<>(all, packages, where, everyCopy, everySide, everySource);
        }

        Scope<M> under(String name) {
            return new Scope<>(sources, append(packages, name), where, everyCopy, everySide, everySource);
        }

        Scope<M> where(Predicate<? super M> filter) {
            return new Scope<>(sources, packages, where.and(filter), everyCopy, everySide, everySource);
        }

        Scope<M> widen(boolean copies, boolean sides, boolean skipped) {
            return new Scope<>(sources, packages, where, everyCopy || copies, everySide || sides,
                    everySource || skipped);
        }

    }

}
