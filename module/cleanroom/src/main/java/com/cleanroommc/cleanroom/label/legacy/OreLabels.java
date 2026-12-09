/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.label.legacy;

import com.cleanroommc.cleanroom.common.crafting.CraftingLookup;
import com.cleanroommc.cleanroom.event.Events;
import com.cleanroommc.cleanroom.label.Label;
import com.cleanroommc.cleanroom.label.LabelIndex;
import com.cleanroommc.cleanroom.label.Labelable;
import com.cleanroommc.cleanroom.label.Labels;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.HideFromUserdev;
import com.cleanroommc.cleanroom.util.Named;
import com.cleanroommc.cleanroom.util.Namespaced;
import com.cleanroommc.vectra.api.list.ints.IntList;
import com.cleanroommc.vectra.api.map.objs.Obj2IntMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;
import com.cleanroommc.vectra.api.set.objs.ObjSet;
import com.cleanroommc.vectra.map.objs.Obj2ObjLinkedMap;

import org.jspecify.annotations.Nullable;

import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.util.NonNullList;
import net.minecraftforge.oredict.OreDictionary;

import java.lang.invoke.CallSite;
import java.lang.invoke.ConstantCallSite;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.AbstractList;
import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.RandomAccess;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.IntStream;

/**
 * {@code OreDictionary} over item labels, named by {@link OreNames}. The label index is the one source of truth, and
 * this keeps only ids, the code registrations, the edits and one mirror list per name. Names that map to one label
 * share its contents, and a name gets its id the first time anything asks for it.
 * <p>
 * Only legacy ore names reach labels through here. A label no name maps to stays out of {@code OreDictionary}, and a
 * misspelt name ({@link OreNames#alias}) stays empty and unlinked until a mod registers it in this run.
 * <p>
 * Code registrations reach the index through the item labelable's hook in the code band, so packs can remove or replace
 * them. Writes during mod loading show in the mirrors at once and reach the index on its next bake. Until then reads
 * join the index with every write after the index's {@link LabelIndex#stamp() stamp}. Registrations may come later and
 * reach labels on the next {@code /reload}. Later edits of a list throw, except from the script reloads that
 * {@link #late} lets through.
 */
@HideFromUserdev(replacement = "com.cleanroommc.cleanroom.label.Labels")
public final class OreLabels {

    private static final Object LOCK = new Object();
    private static final List<String> NAMES = new Column<>();
    private static final Obj2IntMap<String> IDS = Obj2IntMap.concurrent();
    private static final List<NonNullList<ItemStack>> MIRRORS = new Column<>();
    private static final List<Label<ItemStack>> LABELS = new Column<>();
    private static final Obj2ObjMap<Label<ItemStack>, int[]> ALIASES = Obj2ObjMap.concurrent();
    private static final ObjSet<String> LINKED = ObjSet.concurrent();
    private static final Map<String, Integer> NAME_IDS = new NameIds();
    private static final ScopedValue<Boolean> LATE = ScopedValue.newInstance();
    private static final int[] NO_IDS = {};
    // Guarded by LOCK
    private static final Obj2ObjOrderedMap<Namespaced, Obj2ObjOrderedMap<String, ItemStack>> CODE = Obj2ObjMap.linked();
    private static final Obj2ObjOrderedMap<Namespaced, Edits> EDITS = Obj2ObjMap.linked();
    private static final List<Write> LOG = new ArrayList<>();
    // Positions in LOG, so lookups skip writes for unrelated items or labels
    private static final Obj2ObjMap<Item, IntList> LOG_BY_ITEM = Obj2ObjMap.identity();
    private static final Obj2ObjMap<Label<ItemStack>, IntList> LOG_BY_LABEL = Obj2ObjMap.identity();
    private static final Set<String> ANNOUNCED = new HashSet<>();

    // Swapped rather than cleared, so a reader inside computeIfAbsent never waits on LOCK
    private static volatile Obj2ObjMap<Set<Label<ItemStack>>, int[]> idsBySet = Obj2ObjMap.concurrent();
    private static volatile long writes;
    private static volatile boolean settled;
    private static volatile LabelIndex<ItemStack> installed = Labels.ITEM.live();

    private OreLabels() { }

