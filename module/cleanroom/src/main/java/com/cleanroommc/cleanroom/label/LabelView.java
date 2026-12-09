/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.label;

import org.jspecify.annotations.Nullable;

import java.util.AbstractSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * A queryable set of one {@link Labelable}'s elements: either a named {@link Label} handle or a lazy set expression
 * built with {@link #union}, {@link #intersect}, or {@link #minus}.
 * {@snippet lang = java:
 * LabelView<ItemStack> plain = METALS.union(GEMS).minus(ALLOYS);
 * if (plain.has(stack)) { ... }
 * }
 */
public sealed interface LabelView<T> extends Iterable<T>, Supplier<List<T>> permits Label, DerivedLabel {

    Labelable<T> labelable();

    boolean has(T element);

    /**
     * Immutable elements in merged order. Elements may be shared templates, so copy before mutating.
     */
    @Override
    List<T> get();

    default int size() {
        return get().size();
    }

    default boolean isEmpty() {
        return size() == 0;
    }

    default @Nullable T first() {
        List<T> elements = get();
        return elements.isEmpty() ? null : elements.getFirst();
    }

    default Stream<T> stream() {
        return get().stream();
    }

    @Override
    default Iterator<T> iterator() {
        return get().iterator();
    }

    /**
     * Evaluates this view consistently against a single {@link LabelIndex} generation.
     */
    LabelView<T> in(LabelIndex<T> index);

    /**
     * Elements held by either view, dropping narrower elements already covered by another.
     */
    default LabelView<T> union(LabelView<T> other) {
        return new DerivedLabel.Combined<>(LabelEntry.Op.UNION, this, other);
    }

    /**
     * Elements held by both views, in this view's order.
     */
    default LabelView<T> intersect(LabelView<T> other) {
        return new DerivedLabel.Combined<>(LabelEntry.Op.INTERSECT, this, other);
    }

    /**
     * Elements held by this view and not by {@code other}, in this view's order.
     */
    default LabelView<T> minus(LabelView<T> other) {
        return new DerivedLabel.Combined<>(LabelEntry.Op.DIFFERENCE, this, other);
    }

    /**
     * A live, unmodifiable {@link Set} view backed by {@link #has}.
     */
    default Set<T> asSet() {
        LabelView<T> view = this;
        return new AbstractSet<>() {

            @Override
            public boolean contains(Object element) {
                return labelable().type().isInstance(element) && view.has(labelable().type().cast(element));
            }

            @Override
            public Iterator<T> iterator() {
                return view.iterator();
            }

            @Override
            public int size() {
                return view.size();
            }

        };
    }

}
