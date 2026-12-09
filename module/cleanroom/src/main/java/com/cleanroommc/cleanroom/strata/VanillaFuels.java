/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata;

import com.cleanroommc.cleanroom.common.MinecraftMarshals;
import com.cleanroommc.cleanroom.label.LabelIndex;
import com.cleanroommc.cleanroom.label.Labels;
import com.cleanroommc.cleanroom.marshal.Marshal;
import com.cleanroommc.cleanroom.strata.merge.Deposit;
import com.cleanroommc.cleanroom.strata.sync.SyncSchema;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.FileSchema;
import com.cleanroommc.cleanroom.util.Namespaced;
import com.cleanroommc.vectra.api.map.ints.Int2IntMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.set.objs.ObjOrderedSet;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSyntaxException;
import org.jspecify.annotations.Nullable;

import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.util.JsonUtils;
import net.minecraftforge.event.furnace.FurnaceFuelBurnTimeEvent;
import net.minecraftforge.oredict.OreDictionary;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Data-driven furnace fuel burn times at {@code data/<namespace>/fuels.json}. A burn time of {@code 0} disables an
 * item or label as fuel.
 */
public final class VanillaFuels {

    private static final Marshal<ResolvedFuel> ENTRY_MARSHAL = Marshal.of((out, entry) -> out.write(entry.stack(),
                    MinecraftMarshals.ITEM_STACK)
                    .varUnsignedInt(entry.ticks())
                    .varUnsignedInt(entry.order()),
            in -> new ResolvedFuel(in.read(MinecraftMarshals.ITEM_STACK), in.varUnsignedInt(), in.varUnsignedInt()));
    private static final Marshal<Fuels> FUELS_MARSHAL = Marshal.of((out, fuels) -> out.list(fuels.ids(),
                    MinecraftMarshals.NAMESPACED)
                    .list(fuels.entries(), ENTRY_MARSHAL),
            in -> Fuels.of(in.list(MinecraftMarshals.NAMESPACED), in.list(ENTRY_MARSHAL)));

    public static final Vein<JsonObject, Fuels> FUELS = Vein
            .server("fuels", Decoder.json(FileSchema.FIRST, VanillaFuels::decode))
            .merge(VanillaFuels::merge)
            .empty(Fuels.EMPTY)
            .namespaceFile()
            .after(Labels.ITEM.vein())
            .sync(SyncSchema.version(1, FUELS_MARSHAL).whole())
            .build();

    private VanillaFuels() { }

    public static void onBurnTime(FurnaceFuelBurnTimeEvent event) {
        int burnTime = FUELS.live().burnTime(event.getItemStack());
        if (burnTime >= 0) {
            event.setBurnTime(burnTime);
        }
    }

    static JsonObject decode(JsonElement json) {
        JsonObject object = JsonUtils.getJsonObject(json, "fuels");
        if (object.has("replace")) {
            JsonElement replace = object.get("replace");
            if (!(replace instanceof JsonPrimitive primitive) || !primitive.isBoolean()) {
                throw new JsonSyntaxException("Expected 'replace' to be a boolean");
            }
        }
        if (!object.has("values")) {
            throw new JsonSyntaxException("Expected 'values' object in fuels.json");
        }
        JsonObject values = JsonUtils.getJsonObject(object, "values");
        for (Map.Entry<String, JsonElement> entry : values.entrySet()) {
            parseTicks(entry.getKey(), entry.getValue());
        }
        return object;
    }

    static Fuels merge(List<Deposit<JsonObject>> entries) {
        LabelIndex<ItemStack> index = StrataPipeline.preparing() ? Labels.ITEM.vein().prepared() : Labels.ITEM.live();
        return merge(entries, index);
    }

    static Fuels merge(List<Deposit<JsonObject>> entries, LabelIndex<ItemStack> index) {
        List<Deposit<JsonObject>> surviving = new ArrayList<>();
        for (Deposit<JsonObject> entry : entries) {
            if (entry.value() == null) {
                surviving.removeIf(d -> d.id().equals(entry.id()));
            } else {
                if (entry.source().source() == null) {
                    try {
                        decode(entry.value());
                    } catch (JsonParseException e) {
                        Reported.warn(CleanroomLog.strata(),
                                "[fuels] Skipping '" + entry.id() + "' from '" + entry.source().name() + "': "
                                        + e.getMessage());
                        continue;
                    }
                }
                if (entry.value().has("replace") && entry.value().get("replace").getAsBoolean()) {
                    surviving.removeIf(d -> d.id().equals(entry.id()));
                }
                surviving.add(entry);
            }
        }
        if (surviving.isEmpty()) {
            return Fuels.EMPTY;
        }
        ObjOrderedSet<Namespaced> ids = ObjSet.linked();
        List<ResolvedFuel> resolved = new ArrayList<>();
        int order = 0;
        for (Deposit<JsonObject> file : surviving) {
            ids.add(file.id());
            JsonObject values = file.value().getAsJsonObject("values");
            for (Map.Entry<String, JsonElement> rule : values.entrySet()) {
                String target = rule.getKey();
                int ticks = parseTicks(target, rule.getValue());
                List<ItemStack> stacks = VanillaSmelting.ItemSpec
                        .parse(target, "the fuels of " + file.id().namespace())
                        .resolve(index);
                for (ItemStack stack : stacks) {
                    resolved.add(new ResolvedFuel(stack, ticks, order));
                }
                if (stacks.isEmpty()) {
                    Reported.warn(CleanroomLog.strata(),
                            "[fuels] Skipping '" + target + "' in " + file.id() + ": it resolved to no items");
                } else {
                    order++;
                }
            }
        }
        return Fuels.of(ids, resolved);
    }