    /**
     * The bootstrap {@link LabelCallSites} links a constant {@code OreDictionary.getOreID} call to. A call site links on
     * its first run, which is when the call would have created the entry anyway.
     */
    public static CallSite linkId(MethodHandles.Lookup lookup, String name, MethodType type, String ore) {
        return new ConstantCallSite(MethodHandles.constant(int.class, id(ore)));
    }

    /**
     * {@link #linkId}, for {@code OreDictionary.getOres}.
     */
    public static CallSite linkOres(MethodHandles.Lookup lookup, String name, MethodType type, String ore) {
        return new ConstantCallSite(MethodHandles.constant(NonNullList.class, mirror(id(ore))));
    }

    /**
     * Marks mod loading complete so subsequent edits of a list throw outside {@link #late}.
     */
    public static void settle() {
        settled = true;
    }

    public static boolean settled() {
        return settled;
    }

    public static Namespaced label(String ore) {
        return OreNames.label(ore);
    }

    /**
     * The first name with an id that reaches {@code label}, null when no legacy name does.
     */
    public static @Nullable String ore(Namespaced label) {
        int[] ids = linkedIds(Labels.ITEM.label(label));
        return ids.length == 0 ? null : NAMES.get(ids[0]);
    }

    /**
     * The list {@code OreDictionary} keeps as {@code idToName}.
     */
    public static List<String> names() {
        return NAMES;
    }

    /**
     * The map {@code OreDictionary} keeps as {@code nameToId}, a view of the ids that takes no writes.
     */
    public static Map<String, Integer> nameIds() {
        return NAME_IDS;
    }

    /**
     * The mirror lists by id, which {@code OreDictionary} keeps as {@code idToStack}, so reflection that reaches a list
     * lands in the edit capture.
     */
    public static List<NonNullList<ItemStack>> mirrors() {
        return MIRRORS;
    }

    /**
     * Ids are assigned when first asked for and never change during a run. Null has one too, named {@code null}, since
     * Forge gave it one.
     */
    public static int id(@Nullable String name) {
        if (name == null) {
            name = "null";
        }
        int id = IDS.getOrDefault(name, -1);
        return id >= 0 ? id : assign(name);
    }

    /**
     * Whether {@code name} has an id or its label holds a plain (non-NBT-tested) element, without assigning an id. An
     * unlinked misspelling doesn't exist.
     */
    public static boolean exists(@Nullable String name) {
        return name != null
                && linked(name)
                && (IDS.containsKey(name) || !installed.plain(Labels.ITEM.label(label(name))).isEmpty());
    }

    /**
     * {@code OreDictionary.getOreNames}, every name with an id except unlinked misspellings.
     */
    public static List<String> allNames() {
        return NAMES.stream().filter(OreLabels::linked).toList();
    }

    public static String name(int id) {
        return id >= 0 && id < NAMES.size() ? NAMES.get(id) : "Unknown";
    }

    public static NonNullList<ItemStack> mirror(int id) {
        return MIRRORS.get(id);
    }

    public static List<ItemStack> shown(NonNullList<ItemStack> mirror) {
        return mirror instanceof MirrorList list ? list.shown() : mirror;
    }

    public static List<ItemStack> matching(NonNullList<ItemStack> mirror) {
        return mirror instanceof MirrorList list ? list.matching() : mirror;
    }

    /**
     * Atomic read of a mirror's matching stacks and whether any element carries an NBT test.
     */
    public static View view(NonNullList<ItemStack> mirror) {
        if (mirror instanceof MirrorList list) {
            MirrorList.Snapshot snapshot = list.snapshot();
            return new View(snapshot.matching(), !snapshot.tested().isEmpty());
        }
        return new View(mirror, false);
    }

