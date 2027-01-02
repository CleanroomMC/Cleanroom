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

import com.cleanroommc.cleanroom.strata.merge.LayeredValue;
import com.cleanroommc.cleanroom.util.Named;
import com.cleanroommc.cleanroom.util.Namespaced;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * One decoded label file or contribution layer. Applies {@code values}, narrows by each {@code retain} step, then
 * removes each {@code remove} step over what lower layers built.
 */
public final class LabelEntry<T> implements LayeredValue<LabelEntry.Value<T>> {

    private final boolean replace;
    private final List<Value<T>> values;
    private final List<Value<T>> retain;
    private final List<Value<T>> remove;
    private final long stamp;

    LabelEntry(boolean replace, List<Value<T>> values, List<Value<T>> retain, List<Value<T>> remove, long stamp) {
        this.replace = replace;
        this.values = List.copyOf(values);
        this.retain = List.copyOf(retain);
        this.remove = List.copyOf(remove);
        this.stamp = stamp;
    }

    public static <T> Builder<T> builder(Labelable<T> labelable) {
        return new Builder<>((LabelableImpl<T>) labelable);
    }

    @Override
    public boolean replace() {
        return replace;
    }

    public List<Value<T>> values() {
        return values;
    }

    public List<Value<T>> retain() {
        return retain;
    }

    public List<Value<T>> remove() {
        return remove;
    }

    long stamp() {
        return stamp;
    }

    enum Op {

        UNION("union"),
        INTERSECT("intersect"),
        DIFFERENCE("difference");

        final String key;

        Op(String key) {
            this.key = key;
        }

    }

    /**
     * A value in a label entry. It contains elements, a reference, a query, an NBT test or an expression.
     */
    sealed interface Value<T> extends Named permits Elements, Ref, Query, Tested, Expr { }

    record Elements<T>(String name, List<T> elements, List<String> names, boolean exact, boolean first)
            implements Value<T> {

        Elements {
            elements = List.copyOf(elements);
            names = List.copyOf(names);
        }

        static <T> Elements<T> of(String name, List<T> elements, List<String> names) {
            return new Elements<>(name, elements, names, false, false);
        }

    }

    record Ref<T>(Namespaced target, boolean required) implements Value<T> {

        @Override
        public String name() {
            return "#" + target;
        }

    }

    record Query<T>(LabelQuery query) implements Value<T> {

        @Override
        public String name() {
            return "#" + query;
        }

    }

    record Tested<T>(Value<T> base, NbtTest test) implements Value<T> {

        @Override
        public String name() {
            return base.name() + test;
        }

    }

    record Expr<T>(Op op, List<Value<T>> operands) implements Value<T> {

        Expr {
            operands = List.copyOf(operands);
        }

        @Override
        public String name() {
            List<String> parts = new ArrayList<>(operands.size());
            for (Value<T> operand : operands) {
                parts.add(operand.name());
            }
            return op.key + "(" + String.join(", ", parts) + ")";
        }

    }

    public static final class Builder<T> {

        private final LabelableImpl<T> owner;
        private final List<Value<T>> values = new ArrayList<>();
        private final List<Value<T>> retain = new ArrayList<>();
        private final List<Value<T>> remove = new ArrayList<>();

        private boolean replace;
        private long stamp = -1;

        private Builder(LabelableImpl<T> owner) {
            this.owner = owner;
        }

        @SafeVarargs
        public final Builder<T> add(T... elements) {
            for (T element : elements) {
                values.add(owner.valueOf(element));
            }
            return this;
        }

        /**
         * Adds {@code element} qualified by an item {@link NbtTest}.
         */
        public Builder<T> add(T element, NbtTest test) {
            values.add(owner.testedValue(element, test));
            return this;
        }

        public Builder<T> addAll(Collection<? extends T> elements) {
            for (T element : elements) {
                values.add(owner.valueOf(element));
            }
            return this;
        }

        @SafeVarargs
        public final Builder<T> include(LabelView<T>... views) {
            for (LabelView<T> view : views) {
                values.add(valueOf(view, true));
            }
            return this;
        }

        public Builder<T> includeIfPresent(Label<T> label) {
            values.add(valueOf(label, false));
            return this;
        }

        public Builder<T> includeMatching(String pattern) {
            values.add(new Query<>(LabelQuery.parse(pattern)));
            return this;
        }

        @SafeVarargs
        public final Builder<T> retain(LabelView<T>... views) {
            for (LabelView<T> view : views) {
                retain.add(valueOf(view, true));
            }
            return this;
        }

        public Builder<T> retainMatching(String pattern) {
            retain.add(new Query<>(LabelQuery.parse(pattern)));
            return this;
        }

        @SafeVarargs
        public final Builder<T> remove(T... elements) {
            for (T element : elements) {
                remove.add(owner.valueOf(element));
            }
            return this;
        }

        /**
         * Takes out what {@code element} with {@code test} matches.
         */
        public Builder<T> remove(T element, NbtTest test) {
            remove.add(owner.testedValue(element, test));
            return this;
        }

        @SafeVarargs
        public final Builder<T> remove(LabelView<T>... views) {
            for (LabelView<T> view : views) {
                remove.add(valueOf(view, false));
            }
            return this;
        }

        public Builder<T> removeMatching(String pattern) {
            remove.add(new Query<>(LabelQuery.parse(pattern)));
            return this;
        }

        public Builder<T> removeAll(Collection<? extends T> elements) {
            for (T element : elements) {
                remove.add(owner.valueOf(element));
            }
            return this;
        }

        public Builder<T> replace() {
            replace = true;
            return this;
        }

        /**
         * Inserts {@code element} at the front of lower layers.
         */
        public Builder<T> first(T element) {
            Elements<T> base = owner.valueOf(element);
            values.add(new Elements<>(base.name(), base.elements(), base.names(), false, true));
            return this;
        }

        /**
         * Removes only the exact canonical element, leaving narrower variants.
         */
        public Builder<T> removeExactly(T element) {
            Elements<T> base = owner.valueOf(element);
            remove.add(new Elements<>(base.name(), base.elements(), base.names(), true, false));
            return this;
        }

        /**
         * Records the write count included in this entry.
         */
        public Builder<T> stamp(long stamp) {
            this.stamp = stamp;
            return this;
        }

        public LabelEntry<T> build() {
            return new LabelEntry<>(replace, values, retain, remove, stamp);
        }

        private Value<T> valueOf(LabelView<T> view, boolean required) {
            LabelableImpl.checkOwner(owner, view.labelable(), view);
            return switch (view) {
                case Label<T> label -> new Ref<>(label.id(), required);
                case DerivedLabel.Pinned<T> pinned -> new Ref<>(pinned.label.id(), required);
                case DerivedLabel.Combined<T> combined ->
                        new Expr<>(combined.operation, List.of(valueOf(combined.left, required), valueOf(combined.right,
                                                required)));
            };
        }

    }

}
