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

import com.cleanroommc.cleanroom.util.Namespaced;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjCursor;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;

/**
 * One immutable baked generation of a {@link Labelable}, safe to read from any thread.
 * Canonical names for plain elements are derived on demand from {@link Labelable#name} rather than retained in
 * memory; only NBT-tested elements keep their canonical name overlay.
 */
public final class LabelIndex<T> {

    private final LabelableImpl<T> owner;
    private final Obj2ObjOrderedMap<Namespaced, Label<T>> labels;
    private final List<T>[] values;
    private final LabelableImpl.Lookup<T> lookup;
    private final Map<Label<T>, Tested<T>> tested;
    private final Map<Namespaced, List<T>> trimmed;
    private final Map<Namespaced, List<String>> trimmedTestedNames;
    private final List<String> problems;
    private final long stamp;

    @SuppressWarnings("unchecked")
    LabelIndex(LabelableImpl<T> owner, Obj2ObjOrderedMap<Namespaced, Obj2ObjOrderedMap<String, T>> resolved,
            Obj2ObjMap<Namespaced, Obj2ObjOrderedMap<String, T>> trimmed, List<String> problems, long stamp) {
        this.owner = owner;
        this.problems = List.copyOf(problems);
        this.stamp = stamp;
        Obj2ObjOrderedMap<Namespaced, Label<T>> labels = Obj2ObjMap.linked(resolved.size());
        int size = 0;
        for (Namespaced id : resolved.asMap().keySet()) {
            Label<T> label = owner.label(id);
            labels.put(id, label);
            size = Math.max(size, label.ordinal() + 1);
        }
        this.values = new List[size];
        LabelableImpl.Layout<T> layout = owner.layout();
        Obj2ObjMap<Label<T>, Tested<T>> tested = Obj2ObjMap.identity();
        resolved.forEach((id, elements) -> {
            Label<T> label = labels.get(id);
            values[label.ordinal()] = elements.valueStream().toList();
            elements.forEach((name, element) -> layout.add(name, element, label.ordinal()));
            if (owner.tests() && hasAnyTested(elements)) {
                tested.put(label, Tested.of(elements));
            }
        });
        this.tested = Map.copyOf(tested.asMap());
        this.labels = labels;
        if (trimmed.isEmpty()) {
            this.trimmed = Map.of();
            this.trimmedTestedNames = Map.of();
        } else {
            Obj2ObjMap<Namespaced, List<T>> trims = Obj2ObjMap.create(trimmed.size());
            Obj2ObjMap<Namespaced, List<String>> trimTested = null;
            for (Map.Entry<Namespaced, Obj2ObjOrderedMap<String, T>> entry : trimmed.asMap().entrySet()) {
                Namespaced id = entry.getKey();
                Obj2ObjOrderedMap<String, T> elements = entry.getValue();
                trims.put(id, elements.valueStream().toList());
                if (owner.tests() && hasAnyTested(elements)) {
                    if (trimTested == null) {
                        trimTested = Obj2ObjMap.create();
                    }
                    trimTested.put(id, elements.keyStream().toList());
                }
            }
            this.trimmed = Map.copyOf(trims.asMap());
            this.trimmedTestedNames = trimTested == null ? Map.of() : Map.copyOf(trimTested.asMap());
        }
        this.lookup = layout.build(new OrdinalSet.Interner<>(owner));
    }

    static <T> LabelIndex<T> empty(LabelableImpl<T> owner) {
        return new LabelIndex<>(owner, Obj2ObjMap.linked(), Obj2ObjMap.of(), List.of(), -1);
    }

    private static boolean hasAnyTested(Obj2ObjOrderedMap<String, ?> elements) {
        return elements.keyStream().anyMatch(ItemSupport::isTested);
    }

    public Labelable<T> labelable() {
        return owner;
    }

    public boolean has(Label<T> label, T element) {
        return lookup.has(element, check(label));
    }

    public Set<Label<T>> of(T element) {
        return lookup.of(element);
    }

    public List<T> values(Label<T> label) {
        return current(baked(label));
    }

    public List<T> plain(Label<T> label) {
        Tested<T> split = tested.get(check(label));
        return split == null ? values(label) : current(split.plain());
    }

    public Obj2ObjOrderedMap<String, T> tested(Label<T> label) {
        Tested<T> split = tested.get(check(label));
        if (split == null) {
            return Obj2ObjOrderedMap.of();
        }
        UnaryOperator<T> refresh = owner.current();
        if (refresh == null) {
            return split.examples();
        }
        Obj2ObjOrderedMap.Builder<String, T> out = Obj2ObjOrderedMap.builder(split.examples().size());
        split.examples().forEach((name, element) -> out.put(name, refresh.apply(element)));
        return out.build();
    }

    public @Nullable String test(Label<T> label, T element) {
        if (!tested.containsKey(check(label)) || lookup.plain(element).has(label)) {
            return null;
        }
        return lookup.test(element, label);
    }