    /**
     * {@code OreDictionary.registerOre} after Forge's checks, with Forge's duplicate check by item and meta. A stack
     * that was removed from the list stays removed, and only {@link #late} writes bring it back, at the end.
     */
    public static void register(@Nullable String name, ItemStack ore) {
        if (name == null) {
            name = "null";
        }
        // Forge ignores a repeat at any time, unless an unlinked alias still needs to be linked to the label
        if (settled && !LATE.isBound() && linked(name) && registered(name, ore)) {
            return;
        }
        if (ore.getItem().getRegistryName() == null) {
            CleanroomLog.labels()
                    .error("Refusing ore dictionary entry '{}' for an item that isn't registered yet ({}). Register "
                                    + "ores after the item registry event",
                            name, ore.getItem().getClass().getName());
            return;
        }
        int id = id(name);
        String element = Labels.ITEM.name(ore);
        ItemStack copy = ore.copy();
        synchronized (LOCK) {
            link(id);
            Obj2ObjOrderedMap<String, ItemStack> code = CODE.computeIfAbsent(label(name), _ -> Obj2ObjMap.linked());
            Edits edits = EDITS.get(label(name));
            if (edits != null && edits.removed().containsKey(element)) {
                // Forge's duplicate check keeps removed stacks, so registering one again doesn't undo a pack's removal
                if (!LATE.isBound()) {
                    return;
                }
                edits.removed().remove(element);
                code.remove(element);
            }
            if (code.putIfAbsent(element, copy) == null) {
                log(new Write(id, copy, element, Op.CODE));
                showAll(id, shown -> indexOf(shown, element) < 0 && shown.add(copy));
            }
            if (!ANNOUNCED.add(name + '\0' + element)) {
                return;
            }
        }
        Events.post(new OreDictionary.OreRegisterEvent(name, copy));
    }

    /**
     * {@code OreDictionary.getOreIDs}, in the order the stack's labels were interned. Replays pending writes in a
     * single pass without allocating wildcard {@link ItemStack}s.
     */
    public static int[] ids(ItemStack stack) {
        LabelIndex<ItemStack> index = installed;
        int[] base = idsBySet.computeIfAbsent(index.of(stack), OreLabels::ids);
        if (pendingFrom(index) >= writes) {
            return base.clone();
        }
        synchronized (LOCK) {
            IntList positions = LOG_BY_ITEM.get(stack.getItem());
            if (positions == null) {
                return base.clone();
            }
            long from = pendingFrom(index);
            int first = firstAtLeast(positions, from);
            if (first >= positions.size()) {
                return base.clone();
            }
            String exactName = Labels.ITEM.name(stack);
            String everyName = String.valueOf(stack.getItem().getRegistryName());
            // Bit 0-1: exact (0=unset, 1=removed, 2=added), bit 2-3: wildcard (0=unset, 4=removed, 8=added)
            Map<Label<ItemStack>, Integer> states = new HashMap<>();
            for (int i = first; i < positions.size(); i++) {
                Write write = LOG.get(positions.get(i));
                if (!matches(write.stack(), stack)) {
                    continue;
                }
                Label<ItemStack> label = LABELS.get(write.id());
                int state = states.getOrDefault(label, 0);
                boolean removed = write.op() == Op.REMOVE;
                if (write.name().equals(exactName)) {
                    state = (state & ~3) | (removed ? 1 : 2);
                }
                if (write.name().equals(everyName)) {
                    state = (state & ~12) | (removed ? 4 : 8);
                }
                states.put(label, state);
            }
            if (states.isEmpty()) {
                return base.clone();
            }
            IntList out = IntList.create(base.length);
            out.addAll(base);
            states.forEach((label, state) -> {
                boolean held = resolveHeld(index, label, stack, exactName, everyName, state & 3, (state >> 2) & 3);
                for (int alias : ALIASES.get(label)) {
                    if (!linked(NAMES.get(alias))) {
                        continue;
                    }
                    if (!held) {
                        out.removeValue(alias);
                    } else if (!out.contains(alias)) {
                        out.add(alias);
                    }
                }
            });
            return out.toIntArray();
        }
    }

    private static int[] ids(Set<Label<ItemStack>> set) {
        IntList out = IntList.create(set.size());
        for (Label<ItemStack> label : set) {
            out.addAll(linkedIds(label));
        }
        return out.toIntArray();
    }

    /**
     * {@code OreIngredient.apply}, one index lookup unless writes are pending.
     */
    public static boolean has(int id, ItemStack stack) {
        if (!linked(NAMES.get(id))) {
            return false;
        }
        LabelIndex<ItemStack> index = installed;
        if (pendingFrom(index) >= writes) {
            return index.has(LABELS.get(id), stack);
        }
        synchronized (LOCK) {
            return held(index, LABELS.get(id), stack);
        }
    }

