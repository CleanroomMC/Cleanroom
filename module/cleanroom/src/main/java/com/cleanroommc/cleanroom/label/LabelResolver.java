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

import com.cleanroommc.cleanroom.strata.merge.Deposit;
import com.cleanroommc.cleanroom.strata.merge.Merged;
import com.cleanroommc.cleanroom.strata.source.Stratum;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.Namespaced;
import com.cleanroommc.vectra.api.list.ints.IntList;
import com.cleanroommc.vectra.api.map.ints.Int2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2IntMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;
import com.cleanroommc.vectra.api.multimap.ints.Int2IntMultimap;
import com.cleanroommc.vectra.api.multimap.objs.Obj2ObjMultimap;
import com.cleanroommc.vectra.api.queue.objs.ObjSequence;
import com.cleanroommc.vectra.api.set.ints.IntSet;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.IntConsumer;
import java.util.function.IntPredicate;
import java.util.function.UnaryOperator;

/**
 * Resolves label layers and reports invalid references and cycles.
 */
final class LabelResolver<T> {

    private final LabelableImpl<T> owner;
    private final Map<Namespaced, Merged<List<Deposit<LabelEntry<T>>>>> layered;
    private final BiFunction<Namespaced, Obj2ObjOrderedMap<String, T>, Obj2ObjOrderedMap<String, T>> arranger;
    private final LabelQuery.Names names;
    private final Obj2ObjMap<String, List<Namespaced>> matches = Obj2ObjMap.create();
    private final Obj2ObjMap<Namespaced, Members<T>> resolved = Obj2ObjMap.create();
    private final Obj2ObjMap<Namespaced, Obj2ObjOrderedMap<String, T>> arranged = Obj2ObjMap.create();
    private final Obj2ObjMap<Namespaced, Set<Namespaced>> cycles = Obj2ObjMap.create();
    private final Obj2ObjMap<Namespaced, Obj2ObjOrderedMap<String, T>> trimmed = Obj2ObjMap.create();
    private final List<String> problems = new ArrayList<>();
    private final Obj2ObjMultimap<Namespaced, String> labelProblems = Obj2ObjMultimap.list();
    private final Obj2IntMap<String> ordinals = Obj2IntMap.create();
    private final List<String> pooled = new ArrayList<>();
    private final List<@Nullable T> elements = new ArrayList<>();
    private final IntList wide = IntList.create();
    private final IntSet tested = IntSet.create();
    private final Int2ObjMap<ItemSupport.Element> items = Int2ObjMap.create();
    private final Obj2IntMap<Namespaced> visit = Obj2IntMap.create();
    private final Obj2IntMap<Namespaced> low = Obj2IntMap.create();
    private final ObjSequence<Namespaced> tarjanStack = ObjSequence.create();
    private final ObjSet<Namespaced> onStack = ObjSet.create();
    private final List<Namespaced> order = new ArrayList<>();

    private boolean tracing;

    LabelResolver(LabelableImpl<T> owner, Map<Namespaced, Merged<List<Deposit<LabelEntry<T>>>>> layered,
            BiFunction<Namespaced, Obj2ObjOrderedMap<String, T>, Obj2ObjOrderedMap<String, T>> arranger) {
        this.owner = owner;
        this.layered = layered;
        this.arranger = arranger;
        this.names = new LabelQuery.Names(layered.keySet());
        for (Namespaced label : layered.keySet()) {
            if (!visit.containsKey(label)) {
                connectIterative(label);
            }
        }
    }

    /**
     * Combines two element maps using the exact same narrowing rules as a bake.
     */
    static <T> Obj2ObjOrderedMap<String, T> combine(LabelableImpl<T> owner, LabelEntry.Op op,
            Obj2ObjOrderedMap<String, T> left, Obj2ObjOrderedMap<String, T> right) {
        LabelResolver<T> resolver = new LabelResolver<>(owner, Map.of(), (_, elements) -> elements);
        Members<T> out = resolver.members(left);
        Members<T> other = resolver.members(right);
        switch (op) {
            case UNION -> resolver.unionInto(out, other);
            case INTERSECT -> resolver.retain(out, other, "", null);
            case DIFFERENCE -> resolver.removeAll(out, other, null, null);
            default -> throw new AssertionError(op);
        }
        return resolver.elements(out);
    }

