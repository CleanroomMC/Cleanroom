/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.unify;

import com.cleanroommc.cleanroom.compatibility.unify.UniDictConfig;
import com.cleanroommc.cleanroom.label.Label;
import com.cleanroommc.cleanroom.label.LabelIndex;
import com.cleanroommc.cleanroom.label.LabelableImpl;
import com.cleanroommc.cleanroom.label.Labels;
import com.cleanroommc.cleanroom.label.legacy.OreLabels;
import com.cleanroommc.cleanroom.marshal.Marshals;
import com.cleanroommc.cleanroom.strata.Decoder;
import com.cleanroommc.cleanroom.strata.Reported;
import com.cleanroommc.cleanroom.strata.StrataPipeline;
import com.cleanroommc.cleanroom.strata.Vein;
import com.cleanroommc.cleanroom.strata.event.VeinChangedEvent;
import com.cleanroommc.cleanroom.strata.merge.Deposit;
import com.cleanroommc.cleanroom.strata.sync.SyncSchema;
import com.cleanroommc.cleanroom.unify.UnifyRules.Target;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.FileSchema;
import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.cleanroom.util.Namespaced;
import com.cleanroommc.vectra.api.map.ints.Int2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2IntMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonSyntaxException;
import org.jspecify.annotations.Nullable;

import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.util.JsonUtils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;

/**
 * Picks one element of each unified item label as its main one, and replaces the others with it. The item labels
 * order each unified label as they bake, so its main element comes first in the label, in {@code OreDictionary} and on
 * every client.
 * <p>
 * Call {@link #live()} for the current game thread's labels and rules, or {@link #of} for a specific
 * {@link LabelIndex} and {@link UnifyRules}. A mod that keeps unified items in its own tables rebuilds them from
 * {@link VeinChangedEvent}, and once more itself after it fills them:
 * {@snippet lang = java:
 * @Subscribe
 * static void changed(VeinChangedEvent event) {
 *     if (event.vein() == Labels.ITEM.vein() || event.vein() == Unification.RULES) {
 *         Unification unification = Unification.live();
 *         rebuild(unification.isEnabled("mymod") ? unification : null);
 *     }
 * }
 * }
 */
public final class Unification implements Iterable<Unification.Unified> {

    /**
     * {@code data/<namespace>/unify.json}, one file per namespace, merged in layer order by {@link UnifyRules#merge}.
     */
    public static final Vein<JsonObject, UnifyRules> RULES = Vein
            .server("unify", Decoder.json(FileSchema.FIRST, Unification::decode))
            .merge(Unification::merge)
            .empty(UnifyRules.NONE)
            .namespaceFile()
            .entries(UniDictConfig::rules)
            .sync(SyncSchema.version(1, Marshals.JSON_OBJECT.xmap(UnifyRules::read, UnifyRules::json)).whole())
            .build();

    private static volatile @Nullable Unification first;
    private static volatile @Nullable Unification second;
    private static volatile boolean initialized;

    private final LabelIndex<ItemStack> index;
    private final UnifyRules rules;
    private final Map<Namespaced, Unified> unified;
    private final Obj2ObjMap<Item, Variants> items = Obj2ObjMap.identity();

    private Unification(LabelIndex<ItemStack> index, UnifyRules rules, Map<Namespaced, Target> targets) {
        this.index = index;
        this.rules = rules;
        for (String name : rules.ignore()) {
            try {
                if (LabelableImpl.isTested(name)) {
                    throw new JsonSyntaxException("it ignores items whole, so it takes no NBT test");
                }
                Labels.ITEM
                        .read(name)
                        .forEach(stack -> items.computeIfAbsent(stack.getItem(), _ -> new Variants())
                                .put(stack.getMetadata(), Variants.IGNORED));
            } catch (JsonParseException e) {
                CleanroomLog.unify().warn("Skipping '{}' in unify.json's ignore list: {}", name, e.getMessage());
            }
        }
        Obj2ObjOrderedMap<Namespaced, Unified> out = Obj2ObjMap.linked();
        targets.forEach((id, target) -> {
            // Keep-one trims still map to the label's main
            // A replacement would lose the tag an NBT test asks for, so tested elements stay out
            Label<ItemStack> handle = Labels.ITEM.label(id);
            List<ItemStack> elements = new ArrayList<>(index.plain(handle));
            elements.addAll(index.trimmed(handle));
            ItemStack main = null;
            for (ItemStack stack : elements) {
                if (stack.getMetadata() != Labels.WILDCARD) {
                    main = stack;
                    break;
                }
            }
            if (main == null) {
                return;
            }
            Unified label = new Unified(id, target.resource(), target.kind(), main, List.copyOf(elements));
            out.put(id, label);
            for (ItemStack element : elements) {
                items.computeIfAbsent(element.getItem(), _ -> new Variants()).put(element.getMetadata(), label);
            }
        });
        this.unified = Collections.unmodifiableMap(out.asMap());
    }