    /**
     * The code registrations, in the code band.
     */
    public static void code(Labelable.Editor<ItemStack> editor) {
        synchronized (LOCK) {
            long stamp = writes;
            CODE.forEach((label, stacks) -> {
                var entry = editor.label(label).stamp(stamp);
                stacks.forEach((_, stack) -> entry.add(stack));
            });
        }
    }

    /**
     * Writes through the mirrors, in the edits band above every mod, so they survive {@code /reload} and per-world
     * overrides still override them. Only index-0 insertions keep priority via {@code first}.
     */
    public static void edits(Labelable.Editor<ItemStack> editor) {
        synchronized (LOCK) {
            long stamp = writes;
            EDITS.forEach((label, edits) -> {
                var entry = editor.label(label).stamp(stamp);
                edits.added().forEach((name, stack) -> {
                    if (edits.first().contains(name)) {
                        entry.first(stack);
                    } else {
                        entry.add(stack);
                    }
                });
                edits.removed().forEach((_, stack) -> entry.removeExactly(stack));
            });
        }
    }

    /**
     * The item labelable's {@code liveChanged}. Every mirror shows the new index joined with the writes after it, and
     * pairs that enter a mirror for the first time fire {@code OreRegisterEvent}. Names without an id stay without one.
     *
     * @param view read under the lock, so a live change that read an older index first can't overwrite a newer one
     */
    public static void install(Supplier<LabelIndex<ItemStack>> view) {
        List<Map.Entry<String, ItemStack>> announce = new ArrayList<>();
        CraftingLookup.invalidate();
        synchronized (LOCK) {
            LabelIndex<ItemStack> index = view.get();
            installed = index;
            idsBySet = Obj2ObjMap.concurrent();
            long from = pendingFrom(index);
            for (int id = 0; id < MIRRORS.size(); id++) {
                MirrorList mirror = (MirrorList) MIRRORS.get(id);
                List<ItemStack> contents = contents(index, id, from);
                List<ItemStack> tested = tested(index, id);
                if (sameElements(contents, mirror.shown()) && sameElements(tested, mirror.tested())) {
                    continue;
                }
                mirror.show(contents, tested);
                String name = NAMES.get(id);
                for (ItemStack stack : contents) {
                    if (ANNOUNCED.add(name + '\0' + Labels.ITEM.name(stack))) {
                        announce.add(Map.entry(name, stack));
                    }
                }
            }
        }
        for (Map.Entry<String, ItemStack> pair : announce) {
            try {
                Events.post(new OreDictionary.OreRegisterEvent(pair.getKey(), pair.getValue()));
            } catch (RuntimeException e) {
                CleanroomLog.labels()
                        .error("A listener failed on OreRegisterEvent for '{}' from data", pair.getKey(), e);
            }
        }
    }

    /**
     * Runs writes that may come after mods loaded, for script mods that reload in a running game. They show in
     * {@code OreDictionary} at once and reach labels on the next {@code /reload}.
     */
    public static void late(Runnable writes) {
        ScopedValue.where(LATE, true).run(writes);
    }

    /**
     * Moves an element the list already holds to {@code index}, in exchange for the one there.
     *
     * @return false when the list doesn't hold it
     */
    static boolean move(MirrorList mirror, int index, ItemStack element) {
        String name = Labels.ITEM.name(element);
        synchronized (LOCK) {
            int from = indexOf(mirror.shown(), name);
            if (from >= 0 && from != index) {
                mirror.swap(from, index);
            }
            return from >= 0;
        }
    }

    static void editAdd(int id, ItemStack element, int at) {
        requireLoading("Adding to OreDictionary.getOres(\"" + NAMES.get(id) + "\")");
        String name = Labels.ITEM.name(element);
        ItemStack copy = element.copy();
        synchronized (LOCK) {
            // Only a write ahead of something else has a place to keep, a lone element is first anyway
            add(id, name, copy, at == 0 && !((MirrorList) MIRRORS.get(id)).shown().isEmpty());
            place(id, at, copy, List.of(name));
        }
    }

    static ItemStack editReplace(int id, int at, ItemStack element) {
        requireLoading("Setting OreDictionary.getOres(\"" + NAMES.get(id) + "\")");
        String addedName = Labels.ITEM.name(element);
        ItemStack copy = element.copy();
        synchronized (LOCK) {
            ItemStack was = ((MirrorList) MIRRORS.get(id)).shown().get(at);
            String removedName = Labels.ITEM.name(was);
            remove(id, removedName, was);
            add(id, addedName, copy, at == 0);
            // Publish each alias mirror once so readers never observe the removed slot missing
            place(id, at, copy, List.of(removedName, addedName));
            return was;
        }
    }