    /**
     * Every label after the ones it references. Resolving in this order never recurses through a reference chain.
     */
    List<Namespaced> order() {
        return order;
    }

    Obj2ObjOrderedMap<String, T> resolve(Namespaced label) {
        members(label);
        return arranged.get(label);
    }

    private Members<T> resolve(Namespaced label, @Nullable Trace trace) {
        Members<T> out = new Members<>();
        for (Deposit<LabelEntry<T>> layer : layered.get(label).value()) {
            LabelEntry<T> entry = layer.value();
            if (trace != null) {
                trace.layer(layer.source());
            }
            for (LabelEntry.Value<T> value : entry.values()) {
                if (value instanceof LabelEntry.Elements<T> elems && elems.first()) {
                    for (int i = elems.elements().size() - 1; i >= 0; i--) {
                        int ordinal = intern(elems.names().get(i), elems.elements().get(i));
                        out.addFirst(ordinal, own(ordinal, elems.elements().get(i)));
                        if (trace != null) {
                            trace.note("moves to the front", pooled.get(ordinal));
                        }
                    }
                    continue;
                }
                if (value instanceof LabelEntry.Elements<T> elems) {
                    for (int i = 0; i < elems.elements().size(); i++) {
                        String name = elems.names().get(i);
                        if (add(out, name, elems.elements().get(i)) && trace != null) {
                            trace.note("adds", name);
                        }
                    }
                    continue;
                }
                Members<T> adding = eval(label, value, Use.ADD);
                if (adding == null) {
                    continue;
                }
                String step = "adds through " + value.name();
                adding.forEach(ordinal -> {
                    if (out.add(ordinal, adding.shown(ordinal)) && trace != null) {
                        trace.note(step, pooled.get(ordinal));
                    }
                });
            }
            for (LabelEntry.Value<T> value : entry.retain()) {
                Members<T> keeping = eval(label, value, Use.RETAIN);
                if (keeping != null) {
                    retain(out, keeping, value.name(), trace);
                }
            }
            if (!entry.remove().isEmpty()) {
                remove(label, out, entry.remove(), trace);
            }
        }
        if (trace != null) {
            trace.layer(null);
            // Reuse cached arranged/trimmed output instead of re-running arranger during explain
            Obj2ObjOrderedMap<String, T> trims = trimmed.get(label);
            if (trims != null) {
                trims.forEach((name, _) -> trace.note("The kind's arranger trims", name));
                trace.layer(null);
            }
            return resolved.getOrDefault(label, out);
        }
        Obj2ObjOrderedMap<String, T> before = elements(out);
        Obj2ObjOrderedMap<String, T> after = arranger.apply(label, before);
        Members<T> result = out;
        if (after != before) {
            result = members(after);
            Obj2ObjOrderedMap<String, T> trims = Obj2ObjMap.linked();
            before.forEach((name, element) -> {
                if (!after.containsKey(name)) {
                    trims.put(name, element);
                }
            });
            if (!trims.isEmpty()) {
                trimmed.put(label, trims);
            }
        }
        resolved.put(label, result);
        arranged.put(label, after);
        return result;
    }

    Obj2ObjMap<Namespaced, Obj2ObjOrderedMap<String, T>> trimmed() {
        return trimmed;
    }

    List<String> problems() {
        return problems;
    }

    void problem(Namespaced ownerLabel, String message) {
        problem(List.of(ownerLabel), message);
    }

    private void problem(List<Namespaced> ownerLabels, String message) {
        if (tracing) {
            return;
        }
        CleanroomLog.labels().error("[{}] {}", owner.id(), message);
        problems.add(message);
        for (Namespaced label : ownerLabels) {
            labelProblems.put(label, message);
        }
    }