    /**
     * This game thread's unification, from its side's live item labels and rules.
     */
    public static Unification live() {
        LabelIndex<ItemStack> index = Labels.ITEM.live();
        UnifyRules rules = RULES.live();
        Unification cached = first;
        if (cached != null && cached.index == index && cached.rules == rules) {
            return cached;
        }
        cached = second;
        if (cached != null && cached.index == index && cached.rules == rules) {
            return cached;
        }
        Unification built = of(index, rules);
        second = first;
        first = built;
        return built;
    }

    public static Unification of(LabelIndex<ItemStack> index, UnifyRules rules) {
        return new Unification(index, rules, targets(rules, index.labels()));
    }

    /**
     * The item labelable's arranger.
     */
    public static BiFunction<Namespaced, Obj2ObjOrderedMap<String, ItemStack>, Obj2ObjOrderedMap<String, ItemStack>> arranger(Set<Namespaced> labels) {
        // A bake outside a reload, such as a test's, has no rules to read
        UnifyRules rules = StrataPipeline.preparing() ? RULES.prepared() : UnifyRules.NONE;
        return arranger(rules.unidict() && !initialized ? UnifyRules.NONE : rules, labels);
    }

    static BiFunction<Namespaced, Obj2ObjOrderedMap<String, ItemStack>, Obj2ObjOrderedMap<String, ItemStack>> arranger(
            UnifyRules rules, Set<Namespaced> labels) {
        Map<Namespaced, Target> targets = targets(rules, labels);
        if (targets.isEmpty()) {
            return (_, elements) -> elements;
        }
        return (label, elements) -> {
            Target target = targets.get(label);
            if (target == null || elements.size() < 2) {
                return elements;
            }
            List<Map.Entry<String, ItemStack>> plain = new ArrayList<>(elements.size());
            List<Map.Entry<String, ItemStack>> tested = new ArrayList<>(0);
            Obj2IntMap<Item> firstSeen = Obj2IntMap.identity();
            int index = 0;
            for (Map.Entry<String, ItemStack> entry : elements.asMap().entrySet()) {
                if (LabelableImpl.isTested(entry.getKey())) {
                    tested.add(entry);
                } else {
                    firstSeen.putIfAbsent(entry.getValue().getItem(), index);
                    plain.add(entry);
                }
                index++;
            }
            Obj2ObjOrderedMap<String, ItemStack> out = Obj2ObjMap.linked(elements.size());
            if (!plain.isEmpty()) {
                List<String> owners = rules.owners(target);
                Obj2IntMap<String> ownerRanks = Obj2IntMap.create(owners.size());
                for (int i = 0; i < owners.size(); i++) {
                    ownerRanks.putIfAbsent(owners.get(i), i);
                }
                plain.sort((left, right) -> {
                    ItemStack a = left.getValue();
                    ItemStack b = right.getValue();
                    if (a.getItem() == b.getItem()) {
                        return Integer.compare(a.getMetadata(), b.getMetadata());
                    }
                    int byOwner = Integer.compare(ownerRanks.getOrDefault(owner(a), Integer.MAX_VALUE),
                            ownerRanks.getOrDefault(owner(b), Integer.MAX_VALUE));
                    return byOwner != 0
                            ? byOwner
                            : Integer.compare(firstSeen.get(a.getItem()), firstSeen.get(b.getItem()));
                });
                String mainName = rules.main().get(label);
                Map.Entry<String, ItemStack> selected = null;
                Map.Entry<String, ItemStack> fallback = null;
                for (Map.Entry<String, ItemStack> entry : plain) {
                    if (mainName != null && mainName.equals(entry.getKey())) {
                        selected = entry;
                        break;
                    }
                    if (fallback == null && entry.getValue().getMetadata() != Labels.WILDCARD) {
                        fallback = entry;
                    }
                }
                if (selected == null) {
                    if (mainName != null) {
                        Reported.warn(CleanroomLog.unify(),
                                "unify.json names '" + mainName + "' as the main element of '" + label
                                        + "', which doesn't hold it");
                    }
                    selected = fallback == null ? plain.getFirst() : fallback;
                }
                out.put(selected.getKey(), selected.getValue());
                boolean trim = rules.keepOne().labels().picks(target);
                for (Map.Entry<String, ItemStack> entry : plain) {
                    if (entry != selected && (!trim || rules.keepOne().owners().contains(owner(entry.getValue())))) {
                        out.put(entry.getKey(), entry.getValue());
                    }
                }
            }
            tested.forEach(entry -> out.put(entry.getKey(), entry.getValue()));
            return out;
        };
    }