    static void editRemove(int id, ItemStack element) {
        requireLoading("Removing from OreDictionary.getOres(\"" + NAMES.get(id) + "\")");
        String name = Labels.ITEM.name(element);
        synchronized (LOCK) {
            remove(id, name, element);
            showAll(id, shown -> shown.removeIf(stack -> Labels.ITEM.name(stack).equals(name)));
        }
    }

    static void editClear(int id) {
        requireLoading("Clearing OreDictionary.getOres(\"" + NAMES.get(id) + "\")");
        synchronized (LOCK) {
            for (ItemStack element : ((MirrorList) MIRRORS.get(id)).shown()) {
                remove(id, Labels.ITEM.name(element), element);
            }
            showAll(id, shown -> shown.removeIf(_ -> true));
        }
    }

    static void requireLoading(String write) {
        if (settled && !LATE.isBound()) {
            throw new IllegalStateException(write + " after mods loaded. Write labels through "
                            + "StrataSetupEvent.labels");
        }
    }

    /**
     * Records an edit that adds {@code stack}, at the front of the label when {@code first}. Holds {@code LOCK}.
     */
    private static void add(int id, String name, ItemStack stack, boolean first) {
        Edits edits = EDITS.computeIfAbsent(LABELS.get(id).id(), _ -> new Edits());
        edits.removed().remove(name);
        edits.added().remove(name);
        edits.added().put(name, stack);
        if (first) {
            edits.first().add(name);
        } else {
            edits.first().remove(name);
        }
        link(id);
        log(new Write(id, stack, name, first ? Op.FIRST : Op.ADD));
    }

    /**
     * Records an edit that removes {@code stack}. Holds {@code LOCK}.
     */
    private static void remove(int id, String name, ItemStack stack) {
        Edits edits = EDITS.computeIfAbsent(LABELS.get(id).id(), _ -> new Edits());
        edits.added().remove(name);
        edits.first().remove(name);
        edits.removed().put(name, stack);
        log(new Write(id, stack, name, Op.REMOVE));
    }

    /**
     * Shows {@code stack} at {@code at} in place of the elements called {@code replaced}.
     */
    private static void place(int id, int at, ItemStack stack, List<String> replaced) {
        showAll(id, shown -> {
            shown.removeIf(each -> replaced.contains(Labels.ITEM.name(each)));
            shown.add(Math.min(at, shown.size()), stack);
            return true;
        });
    }

    /**
     * Changes a copy of the list of every linked name that shares the label of {@code id}, and shows the copies for
     * which {@code change} returns true. Holds {@code LOCK}.
     */
    private static void showAll(int id, Predicate<List<ItemStack>> change) {
        for (int alias : linkedIds(LABELS.get(id))) {
            MirrorList mirror = (MirrorList) MIRRORS.get(alias);
            List<ItemStack> shown = new ArrayList<>(mirror.shown());
            if (change.test(shown)) {
                mirror.show(shown);
            }
        }
    }

    private static boolean registered(String name, ItemStack ore) {
        if (ore.getItem().getRegistryName() == null) {
            return false;
        }
        synchronized (LOCK) {
            Obj2ObjOrderedMap<String, ItemStack> code = CODE.get(label(name));
            return code != null && code.containsKey(Labels.ITEM.name(ore));
        }
    }

    private static boolean held(LabelIndex<ItemStack> index, Label<ItemStack> label, ItemStack stack) {
        IntList positions = LOG_BY_LABEL.get(label);
        if (positions == null) {
            return index.has(label, stack);
        }
        int first = firstAtLeast(positions, pendingFrom(index));
        if (first >= positions.size()) {
            return index.has(label, stack);
        }
        String exactName = Labels.ITEM.name(stack);
        String everyName = String.valueOf(stack.getItem().getRegistryName());
        int exactState = 0;
        int everyState = 0;
        for (int i = first; i < positions.size(); i++) {
            Write write = LOG.get(positions.get(i));
            if (write.name().equals(exactName)) {
                exactState = write.op() == Op.REMOVE ? 1 : 2;
            }
            if (write.name().equals(everyName)) {
                everyState = write.op() == Op.REMOVE ? 1 : 2;
            }
        }
        return resolveHeld(index, label, stack, exactName, everyName, exactState, everyState);
    }