    synchronized List<String> explain(Namespaced label, @Nullable String element) {
        Merged<List<Deposit<LabelEntry<T>>>> merged = layered.get(label);
        if (merged == null) {
            return List.of("Nothing defines #" + label + ", so it is empty");
        }
        Trace trace = new Trace(element);
        if (!merged.overridden().isEmpty()) {
            trace.lines.add("'" + merged.value().getFirst().source().name() + "' replaces what "
                            + Trace.list(merged.overridden().stream().map(s -> "'" + s.name() + "'").toList())
                            + " gave");
        }
        tracing = true;
        Members<T> out;
        try {
            out = resolve(label, trace);
        } finally {
            tracing = false;
        }
        for (String msg : labelProblems.get(label)) {
            trace.lines.add("Problem: " + msg);
        }
        if (element == null) {
            trace.lines.add("Holds " + out.size() + " element(s)");
        } else {
            trace.lines.add(covers(out, intern(element, null)) ? "Holds it" : "Doesn't hold it");
        }
        return trace.lines;
    }

    private Members<T> members(Namespaced label) {
        Members<T> done = resolved.get(label);
        return done != null ? done : resolve(label, null);
    }

    private Members<T> members(Obj2ObjOrderedMap<String, T> named) {
        Members<T> out = new Members<>();
        named.forEach((name, element) -> add(out, name, element));
        return out;
    }

    private boolean add(Members<T> out, String name, T element) {
        int ordinal = intern(name, element);
        return out.add(ordinal, own(ordinal, element));
    }

    private void unionInto(Members<T> out, Members<T> other) {
        if (!owner.tests() && owner.widen() == null) {
            out.addAll(other);
            return;
        }
        // Drop narrower elements covered by either side (consistent between bake and LabelView.union)
        out.removeIf(ordinal -> coversOther(other, ordinal));
        Members<T> covering = out.copy();
        other.forEach(ordinal -> {
            if (!covers(covering, ordinal)) {
                out.add(ordinal, other.shown(ordinal));
            }
        });
    }

    private @Nullable Members<T> eval(Namespaced from, LabelEntry.Value<T> value, Use use) {
        return switch (value) {
            case LabelEntry.Elements<T> elems -> {
                Members<T> out = new Members<>();
                for (int i = 0; i < elems.elements().size(); i++) {
                    add(out, elems.names().get(i), elems.elements().get(i));
                }
                yield out;
            }
            case LabelEntry.Ref<T> ref -> expand(from, ref.target(), ref.required(), use);
            case LabelEntry.Query<T> query -> {
                Members<T> out = new Members<>();
                for (Namespaced target : match(from, query.query())) {
                    Members<T> matched = expand(from, target, false, use);
                    if (matched != null) {
                        out.addAll(matched);
                    }
                }
                yield out;
            }
            case LabelEntry.Tested<T> testedVal -> {
                Members<T> base = eval(from, testedVal.base(), use);
                if (base == null) {
                    yield null;
                }
                Members<T> out = new Members<>();
                base.forEach(ordinal -> {
                    ItemSupport.Element elem = item(ordinal);
                    ItemSupport.Element joined = elem.join(new ItemSupport.Element(elem.item(), Labels.WILDCARD,
                            testedVal.test()));
                    if (joined != null) {
                        int interned = intern(joined);
                        if (interned >= 0) {
                            out.add(interned, null);
                        }
                    }
                });
                yield out;
            }
            case LabelEntry.Expr<T> expr ->
                    switch (expr.op()) {
                        case UNION -> {
                            Members<T> out = new Members<>();
                            for (LabelEntry.Value<T> operand : expr.operands()) {
                                Members<T> part = eval(from, operand, use);
                                if (part != null) {
                                    unionInto(out, part);
                                }
                            }
                            yield out;
                        }
                        case INTERSECT -> {
                            Members<T> out = null;
                            for (LabelEntry.Value<T> operand : expr.operands()) {
                                Members<T> part = operand(from, operand, Use.RETAIN);
                                if (part == null) {
                                    continue;
                                }
                                if (out == null) {
                                    out = part.copy();
                                } else {
                                    retain(out, part, operand.name(), null);
                                }
                            }
                            yield out;
                        }
                        case DIFFERENCE -> {
                            Members<T> base = operand(from, expr.operands().getFirst(), use);
                            if (base == null) {
                                yield null;
                            }
                            Members<T> taking = new Members<>();
                            for (int i = 1; i < expr.operands().size(); i++) {
                                Members<T> part = eval(from, expr.operands().get(i), Use.REMOVE);
                                if (part != null) {
                                    taking.addAll(part);
                                }
                            }
                            Members<T> out = base.copy();
                            removeAll(out, taking, null, null);
                            yield out;
                        }
                    };
        };
    }