    public boolean tests(Label<T> label, T element) {
        return tested.containsKey(check(label)) && lookup.test(element, label) != null;
    }

    public boolean isEmpty(Label<T> label) {
        return size(label) == 0;
    }

    public int size(Label<T> label) {
        return baked(label).size();
    }

    public boolean isDefined(Label<T> label) {
        return labels.containsKey(check(label).id());
    }

    public List<T> trimmed(Label<T> label) {
        return current(trimmed.getOrDefault(check(label).id(), List.of()));
    }

    public Set<Namespaced> labels() {
        return Collections.unmodifiableSet(labels.asMap().keySet());
    }

    /**
     * Canonical names per label in merged order, derived on demand for plain elements.
     */
    public Obj2ObjOrderedMap<Namespaced, List<String>> names() {
        Obj2ObjOrderedMap.Builder<Namespaced, List<String>> out = Obj2ObjOrderedMap.builder(labels.size());
        labels.forEach((id, label) -> out.put(id, namesOf(label)));
        return out.build();
    }

    private List<String> names(List<T> elements) {
        List<String> out = new ArrayList<>(elements.size());
        for (T element : elements) {
            out.add(owner.name(element));
        }
        return List.copyOf(out);
    }

    public List<String> problems() {
        return problems;
    }

    public long stamp() {
        return stamp;
    }

    @Override
    public String toString() {
        return "LabelIndex[" + owner + ", " + labels.size() + " labels]";
    }

    Set<String> labelNames(T element) {
        return lookup.of(element).names();
    }

    OrdinalSet<T> ordinalSet(T element) {
        return lookup.of(element);
    }

    boolean hasTested(Label<T> label) {
        return tested.containsKey(check(label));
    }

    boolean hasSpecialNbtTest(Label<T> label) {
        Tested<T> split = tested.get(check(label));
        return split != null && split.specialKeys();
    }

    List<String> namesOf(Label<T> label) {
        Tested<T> split = tested.get(check(label));
        return split != null ? split.names() : names(baked(label));
    }

    Obj2ObjOrderedMap<Namespaced, Synced> synced() {
        Obj2ObjOrderedMap<Namespaced, Synced> out = Obj2ObjMap.linked(labels.size());
        labels.forEach((id, label) -> {
            List<String> trimNames = trimmedTestedNames.get(id);
            if (trimNames == null) {
                trimNames = names(trimmed.getOrDefault(id, List.of()));
            }
            out.put(id, new Synced(namesOf(label), trimNames));
        });
        return out;
    }

    Obj2ObjOrderedMap<String, T> elements(Label<T> label) {
        List<T> elements = values(label);
        List<String> names = namesOf(label);
        Obj2ObjOrderedMap<String, T> out = Obj2ObjMap.linked(elements.size());
        for (int i = 0; i < elements.size(); i++) {
            out.put(names.get(i), elements.get(i));
        }
        return out;
    }

    /**
     * Returns the baked elements before applying the owner's {@code current} refresh.
     */
    private List<T> baked(Label<T> label) {
        int ordinal = check(label).ordinal();
        List<T> elements = ordinal < values.length ? values[ordinal] : null;
        return elements == null ? List.of() : elements;
    }

    private List<T> current(List<T> elements) {
        UnaryOperator<T> refresh = owner.current();
        if (refresh == null || elements.isEmpty()) {
            return elements;
        }
        List<T> out = new ArrayList<>(elements.size());
        for (T element : elements) {
            out.add(refresh.apply(element));
        }
        return Collections.unmodifiableList(out);
    }

    private Label<T> check(Label<T> label) {
        LabelableImpl.checkOwner(owner, label.labelable(), label);
        return label;
    }

    record Synced(List<String> names, List<String> trimmed) { }

    private record Tested<T>(List<T> plain,
            Obj2ObjOrderedMap<String, T> examples,
            List<String> names,
            boolean specialKeys) {

        static <T> Tested<T> of(Obj2ObjOrderedMap<String, T> elements) {
            List<T> plain = new ArrayList<>();
            Obj2ObjOrderedMap.Builder<String, T> examples = Obj2ObjOrderedMap.builder();
            List<String> names = new ArrayList<>(elements.size());
            boolean special = false;
            for (Obj2ObjCursor<String, T> cursor = elements.cursor(); cursor.hasNext();) {
                cursor.next();
                String name = cursor.key();
                names.add(name);
                if (ItemSupport.isTested(name)) {
                    examples.put(name, cursor.value());
                    if (!special
                            && (name.contains("display") || name.contains("ench") || name.contains("Damage"))
                            && ItemSupport.Element.parse(name).test().checksSpecialKeys()) {
                        special = true;
                    }
                } else {
                    plain.add(cursor.value());
                }
            }
            return new Tested<>(List.copyOf(plain), examples.build(), List.copyOf(names), special);
        }

    }

}