    private static boolean resolveHeld(LabelIndex<ItemStack> index, Label<ItemStack> label, ItemStack stack,
            String exactName, String everyName, int exactState, int everyState) {
        if (exactState == 0 && everyState == 0) {
            return index.has(label, stack);
        }
        boolean exactHeld = exactState == 2;
        boolean everyHeld = everyState == 2;
        if (exactState == 0 || everyState == 0) {
            String untouched = exactState == 0 ? exactName : everyName;
            boolean base = indexOf(index.plain(label), untouched) >= 0;
            if (exactState == 0) {
                exactHeld = base;
            } else {
                everyHeld = base;
            }
        }
        return exactHeld || everyHeld || index.tests(label, stack);
    }

    /**
     * Recipes parse on several threads, so a new name's mirror exists before its id is published.
     */
    private static int assign(String name) {
        synchronized (LOCK) {
            int id = IDS.getOrDefault(name, -1);
            if (id >= 0) {
                return id;
            }
            int next = NAMES.size();
            MirrorList mirror = new MirrorList(next);
            Label<ItemStack> label = Labels.ITEM.label(label(name));
            LABELS.add(label);
            MIRRORS.add(mirror);
            NAMES.add(name);
            List<ItemStack> contents = contents(installed, next, pendingFrom(installed));
            mirror.show(contents, tested(installed, next));

            // What the name shows from its first ask counts as entered, not as an event fired from getOreID
            for (int i = 0; i < contents.size(); i++) {
                ANNOUNCED.add(name + '\0' + Labels.ITEM.name(contents.get(i)));
            }
            ALIASES.merge(label, new int[] { next }, (was, _) -> grow(was, next));
            IDS.put(name, next);
            idsBySet = Obj2ObjMap.concurrent();
            return next;
        }
    }

    private static boolean linked(String name) {
        return !OreNames.alias(name) || LINKED.contains(name);
    }

    /**
     * Links a misspelling to its label the first time a mod writes to it, and shows the label's contents. Holds
     * {@code LOCK}.
     */
    private static void link(int id) {
        String name = NAMES.get(id);
        if (OreNames.alias(name) && LINKED.add(name)) {
            idsBySet = Obj2ObjMap.concurrent();
            ((MirrorList) MIRRORS.get(id)).show(contents(installed, id, pendingFrom(installed)), tested(installed, id));
        }
    }

    /**
     * The ids of the names that map to {@code label}, excluding unlinked misspellings. Usually the array in
     * {@code ALIASES} itself.
     */
    private static int[] linkedIds(Label<ItemStack> label) {
        int[] ids = ALIASES.getOrDefault(label, NO_IDS);
        for (int id : ids) {
            if (!linked(NAMES.get(id))) {
                return Arrays.stream(ids).filter(each -> linked(NAMES.get(each))).toArray();
            }
        }
        return ids;
    }

    private static int[] grow(int[] ids, int id) {
        int[] out = Arrays.copyOf(ids, ids.length + 1);
        out[ids.length] = id;
        return out;
    }

    private static List<ItemStack> contents(LabelIndex<ItemStack> index, int id, long from) {
        if (!linked(NAMES.get(id))) {
            return List.of();
        }
        Label<ItemStack> label = LABELS.get(id);
        List<ItemStack> base = index.plain(label);
        IntList positions = LOG_BY_LABEL.get(label);
        if (positions == null) {
            return base;
        }
        int first = firstAtLeast(positions, from);
        if (first >= positions.size()) {
            return base;
        }
        Obj2ObjLinkedMap<String, ItemStack> out = new Obj2ObjLinkedMap<>();
        for (int i = 0; i < base.size(); i++) {
            ItemStack stack = base.get(i);
            out.putIfAbsent(Labels.ITEM.name(stack), stack);
        }
        for (int i = first; i < positions.size(); i++) {
            Write write = LOG.get(positions.get(i));
            if (write.op() == Op.REMOVE) {
                out.remove(write.name());
            } else if (write.op() == Op.FIRST) {
                out.remove(write.name());
                out.put(write.name(), write.stack());
                out.moveToFirst(write.name());
            } else {
                out.putIfAbsent(write.name(), write.stack());
            }
        }
        return out.valueStream().toList();
    }