    private @Nullable Members<T> operand(Namespaced from, LabelEntry.Value<T> operand, Use use) {
        Members<T> part = eval(from, operand, use);
        LabelEntry.Value<T> named = operand instanceof LabelEntry.Tested<T> t ? t.base() : operand;
        return part == null
                && named instanceof LabelEntry.Ref<T> ref
                && !ref.required()
                && !layered.containsKey(ref.target())
                ? new Members<>()
                : part;
    }

    private void retain(Members<T> out, Members<T> keeping, String by, @Nullable Trace trace) {
        if (hasTested(out) || hasTested(keeping)) {
            retainTested(out, keeping, by, trace);
            return;
        }
        Int2IntMultimap narrower = null;
        if (owner.widen() != null) {
            for (int i = 0; i < keeping.size(); i++) {
                int elem = keeping.get(i);
                int wider = wide.get(elem);
                if (wider >= 0 && !keeping.has(wider)) {
                    if (narrower == null) {
                        narrower = Int2IntMultimap.list();
                    }
                    narrower.put(wider, elem);
                }
            }
        }
        Members<T> kept = new Members<>();
        for (int i = 0; i < out.size(); i++) {
            int elem = out.get(i);
            if (covers(keeping, elem)) {
                kept.add(elem, out.shown(elem));
                continue;
            }
            if (narrower != null && narrower.containsKey(elem)) {
                narrower.get(elem).forEach(part -> kept.add(part, keeping.shown(part)));
                if (trace != null) {
                    trace.note("retains " + by + " and narrows", pooled.get(elem));
                }
            } else if (trace != null) {
                trace.note("retains " + by + " and drops", pooled.get(elem));
            }
        }
        out.set(kept);
    }

    private void retainTested(Members<T> out, Members<T> keeping, String by, @Nullable Trace trace) {
        Obj2ObjMap<String, IntList> keepingByItem = byItem(keeping);
        Members<T> kept = new Members<>();
        out.forEach(ordinal -> {
            ItemSupport.Element elem = item(ordinal);
            IntList keeps = keepingByItem.get(elem.item());
            if (keeps == null) {
                if (trace != null) {
                    trace.note("retains " + by + " and drops", pooled.get(ordinal));
                }
                return;
            }
            for (int i = 0; i < keeps.size(); i++) {
                if (item(keeps.get(i)).covers(elem)) {
                    kept.add(ordinal, out.shown(ordinal));
                    return;
                }
            }
            boolean narrowed = false;
            for (int i = 0; i < keeps.size(); i++) {
                ItemSupport.Element joined = elem.join(item(keeps.get(i)));
                if (joined != null) {
                    int part = intern(joined);
                    if (part >= 0) {
                        kept.add(part, part == keeps.get(i) ? keeping.shown(part) : null);
                        narrowed = true;
                    }
                }
            }
            if (trace != null) {
                trace.note("retains " + by + (narrowed ? " and narrows" : " and drops"), pooled.get(ordinal));
            }
        });
        out.set(kept);
    }