    /**
     * {@code ModLoading.initializeMods}, after init. UniDict sorts and trims ore lists there, so what mods read from
     * them during init is what every mod registered.
     */
    static void initialized() {
        initialized = true;
        if (RULES.live().unidict()) {
            Labels.ITEM.vein().prepareNow();
        }
    }

    static boolean isInitialized() {
        return initialized;
    }

    static Map<Namespaced, Target> targets(UnifyRules rules, Set<Namespaced> labels) {
        Map<Namespaced, Target> out = Obj2ObjMap.<Namespaced, Target>linked().asMap();
        if (rules.unidict()) {
            UniDictConfig.resources(rules, labels).forEach((resource, metal) -> {
                if (metal) {
                    add(out, labels, rules, resource, rules.kinds());
                }
                add(out, labels, rules, resource, rules.resourceKinds().getOrDefault(resource, List.of()));
            });
        } else {
            for (String resource : rules.resources()) {
                add(out, labels, rules, resource, rules.kinds());
            }
            rules.resourceKinds().forEach((resource, kinds) -> add(out, labels, rules, resource, kinds));
        }
        for (Namespaced label : rules.labels()) {
            if (labels.contains(label)) {
                out.putIfAbsent(label, new Target(label, null, null));
            }
        }
        return out;
    }

    static String owner(ItemStack stack) {
        Namespaced name = stack.getItem().getRegistryName();
        return name == null ? "" : name.namespace();
    }

    private static JsonObject decode(JsonElement json) {
        JsonObject object = JsonUtils.getJsonObject(json, "unify");
        UnifyRules.read(object);
        return object;
    }

    /**
     * A later file's id moves to the end, and a removal takes its id out, before the files fold in order.
     */
    private static UnifyRules merge(List<Deposit<JsonObject>> entries) {
        Obj2ObjOrderedMap<Namespaced, JsonObject> files = Obj2ObjMap.linked();
        for (Deposit<JsonObject> entry : entries) {
            if (entry.value() != null && entry.source().source() == null) {
                try {
                    UnifyRules.read(entry.value());
                } catch (JsonParseException e) {
                    Reported.warn(CleanroomLog.unify(),
                            "[unify] Skipping '" + entry.id() + "' from '" + entry.source().name() + "': "
                                    + e.getMessage());
                    continue;
                }
            }
            files.remove(entry.id());
            if (entry.value() != null) {
                files.put(entry.id(), entry.value());
            }
        }
        if (files.isEmpty()) {
            return UnifyRules.NONE;
        }
        JsonObject merged = new JsonObject();
        files.forEach((_, file) -> UnifyRules.merge(merged, file));
        return UnifyRules.read(merged);
    }

    private static void add(Map<Namespaced, Target> out, Set<Namespaced> labels, UnifyRules rules, String resource,
            List<String> kinds) {
        if (rules.excludeResources().contains(resource)) {
            return;
        }
        for (String kind : kinds) {
            Namespaced label = OreLabels.label(kind + resource);
            if (labels.contains(label)) {
                out.putIfAbsent(label, new Target(label, resource, kind));
            }
        }
    }

    private static int rank(List<String> owners, ItemStack stack) {
        int at = owners.indexOf(owner(stack));
        return at < 0 ? Integer.MAX_VALUE : at;
    }

    public LabelIndex<ItemStack> index() {
        return index;
    }

    public UnifyRules rules() {
        return rules;
    }