    /**
     * Example stacks of the elements with an NBT test, which {@code OreDictionary.getOres} hides because mods compare
     * its stacks by item and meta.
     */
    private static List<ItemStack> tested(LabelIndex<ItemStack> index, int id) {
        return linked(NAMES.get(id)) ? index.tested(LABELS.get(id)).valueStream().toList() : List.of();
    }

    /**
     * {@code OreDictionary.itemMatches} without strict matching.
     */
    private static boolean matches(ItemStack target, ItemStack input) {
        return target.getItem() == input.getItem()
                && (target.getMetadata() == Labels.WILDCARD || target.getMetadata() == input.getMetadata());
    }

    private static int indexOf(List<ItemStack> stacks, String element) {
        for (int i = 0; i < stacks.size(); i++) {
            if (Labels.ITEM.name(stacks.get(i)).equals(element)) {
                return i;
            }
        }
        return -1;
    }

    private static boolean sameElements(List<ItemStack> a, List<ItemStack> b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            if (a.get(i) != b.get(i)) {
                return false;
            }
        }
        return true;
    }

    private static void log(Write write) {
        int position = LOG.size();
        LOG_BY_ITEM.computeIfAbsent(write.stack().getItem(), _ -> IntList.create()).add(position);
        LOG_BY_LABEL.computeIfAbsent(LABELS.get(write.id()), _ -> IntList.create()).add(position);
        LOG.add(write);
        writes = LOG.size();
    }

    /**
     * How many writes the index already holds. A synced index holds every one.
     */
    private static long pendingFrom(LabelIndex<ItemStack> index) {
        return Math.max(0, index.stamp());
    }

    private static int firstAtLeast(IntList sorted, long target) {
        int lo = 0;
        int hi = sorted.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (sorted.get(mid) < target) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo;
    }

    private enum Op {

        CODE,
        ADD,
        FIRST,
        REMOVE

    }

    /**
     * Snapshot pair returned from a single volatile read of a {@link MirrorList}.
     */
    public record View(List<ItemStack> matching, boolean tested) { }

    /**
     * An append-only list that readers walk without a lock. Appends hold {@code LOCK}, and the array doubles, so ids
     * cost amortized constant time rather than a full copy each.
     */
    private static final class Column<T> extends AbstractList<T> implements RandomAccess {

        private volatile Object[] values = new Object[64];
        private volatile int size;

        @Override
        @SuppressWarnings("unchecked")
        public T get(int index) {
            int size = this.size;
            if (index < 0 || index >= size) {
                throw new IndexOutOfBoundsException(index);
            }
            return (T) values[index];
        }

        @Override
        public int size() {
            return size;
        }

        @Override
        public boolean add(T value) {
            Object[] values = this.values;
            if (size == values.length) {
                values = Arrays.copyOf(values, size * 2);
            }
            values[size] = value;
            this.values = values;
            size++;
            return true;
        }

    }

    /**
     * {@code containsKey} also accepts names that {@link #exists} recognises. The first {@code get} assigns their id.
     */
    private static final class NameIds extends AbstractMap<String, Integer> {

        @Override
        public boolean containsKey(Object key) {
            return key instanceof String name && (IDS.containsKey(name) || exists(name));
        }

        @Override
        public Integer get(Object key) {
            return containsKey(key) ? id((String) key) : null;
        }

        @Override
        public Set<Entry<String, Integer>> entrySet() {
            return new AbstractSet<>() {

                @Override
                public Iterator<Entry<String, Integer>> iterator() {
                    return IntStream.range(0, NAMES.size()).mapToObj(id -> Map.entry(NAMES.get(id), id)).iterator();
                }

                @Override
                public int size() {
                    return NAMES.size();
                }

            };
        }

    }

    private record Write(int id, ItemStack stack, String name, Op op) implements Named { }

    private record Edits(Obj2ObjOrderedMap<String, ItemStack> added,
            Obj2ObjMap<String, ItemStack> removed,
            Set<String> first) {

        Edits() {
            this(Obj2ObjMap.linked(), Obj2ObjMap.create(), new HashSet<>());
        }

    }

}