    private void remove(Namespaced label, Members<T> out, List<LabelEntry.Value<T>> values, @Nullable Trace trace) {
        Members<T> taking = new Members<>();
        Members<T> exact = new Members<>();
        Members<T> named = new Members<>();
        Int2ObjMap<String> how = trace == null ? null : Int2ObjMap.create();
        for (LabelEntry.Value<T> value : values) {
            Members<T> part = eval(label, value, Use.REMOVE);
            if (part == null) {
                continue;
            }
            boolean isElem = value instanceof LabelEntry.Elements<T>;
            boolean isExact = value instanceof LabelEntry.Elements<T> elems && elems.exact();
            String step = isElem ? "removes" : "removes through " + value.name();
            Members<T> into = isExact ? exact : taking;
            part.forEach(ordinal -> {
                into.add(ordinal, null);
                if (isElem && !isExact) {
                    named.add(ordinal, null);
                }
                if (how != null) {
                    how.putIfAbsent(ordinal, step);
                }
            });
        }
        out.removeIf(elem -> {
            if (!exact.has(elem)) {
                return false;
            }
            if (trace != null && how != null) {
                trace.note(how.get(elem), pooled.get(elem));
            }
            return true;
        });
        if (hasTested(out) || hasTested(taking)) {
            removeTested(label, out, taking, named, how, trace);
            return;
        }
        removeAll(out, taking, how, trace);
        named.forEach(elem -> {
            int wider = wide.get(elem);
            if (wider >= 0 && out.has(wider)) {
                problem(label,
                        "#" + label + " removes '" + pooled.get(elem) + "', but '" + pooled.get(wider)
                                + "' covers it and stays. Remove '" + pooled.get(wider)
                                + "' and add back what it should keep");
            }
        });
    }

    private void removeAll(Members<T> out, Members<T> taking, @Nullable Int2ObjMap<String> how, @Nullable Trace trace) {
        if (hasTested(out) || hasTested(taking)) {
            removeTested(null, out, taking, null, how, trace);
            return;
        }
        out.removeIf(elem -> {
            int by = taking.has(elem) ? elem : wide.get(elem);
            if (by < 0 || !taking.has(by)) {
                return false;
            }
            if (trace != null && how != null) {
                trace.note(how.get(by), pooled.get(elem));
            }
            return true;
        });
    }

    private void removeTested(@Nullable Namespaced label, Members<T> out, Members<T> taking, @Nullable Members<T> named,
            @Nullable Int2ObjMap<String> how, @Nullable Trace trace) {
        Obj2ObjMap<String, IntList> takingByItem = byItem(taking);
        Members<T> kept = new Members<>();
        out.forEach(ordinal -> {
            ItemSupport.Element elem = item(ordinal);
            IntList sameItem = takingByItem.get(elem.item());
            if (sameItem == null) {
                kept.add(ordinal, out.shown(ordinal));
                return;
            }
            IntList takes = IntList.create(sameItem.size());
            takes.addAll(sameItem);
            ItemSupport.Element left = elem;
            for (boolean narrowed = true; narrowed;) {
                narrowed = false;
                for (int i = 0; i < takes.size(); i++) {
                    if (item(takes.get(i)).covers(left)) {
                        if (trace != null && how != null) {
                            trace.note(how.get(takes.get(i)), pooled.get(ordinal));
                        }
                        return;
                    }
                }
                for (int i = 0; i < takes.size() && !narrowed; i++) {
                    ItemSupport.Element take = item(takes.get(i));
                    ItemSupport.Element rest = left.join(take) == null ? left : left.without(take);
                    if (rest != left) {
                        left = rest;
                        narrowed = true;
                        int by = takes.removeAt(i);
                        if (trace != null && how != null) {
                            trace.note(how.get(by) + " and narrows", pooled.get(ordinal));
                        }
                    }
                }
            }
            for (int i = 0; i < takes.size(); i++) {
                int take = takes.get(i);
                if (named != null && named.has(take) && left.join(item(take)) != null) {
                    String name = pooled.get(ordinal);
                    problem(label,
                            "#" + label + " removes '" + pooled.get(take) + "', but '" + name + "' "
                                    + (elem.covers(item(take)) ? "covers" : "overlaps") + " it and stays. Remove '"
                                    + name + "' and add back what it should keep");
                }
            }
            if (left == elem) {
                kept.add(ordinal, out.shown(ordinal));
            } else {
                int interned = intern(left);
                if (interned >= 0) {
                    kept.add(interned, null);
                }
            }
        });
        out.set(kept);
    }