    private static int parseTicks(String key, JsonElement element) {
        if (!(element instanceof JsonPrimitive primitive) || !primitive.isNumber()) {
            throw new JsonSyntaxException("Expected integer burn time for fuel '" + key + "'");
        }
        double value = primitive.getAsDouble();
        if (!Double.isFinite(value) || value != Math.rint(value) || value < 0 || value > Integer.MAX_VALUE) {
            throw new JsonSyntaxException("Fuel burn time for '" + key + "' must be a non-negative integer, got "
                            + primitive.getAsString());
        }
        return (int) value;
    }

    public record ResolvedFuel(ItemStack stack, int ticks, int order) { }

    public static final class Fuels implements Iterable<ResolvedFuel> {

        public static final Fuels EMPTY = new Fuels(Set.of(), List.of(), Obj2ObjMap.of());

        private final Set<Namespaced> ids;
        private final List<ResolvedFuel> entries;
        private final Obj2ObjMap<Item, Slot> slots;

        private Fuels(Set<Namespaced> ids, List<ResolvedFuel> entries, Obj2ObjMap<Item, Slot> slots) {
            this.ids = ids;
            this.entries = entries;
            this.slots = slots;
        }

        private static Fuels of(Iterable<Namespaced> ids, List<ResolvedFuel> entries) {
            ObjOrderedSet<Namespaced> idSet = ObjSet.linked();
            ids.forEach(idSet::add);
            Obj2ObjMap<Item, Slot> slots = Obj2ObjMap.identity();
            for (ResolvedFuel entry : entries) {
                if (entry.stack().isEmpty()) {
                    continue;
                }
                Slot slot = slots.computeIfAbsent(entry.stack().getItem(), _ -> new Slot());
                slot.put(entry.stack().getMetadata(), entry.ticks(), entry.order());
            }
            return new Fuels(Collections.unmodifiableSet(idSet.asSet()), List.copyOf(entries), slots);
        }

        public Set<Namespaced> ids() {
            return ids;
        }

        public List<ResolvedFuel> entries() {
            return entries;
        }

        @Override
        public Iterator<ResolvedFuel> iterator() {
            return entries.iterator();
        }

        /**
         * Returns the overridden burn time in ticks ({@code 0} disables fuel), or {@code -1} if no rule matches.
         */
        public int burnTime(ItemStack stack) {
            if (stack.isEmpty() || slots.isEmpty()) {
                return -1;
            }
            Slot slot = slots.get(stack.getItem());
            return slot == null ? -1 : slot.get(stack.getMetadata());
        }

        private static final class Slot {

            private int wildcardTicks = -1;
            private int wildcardOrder = -1;
            private @Nullable Int2IntMap metaTicks;
            private @Nullable Int2IntMap metaOrders;

            void put(int meta, int ticks, int order) {
                if (meta == OreDictionary.WILDCARD_VALUE) {
                    if (order >= wildcardOrder) {
                        wildcardOrder = order;
                        wildcardTicks = ticks;
                    }
                    return;
                }
                if (metaTicks == null) {
                    metaTicks = Int2IntMap.create();
                    metaOrders = Int2IntMap.create();
                }
                int previous = metaOrders.getOrDefault(meta, -1);
                if (order >= previous) {
                    metaOrders.put(meta, order);
                    metaTicks.put(meta, ticks);
                }
            }

            int get(int meta) {
                int exactOrder = meta == OreDictionary.WILDCARD_VALUE || metaOrders == null
                        ? -1
                        : metaOrders.getOrDefault(meta, -1);
                if (exactOrder < 0 && wildcardOrder < 0) {
                    return -1;
                }
                // Later rules win regardless of specificity; on equal order (same rule), exact beats wildcard
                return exactOrder >= wildcardOrder ? metaTicks.getOrDefault(meta, -1) : wildcardTicks;
            }

        }

    }

}