    public boolean isEnabled(String id) {
        return rules.integration(id);
    }

    public boolean isEnabled(String id, boolean fallback) {
        return rules.integration(id, fallback);
    }

    public Collection<Unified> unified() {
        return unified.values();
    }

    @Override
    public Iterator<Unified> iterator() {
        return unified.values().iterator();
    }

    public @Nullable Unified label(Namespaced id) {
        return unified.get(Identifier.of(id));
    }

    /**
     * The unified label {@code stack} belongs to, null for one that isn't unified or is ignored.
     */
    public @Nullable Unified of(ItemStack stack) {
        Variants variants = stack.isEmpty() ? null : items.get(stack.getItem());
        return variants == null
                ? null
                : rules.unidict() ? variants.exact(stack.getMetadata()) : variants.get(stack.getMetadata());
    }

    /**
     * The main element in place of {@code stack}, with its count. The same instance when nothing changes, as for a
     * tagged stack, whose tag another item may not understand. UniDict's rules drop the tag instead.
     */
    public ItemStack main(ItemStack stack) {
        boolean tagged = stack.hasTagCompound();
        Unified label = tagged && !rules.unidict() ? null : of(stack);
        if (label == null || !tagged && label.isMain(stack)) {
            return stack;
        }
        ItemStack main = label.main().copy();
        main.setCount(stack.getCount());
        return main;
    }

    /**
     * Where {@code stack}'s owner ranks among its unified label's owners, lowest first. {@link Integer#MAX_VALUE} for
     * an unlisted owner or a stack that isn't unified.
     */
    public int rank(ItemStack stack) {
        Unified label = of(stack);
        if (label == null) {
            return Integer.MAX_VALUE;
        }
        return rank(rules.owners(label.target()), stack);
    }

    private static final class Variants {

        // Ignored meta must suppress the wildcard even if it has no exact label
        private static final Object IGNORED = new Object();

        private @Nullable Object every;
        private Object[] dense = {};
        private @Nullable Int2ObjMap<Object> sparse;

        void put(int meta, Object value) {
            if (meta == Labels.WILDCARD) {
                if (every == null) {
                    every = value;
                }
            } else if (meta >= 0 && meta < 64) {
                if (meta >= dense.length) {
                    dense = Arrays.copyOf(dense, meta == 0 ? 1 : Integer.highestOneBit(meta) << 1);
                }
                if (dense[meta] == null) {
                    dense[meta] = value;
                }
            } else {
                if (sparse == null) {
                    sparse = Int2ObjMap.create();
                }
                sparse.putIfAbsent(meta, value);
            }
        }

        /**
         * UniDict's match, where an every-meta element stands for itself only.
         */
        @Nullable
        Unified exact(int meta) {
            Object exact = meta == Labels.WILDCARD ? every : lookup(meta);
            return exact == IGNORED ? null : (Unified) exact;
        }

        @Nullable
        Unified get(int meta) {
            if (every == IGNORED) {
                return null;
            }
            Object exact = lookup(meta);
            return exact == IGNORED ? null : (Unified) (exact == null ? every : exact);
        }

        private @Nullable Object lookup(int meta) {
            return meta >= 0 && meta < dense.length ? dense[meta] : sparse == null ? null : sparse.get(meta);
        }

    }

    /**
     * @param resource null for a label from {@link UnifyRules#labels()}
     * @param kind     null for a label from {@link UnifyRules#labels()}
     * @param main     its first element that names one meta
     * @param elements its elements, then what keep-one took out of it
     */
    public record Unified(Namespaced label,
            @Nullable String resource,
            @Nullable String kind,
            ItemStack main,
            List<ItemStack> elements) implements Iterable<ItemStack> {

        public boolean isMain(ItemStack stack) {
            return stack.getItem() == main.getItem() && stack.getMetadata() == main.getMetadata();
        }

        /**
         * Whether an element names {@code stack}'s item and meta, or its item with every meta.
         */
        public boolean has(ItemStack stack) {
            for (ItemStack element : elements) {
                if (element.getItem() == stack.getItem()
                        && (element.getMetadata() == stack.getMetadata() || element.getMetadata() == Labels.WILDCARD)) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public Iterator<ItemStack> iterator() {
            return elements.iterator();
        }

        Target target() {
            return new Target(label, resource, kind);
        }

    }

}