    private boolean coversOther(Members<T> members, int elem) {
        if (members.has(elem)) {
            return false;
        }
        return covers(members, elem);
    }

    private boolean covers(Members<T> members, int elem) {
        if (tested.contains(elem) || hasTested(members)) {
            ItemSupport.Element covered = item(elem);
            for (int i = 0; i < members.size(); i++) {
                if (item(members.get(i)).covers(covered)) {
                    return true;
                }
            }
            return false;
        }
        int wider = wide.get(elem);
        return members.has(elem) || wider >= 0 && members.has(wider);
    }

    private @Nullable Members<T> expand(Namespaced from, Namespaced target, boolean required, Use use) {
        if (!layered.containsKey(target)) {
            if (required && use != Use.REMOVE) {
                problem(from,
                        "#" + from + " references #" + target + ", which nothing defines"
                                + (use == Use.RETAIN ? ", so that step is skipped" : ""));
            } else {
                CleanroomLog.labels().debug("[{}] #{} references #{}, which nothing defines", owner.id(), from, target);
            }
            return null;
        }
        Set<Namespaced> cycle = cycles.get(from);
        if (cycle != null && cycle.contains(target)) {
            return null;
        }
        return members(target);
    }

    private List<Namespaced> match(Namespaced from, LabelQuery query) {
        List<Namespaced> all = matches.computeIfAbsent(query.toString(), _ -> names.match(query));
        if (!all.contains(from)) {
            return all;
        }
        List<Namespaced> out = new ArrayList<>(all);
        out.remove(from);
        return out;
    }

    private int intern(String name, @Nullable T element) {
        int ordinal = ordinals.getOrDefault(name, -1);
        if (ordinal >= 0) {
            if (element != null && elements.get(ordinal) == null) {
                elements.set(ordinal, element);
            }
            return ordinal;
        }
        ordinal = pooled.size();
        ordinals.put(name, ordinal);
        pooled.add(name);
        elements.add(element);
        wide.add(-1);
        if (owner.tests() && ItemSupport.isTested(name)) {
            tested.add(ordinal);
            return ordinal;
        }
        UnaryOperator<String> widen = owner.widen();
        String wider = widen == null ? null : widen.apply(name);
        if (wider != null) {
            wide.set(ordinal, intern(wider, null));
        }
        return ordinal;
    }

    private int intern(ItemSupport.Element elem) {
        String name = elem.name();
        int ordinal = ordinals.getOrDefault(name, -1);
        if (ordinal >= 0 && elements.get(ordinal) != null) {
            return ordinal;
        }
        List<T> read = owner.selector().apply(name);
        if (read.isEmpty()) {
            return -1;
        }
        return intern(name, read.getFirst());
    }

    private ItemSupport.Element item(int ordinal) {
        return items.computeIfAbsent(ordinal, _ -> ItemSupport.Element.parse(pooled.get(ordinal)));
    }

    private boolean hasTested(Members<T> members) {
        if (tested.isEmpty()) {
            return false;
        }
        for (int i = 0; i < members.size(); i++) {
            if (tested.contains(members.get(i))) {
                return true;
            }
        }
        return false;
    }

    private Obj2ObjMap<String, IntList> byItem(Members<T> members) {
        Obj2ObjMap<String, IntList> out = Obj2ObjMap.create();
        members.forEach(ordinal -> out.computeIfAbsent(item(ordinal).item(), _ -> IntList.create(2)).add(ordinal));
        return out;
    }

