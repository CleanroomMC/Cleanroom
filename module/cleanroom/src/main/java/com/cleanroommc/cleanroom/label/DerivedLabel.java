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

import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;

import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * A set operation over labels, or a view pinned to one {@link LabelIndex}. Each evaluation uses a single index, and a
 * pinned view keeps its own.
 */
abstract sealed class DerivedLabel<T> implements LabelView<T> permits DerivedLabel.Combined, DerivedLabel.Pinned {

    private DerivedLabel() { }

    private static <T> boolean hasOf(LabelView<T> view, LabelIndex<T> index, T element) {
        return switch (view) {
            case Label<T> label -> index.has(label, element);
            case DerivedLabel<T> derived -> derived.hasIn(index, element);
        };
    }

    private static <T> Obj2ObjOrderedMap<String, T> elementsOf(LabelIndex<T> index, LabelView<T> view) {
        return switch (view) {
            case Label<T> label -> index.elements(label);
            case DerivedLabel<T> derived -> derived.elementsIn(index);
        };
    }

    abstract boolean hasIn(LabelIndex<T> index, T element);

    abstract Obj2ObjOrderedMap<String, T> elementsIn(LabelIndex<T> index);

    record Cached<T>(LabelIndex<T> index,
            Obj2ObjOrderedMap<String, T> byName,
            List<T> elements,
            LabelableImpl.Lookup<T> lookup) { }

    static final class Combined<T> extends DerivedLabel<T> {

        final LabelEntry.Op operation;
        final LabelView<T> left;
        final LabelView<T> right;
        private final @Nullable LabelIndex<T> pinned;

        private volatile @Nullable Cached<T> cached;

        Combined(LabelEntry.Op operation, LabelView<T> left, LabelView<T> right) {
            this(operation, left, right, null);
        }

        private Combined(LabelEntry.Op operation, LabelView<T> left, LabelView<T> right,
                @Nullable LabelIndex<T> pinned) {
            if (left.labelable() != right.labelable()) {
                throw new IllegalArgumentException(right + " belongs to " + right.labelable() + ", not "
                                + left.labelable());
            }
            this.operation = operation;
            this.left = left;
            this.right = right;
            this.pinned = pinned;
        }

        @Override
        public Labelable<T> labelable() {
            return left.labelable();
        }

        @Override
        public boolean has(T element) {
            return hasIn(index(), element);
        }

        @Override
        public List<T> get() {
            return cached(index()).elements();
        }

        @Override
        public LabelView<T> in(LabelIndex<T> index) {
            LabelableImpl.checkOwner(impl(), index.labelable(), this);
            return new Combined<>(operation, left, right, index);
        }

        @Override
        public String toString() {
            return operation.key + "(" + left + ", " + right + ")";
        }

        @Override
        boolean hasIn(LabelIndex<T> index, T element) {
            return switch (operation) {
                case UNION -> hasOf(left, index, element) || hasOf(right, index, element);
                case INTERSECT -> hasOf(left, index, element) && hasOf(right, index, element);
                case DIFFERENCE -> !cached(index).lookup().of(element).isEmpty();
            };
        }

        @Override
        Obj2ObjOrderedMap<String, T> elementsIn(LabelIndex<T> index) {
            return cached(index).byName();
        }

        private Cached<T> cached(LabelIndex<T> index) {
            Cached<T> last = cached;
            if (last != null && last.index() == index) {
                return last;
            }
            LabelableImpl<T> owner = impl();
            Obj2ObjOrderedMap<String, T> byName = LabelResolver.combine(owner, operation, elementsOf(index, left),
                    elementsOf(index, right));
            LabelableImpl.Layout<T> layout = owner.layout();
            byName.forEach((name, element) -> layout.add(name, element, 0));
            Cached<T> built = new Cached<>(index, byName, byName.valueStream().toList(),
                    layout.build(new OrdinalSet.Interner<>(owner)));
            if (pinned == null) {
                cached = built;
            }
            return built;
        }

        private LabelableImpl<T> impl() {
            return (LabelableImpl<T>) left.labelable();
        }

        private LabelIndex<T> index() {
            return pinned != null ? pinned : impl().live();
        }

    }

    /**
     * A label that always reads from the same {@link LabelIndex}.
     */
    static final class Pinned<T> extends DerivedLabel<T> {

        final Label<T> label;
        private final LabelIndex<T> index;

        Pinned(Label<T> label, LabelIndex<T> index) {
            this.label = label;
            this.index = index;
        }

        @Override
        public Labelable<T> labelable() {
            return label.labelable();
        }

        @Override
        public boolean has(T element) {
            return index.has(label, element);
        }

        @Override
        public List<T> get() {
            return index.values(label);
        }

        @Override
        public LabelView<T> in(LabelIndex<T> next) {
            return label.in(next);
        }

        @Override
        public String toString() {
            return label.toString();
        }

        @Override
        boolean hasIn(LabelIndex<T> ignored, T element) {
            return index.has(label, element);
        }

        @Override
        Obj2ObjOrderedMap<String, T> elementsIn(LabelIndex<T> ignored) {
            return index.elements(label);
        }

    }

}