    private @Nullable T own(int ordinal, T element) {
        T base = elements.get(ordinal);
        return element != base && (ItemSupport.tagged(element) || ItemSupport.tagged(base)) ? element : null;
    }

    private Obj2ObjOrderedMap<String, T> elements(Members<T> members) {
        Obj2ObjOrderedMap<String, T> out = Obj2ObjMap.linked(members.size());
        members.forEach(ordinal -> {
            T shown = members.shown(ordinal);
            out.put(pooled.get(ordinal), shown != null ? shown : elements.get(ordinal));
        });
        return out;
    }

    private boolean related(String a, String b) {
        if (a.equals(b)) {
            return true;
        }
        UnaryOperator<String> widen = owner.widen();
        if (widen != null && (a.equals(widen.apply(b)) || b.equals(widen.apply(a)))) {
            return true;
        }
        return owner.tests()
                && (ItemSupport.isTested(a) || ItemSupport.isTested(b))
                && ItemSupport.Element.parse(a).join(ItemSupport.Element.parse(b)) != null;
    }

    /**
     * Iterative Tarjan strongly connected components so arbitrarily deep reference chains never overflow the stack.
     */
    private void connectIterative(Namespaced root) {
        ObjSequence<Frame> callStack = ObjSequence.create();
        callStack.addFirst(enter(root));
        while (!callStack.isEmpty()) {
            Frame frame = callStack.first();
            if (frame.targets.hasNext()) {
                Namespaced target = frame.targets.next();
                if (!visit.containsKey(target)) {
                    callStack.addFirst(enter(target));
                } else if (onStack.contains(target)) {
                    low.put(frame.label, Math.min(low.get(frame.label), visit.get(target)));
                }
            } else {
                callStack.removeFirst();
                order.add(frame.label);
                finish(frame);
                if (!callStack.isEmpty()) {
                    Frame parent = callStack.first();
                    low.put(parent.label, Math.min(low.get(parent.label), low.get(frame.label)));
                }
            }
        }
    }

    private Frame enter(Namespaced label) {
        int order = visit.size();
        visit.put(label, order);
        low.put(label, order);
        tarjanStack.addFirst(label);
        onStack.add(label);
        ObjSet<Namespaced> targetSet = targets(label);
        return new Frame(label, order, targetSet, targetSet.iterator());
    }

    private void finish(Frame frame) {
        if (low.get(frame.label) != frame.order) {
            return;
        }
        List<Namespaced> members = new ArrayList<>();
        Namespaced member;
        do {
            member = tarjanStack.removeFirst();
            onStack.remove(member);
            members.addFirst(member);
        } while (!member.equals(frame.label));
        if (members.size() == 1 && !frame.targetSet.contains(frame.label)) {
            return;
        }
        Set<Namespaced> cycle = Set.copyOf(members);
        for (Namespaced each : members) {
            cycles.put(each, cycle);
        }
        if (members.size() == 1) {
            problem(frame.label, "#" + frame.label + " references itself, so that reference is dropped");
            return;
        }
        List<String> labels = new ArrayList<>(members.size());
        for (Namespaced each : members) {
            labels.add("#" + each);
        }
        problem(members,
                "labels reference each other in a cycle, so their references to each other are dropped: " + String.join(
                                ", ", labels));
    }

    private ObjSet<Namespaced> targets(Namespaced label) {
        ObjSet<Namespaced> out = ObjSet.linked();
        for (Deposit<LabelEntry<T>> layer : layered.get(label).value()) {
            LabelEntry<T> entry = layer.value();
            collectTargets(label, entry.values(), out);
            collectTargets(label, entry.retain(), out);
            collectTargets(label, entry.remove(), out);
        }
        return out;
    }

    private void collectTargets(Namespaced label, List<LabelEntry.Value<T>> values, ObjSet<Namespaced> out) {
        for (LabelEntry.Value<T> value : values) {
            collectTargets(label, value, out);
        }
    }

    private void collectTargets(Namespaced label, LabelEntry.Value<T> value, ObjSet<Namespaced> out) {
        switch (value) {
            case LabelEntry.Ref<T> ref -> {
                if (layered.containsKey(ref.target())) {
                    out.add(ref.target());
                }
            }
            case LabelEntry.Query<T> query -> {
                for (Namespaced hit : match(label, query.query())) {
                    out.add(hit);
                }
            }
            case LabelEntry.Tested<T> testedVal -> collectTargets(label, testedVal.base(), out);
            case LabelEntry.Expr<T> expr -> collectTargets(label, expr.operands(), out);
            case LabelEntry.Elements<T> _ -> { }
        }
    }

    private enum Use {

        ADD,
        RETAIN,
        REMOVE

    }

    private record Frame(Namespaced label, int order, ObjSet<Namespaced> targetSet, Iterator<Namespaced> targets) { }

    private static final class Members<T> {

        private IntList order = IntList.create();
        private IntSet bits = IntSet.create();
        private @Nullable Int2ObjMap<T> shown;

        boolean has(int ordinal) {
            return bits.contains(ordinal);
        }

        boolean add(int ordinal, @Nullable T element) {
            if (!bits.add(ordinal)) {
                return false;
            }
            order.add(ordinal);
            show(ordinal, element);
            return true;
        }

        void addFirst(int ordinal, @Nullable T element) {
            if (!bits.add(ordinal)) {
                order.removeValue(ordinal);
            }
            order.add(0, ordinal);
            show(ordinal, element);
        }

        void addAll(Members<T> other) {
            other.forEach(ordinal -> add(ordinal, other.shown(ordinal)));
        }

        @Nullable
        T shown(int ordinal) {
            return shown == null ? null : shown.get(ordinal);
        }

        int size() {
            return order.size();
        }

        int get(int index) {
            return order.get(index);
        }

        void forEach(IntConsumer action) {
            for (int i = 0; i < order.size(); i++) {
                action.accept(order.get(i));
            }
        }

        void removeIf(IntPredicate filter) {
            IntList kept = IntList.create(order.size());
            for (int i = 0; i < order.size(); i++) {
                int ordinal = order.get(i);
                if (filter.test(ordinal)) {
                    bits.removeValue(ordinal);
                    if (shown != null) {
                        shown.remove(ordinal);
                    }
                } else {
                    kept.add(ordinal);
                }
            }
            order = kept;
        }

        void set(Members<T> other) {
            order = other.order;
            bits = other.bits;
            shown = other.shown;
        }

        Members<T> copy() {
            Members<T> out = new Members<>();
            out.order = IntList.create(order.size());
            out.order.addAll(order);
            out.bits = IntSet.create(bits.size());
            out.bits.addAll(bits);
            if (shown != null) {
                shown.forEach(out::show);
            }
            return out;
        }

        private void show(int ordinal, @Nullable T element) {
            if (element != null) {
                if (shown == null) {
                    shown = Int2ObjMap.create();
                }
                shown.put(ordinal, element);
            } else if (shown != null) {
                shown.remove(ordinal);
            }
        }

    }

    private final class Trace {

        private static final int SHOWN = 8;

        private final @Nullable String element;
        private final List<String> lines = new ArrayList<>();
        private final Obj2ObjOrderedMap<String, List<String>> steps = Obj2ObjMap.linked();

        private @Nullable String layer;

        Trace(@Nullable String element) {
            this.element = element;
        }

        static String list(List<String> names) {
            if (names.size() <= SHOWN) {
                return String.join(", ", names);
            }
            return String.join(", ", names.subList(0, SHOWN)) + " and " + (names.size() - SHOWN) + " more";
        }

        void layer(@Nullable Stratum source) {
            steps.forEach((step, names) -> lines.add((layer == null ? "" : "'" + layer + "' ") + step + ": "
                            + list(names)));
            steps.clear();
            layer = source == null ? null : source.name();
        }

        void note(String step, String name) {
            if (element == null || related(element, name)) {
                steps.computeIfAbsent(step, _ -> new ArrayList<>()).add(name);
            }
        }

    }

}
