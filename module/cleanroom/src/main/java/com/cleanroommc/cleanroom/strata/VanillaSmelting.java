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
import com.cleanroommc.cleanroom.strata.merge.Merged;
import com.cleanroommc.cleanroom.strata.merge.Overrides;
import com.cleanroommc.cleanroom.strata.merge.StrataMerge;
import com.cleanroommc.cleanroom.strata.sync.SyncSchema;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.FileSchema;
import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.cleanroom.util.Namespaced;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSyntaxException;
import org.jspecify.annotations.Nullable;

import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.JsonToNBT;
import net.minecraft.nbt.NBTException;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.JsonUtils;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.common.registry.ForgeRegistries;
import net.minecraftforge.oredict.OreDictionary;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Data-driven furnace smelting recipes and removals at {@code data/<namespace>/smelting/*.json}.
 */
public final class VanillaSmelting {

    private static final Marshal<Rule> RULE_MARSHAL = Marshal.of((out, rule) -> {
                switch (rule) {
                    case Rule.Add add ->
                            out.int8(0)
                                    .list(add.inputs(), MinecraftMarshals.ITEM_STACK)
                                    .write(add.output(), MinecraftMarshals.ITEM_STACK)
                                    .float32(add.xp());
                    case Rule.Remove remove ->
                            out.int8(1)
                                    .booleanValue(remove.filterInputs())
                                    .list(remove.inputs(), MinecraftMarshals.ITEM_STACK)
                                    .booleanValue(remove.filterOutputs())
                                    .list(remove.outputs(), MinecraftMarshals.ITEM_STACK);
                    default -> throw new IllegalStateException("Unexpected smelting rule: " + rule);
                }
            },
            in -> switch (in.int8()) {
                case 0 ->
                        new Rule.Add(in.list(MinecraftMarshals.ITEM_STACK), in.read(MinecraftMarshals.ITEM_STACK),
                                in.float32());
                case 1 ->
                        new Rule.Remove(in.booleanValue(), in.list(MinecraftMarshals.ITEM_STACK), in.booleanValue(),
                                in.list(MinecraftMarshals.ITEM_STACK));
                default -> throw new IllegalArgumentException("Unknown smelting rule kind");
            });
    private static final Marshal<Smelting> SMELTING_MARSHAL = Marshal.of((out, smelting) -> out.map(smelting.rules(),
                    MinecraftMarshals.NAMESPACED, RULE_MARSHAL),
            in -> new Smelting(in.map(MinecraftMarshals.NAMESPACED, RULE_MARSHAL)));

    public static final Vein<Entry, Smelting> SMELTING = Vein
            .server("smelting", Decoder.json(FileSchema.FIRST, VanillaSmelting::decode))
            .merge(VanillaSmelting::bake)
            .empty(Smelting.EMPTY)
            .after(Labels.ITEM.vein())
            .sync(SyncSchema.version(1, SMELTING_MARSHAL).whole())
            .build();

    private VanillaSmelting() { }

    static Entry decode(JsonElement json) {
        JsonObject object = JsonUtils.getJsonObject(json, "smelting");
        if (object.has("remove")) {
            JsonElement removeElement = object.get("remove");
            if (!(removeElement instanceof JsonPrimitive remove) || !remove.isBoolean() || !remove.getAsBoolean()) {
                throw new JsonSyntaxException("Expected 'remove' to be true");
            }
            if (object.has("xp")) {
                throw new JsonSyntaxException("Smelting removal rules cannot specify 'xp'");
            }
            if (!object.has("input") && !object.has("output")) {
                throw new JsonSyntaxException("Smelting removal rules must specify 'input' and/or 'output'");
            }
            List<ItemSpec> inputs = object.has("input") ? parseItems(object.get("input"), "input") : List.of();
            List<ItemSpec> outputs = object.has("output") ? parseItems(object.get("output"), "output") : List.of();
            return new Entry.Remove(inputs, outputs);
        }
        if (!object.has("input") || !object.has("output")) {
            throw new JsonSyntaxException("Smelting recipes require both 'input' and 'output'");
        }
        List<ItemSpec> inputs = parseItems(object.get("input"), "input");
        OutputSpec output = parseOutput(object.get("output"));
        float xp = object.has("xp") ? parseXp(object.get("xp")) : 0.0F;
        return new Entry.Add(inputs, output, xp);
    }

    static Smelting bake(List<Deposit<Entry>> entries) {
        LabelIndex<ItemStack> index = StrataPipeline.preparing() ? Labels.ITEM.vein().prepared() : Labels.ITEM.live();
        return bake(entries, index);
    }

    static Smelting bake(List<Deposit<Entry>> entries, LabelIndex<ItemStack> index) {
        Overrides<Entry> merged = StrataMerge.overriding("smelting", entries);
        if (merged.byId().isEmpty()) {
            return Smelting.EMPTY;
        }
        Obj2ObjOrderedMap<Namespaced, Rule> rules = Obj2ObjMap.linked(merged.byId().size());
        for (Map.Entry<Namespaced, Merged<Entry>> entry : merged.byId().entrySet()) {
            Namespaced id = entry.getKey();
            Rule rule = resolve(id, entry.getValue().value(), index);
            if (rule != null) {
                rules.put(id, rule);
            }
        }
        return rules.isEmpty() ? Smelting.EMPTY : new Smelting(rules.asMap());
    }

    private static @Nullable Rule resolve(Namespaced id, Entry entry, LabelIndex<ItemStack> index) {
        return switch (entry) {
            case Entry.Add add -> {
                ItemStack output = resolveOutput(add.output());
                if (output.isEmpty()) {
                    Reported.warn(CleanroomLog.strata(),
                            "[smelting] Skipping '" + id + "': unknown output item '" + add.output().item() + "'");
                    yield null;
                }
                List<ItemStack> inputs = resolveSpecs(add.inputs(), index);
                if (inputs.isEmpty()) {
                    Reported.warn(CleanroomLog.strata(),
                            "[smelting] Skipping '" + id + "': input resolved to no items");
                    yield null;
                }
                yield new Rule.Add(inputs, output, add.xp());
            }
            case Entry.Remove remove -> {
                boolean filterInputs = !remove.inputs().isEmpty();
                boolean filterOutputs = !remove.outputs().isEmpty();
                List<ItemStack> inputs = filterInputs ? resolveSpecs(remove.inputs(), index) : List.of();
                List<ItemStack> outputs = filterOutputs ? resolveSpecs(remove.outputs(), index) : List.of();
                yield new Rule.Remove(filterInputs, inputs, filterOutputs, outputs);
            }
            default -> throw new IllegalStateException("Unexpected smelting entry: " + entry);
        };
    }

    private static ItemStack resolveOutput(OutputSpec spec) {
        Item item = ForgeRegistries.ITEMS.getValue(spec.item());
        if (item == null) {
            return ItemStack.EMPTY;
        }
        ItemStack stack = new ItemStack(item, spec.count(), spec.meta());
        if (spec.nbt() != null) {
            stack.setTagCompound(spec.nbt().copy());
        }
        return stack;
    }

    private static List<ItemStack> resolveSpecs(List<ItemSpec> specs, LabelIndex<ItemStack> index) {
        return specs.stream().flatMap(spec -> spec.resolve(index).stream()).toList();
    }

    private static List<ItemSpec> parseItems(JsonElement element, String field) {
        if (element.isJsonArray()) {
            JsonArray array = element.getAsJsonArray();
            if (array.isEmpty()) {
                throw new JsonSyntaxException("Smelting '" + field + "' array cannot be empty");
            }
            List<ItemSpec> out = new ArrayList<>(array.size());
            for (JsonElement item : array) {
                out.add(parseItemSpec(item, field));
            }
            return List.copyOf(out);
        }
        return List.of(parseItemSpec(element, field));
    }

    private static ItemSpec parseItemSpec(JsonElement element, String field) {
        if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) {
            return ItemSpec.parse(element.getAsString(), "smelting " + field);
        }
        JsonObject object = JsonUtils.getJsonObject(element, field);
        if (object.has("label")) {
            if (object.has("type") && !"cleanroom:label".equals(JsonUtils.getString(object, "type"))) {
                throw new JsonSyntaxException("Unsupported smelting " + field + " type: " + JsonUtils.getString(object,
                                        "type"));
            }
            return ItemSpec.label(JsonUtils.getString(object, "label"), "smelting " + field);
        }
        String name = JsonUtils.getString(object, "item");
        int meta = object.has("data")
                ? parseInt(object.get("data"), field + ".data", 0, OreDictionary.WILDCARD_VALUE)
                : 0;
        return new ItemSpec.ByItem(parseId(name, "smelting " + field + ".item"), meta);
    }

    private static OutputSpec parseOutput(JsonElement element) {
        if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) {
            ItemSpec.ByItem parsed = ItemSpec.item(element.getAsString(), "smelting output", 0,
                    OreDictionary.WILDCARD_VALUE - 1);
            return new OutputSpec(parsed.item(), parsed.meta(), 1, null);
        }
        JsonObject object = JsonUtils.getJsonObject(element, "output");
        ResourceLocation item = parseId(JsonUtils.getString(object, "item"), "smelting output.item");
        int meta = object.has("data")
                ? parseInt(object.get("data"), "output.data", 0, OreDictionary.WILDCARD_VALUE - 1)
                : 0;
        int count = object.has("count") ? parseInt(object.get("count"), "output.count", 1, Integer.MAX_VALUE) : 1;
        NBTTagCompound nbt = object.has("nbt") ? parseNbt(object.get("nbt")) : null;
        return new OutputSpec(item, meta, count, nbt);
    }

    private static ResourceLocation parseId(String raw, String where) {
        if (raw.isEmpty() || raw.indexOf(':') < 0) {
            throw new JsonSyntaxException("Expected 'ns:path' in " + where + ", got '" + raw + "'");
        }
        return new ResourceLocation(raw);
    }

    private static float parseXp(JsonElement element) {
        if (!(element instanceof JsonPrimitive primitive) || !primitive.isNumber()) {
            throw new JsonSyntaxException("Expected 'xp' to be a number");
        }
        float value = primitive.getAsFloat();
        if (!Float.isFinite(value) || value < 0.0F) {
            throw new JsonSyntaxException("Expected 'xp' to be a non-negative finite number, got " + value);
        }
        return value;
    }

    private static int parseInt(JsonElement element, String field, int min, int max) {
        if (!(element instanceof JsonPrimitive primitive) || !primitive.isNumber()) {
            throw new JsonSyntaxException("Expected '" + field + "' to be an integer");
        }
        double value = primitive.getAsDouble();
        if (!Double.isFinite(value) || value != Math.rint(value) || value < min || value > max) {
            throw new JsonSyntaxException("Expected '" + field + "' to be an integer in [" + min + ", " + max
                            + "], got " + primitive.getAsString());
        }
        return (int) value;
    }

    private static NBTTagCompound parseNbt(JsonElement element) {
        String snbt = element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()
                ? element.getAsString()
                : element.toString();
        try {
            return JsonToNBT.getTagFromJson(snbt);
        } catch (NBTException e) {
            throw new JsonSyntaxException("Invalid NBT in smelting output: " + e.getMessage(), e);
        }
    }

    private static boolean matches(ItemStack spec, ItemStack candidate) {
        return spec.getItem() == candidate.getItem()
                && (spec.getMetadata() == OreDictionary.WILDCARD_VALUE
                        || spec.getMetadata() == candidate.getMetadata());
    }

    private static boolean matchesAny(List<ItemStack> specs, ItemStack candidate) {
        for (ItemStack spec : specs) {
            if (matches(spec, candidate)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Inserts {@code input -> output} before any surviving wildcard entry for the same item so exact-meta overrides
     * are not shadowed by {@code FurnaceIndex}.
     */
    private static void putRecipe(Map<ItemStack, ItemStack> smelting, ItemStack input, ItemStack output) {
        boolean exact = input.getMetadata() != OreDictionary.WILDCARD_VALUE;
        List<Map.Entry<ItemStack, ItemStack>> wildcards = null;
        Iterator<Map.Entry<ItemStack, ItemStack>> it = smelting.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<ItemStack, ItemStack> existing = it.next();
            ItemStack key = existing.getKey();
            if (matches(input, key)) {
                it.remove();
            } else if (exact && key.getItem() == input.getItem() && key.getMetadata() == OreDictionary.WILDCARD_VALUE) {
                if (wildcards == null) {
                    wildcards = new ArrayList<>(1);
                }
                wildcards.add(Map.entry(key, existing.getValue()));
                it.remove();
            }
        }
        smelting.put(input.copy(), output.copy());
        if (wildcards != null) {
            for (Map.Entry<ItemStack, ItemStack> wildcard : wildcards) {
                smelting.put(wildcard.getKey(), wildcard.getValue());
            }
        }
    }

    public sealed interface Entry permits Entry.Add, Entry.Remove {

        record Add(List<ItemSpec> inputs, OutputSpec output, float xp) implements Entry { }

        record Remove(List<ItemSpec> inputs, List<ItemSpec> outputs) implements Entry { }

    }

    /**
     * The items a pack names, either through a label or one by one.
     */
    public sealed interface ItemSpec permits ItemSpec.ByLabel, ItemSpec.ByItem {

        /**
         * {@code #ns:path} for a label, else {@code ns:path[:meta]} with any meta when it names none.
         *
         * @param where names the place in errors
         */
        static ItemSpec parse(String raw, String where) {
            return raw.startsWith("#")
                    ? label(raw.substring(1), where)
                    : item(raw, where, OreDictionary.WILDCARD_VALUE, OreDictionary.WILDCARD_VALUE);
        }

        static ByLabel label(String raw, String where) {
            if (raw.isEmpty() || raw.indexOf(':') < 0) {
                throw new JsonSyntaxException("Expected '#ns:path' in " + where + ", got '#" + raw + "'");
            }
            return new ByLabel(Identifier.parse(raw));
        }

        static ByItem item(String raw, String where, int defaultMeta, int maxMeta) {
            int last = raw.lastIndexOf(':');
            if (last == raw.indexOf(':')) {
                return new ByItem(parseId(raw, where), defaultMeta);
            }
            int meta;
            try {
                meta = Integer.parseInt(raw.substring(last + 1));
            } catch (NumberFormatException e) {
                throw new JsonSyntaxException("Invalid meta in " + where + ": '" + raw + "'", e);
            }
            if (meta < 0 || meta > maxMeta) {
                throw new JsonSyntaxException("Meta out of range in " + where + ": '" + raw + "'");
            }
            return new ByItem(parseId(raw.substring(0, last), where), meta);
        }

        /**
         * Fresh stacks of every item this names, empty when it names none that exist.
         */
        List<ItemStack> resolve(LabelIndex<ItemStack> index);

        record ByLabel(Namespaced label) implements ItemSpec {

            @Override
            public List<ItemStack> resolve(LabelIndex<ItemStack> index) {
                return index.plain(Labels.ITEM.label(label)).stream().map(ItemStack::copy).toList();
            }

        }

        /**
         * @param meta {@link OreDictionary#WILDCARD_VALUE} for any
         */
        record ByItem(ResourceLocation item, int meta) implements ItemSpec {

            @Override
            public List<ItemStack> resolve(LabelIndex<ItemStack> index) {
                Item found = ForgeRegistries.ITEMS.getValue(item);
                return found == null ? List.of() : List.of(new ItemStack(found, 1, meta));
            }

        }

    }

    public record OutputSpec(ResourceLocation item, int meta, int count, @Nullable NBTTagCompound nbt) { }

    public sealed interface Rule permits Rule.Add, Rule.Remove {

        record Add(List<ItemStack> inputs, ItemStack output, float xp) implements Rule { }

        record Remove(boolean filterInputs, List<ItemStack> inputs, boolean filterOutputs, List<ItemStack> outputs)
                implements Rule { }

    }

    public record Applied(Map<ItemStack, ItemStack> smelting, Map<ItemStack, Float> experience) { }

    public static final class Smelting {

        public static final Smelting EMPTY = new Smelting(Map.of());

        private final Map<Namespaced, Rule> rules;

        Smelting(Map<Namespaced, Rule> rules) {
            Obj2ObjOrderedMap<Namespaced, Rule> copy = Obj2ObjMap.linked(rules.size());
            copy.putAll(rules);
            this.rules = Collections.unmodifiableMap(copy.asMap());
        }

        public Map<Namespaced, Rule> rules() {
            return rules;
        }

        public Set<Namespaced> ids() {
            return rules.keySet();
        }

        /**
         * Layers these data rules over the base furnace tables without mutating them.
         */
        public Applied apply(Map<ItemStack, ItemStack> baseSmelting, Map<ItemStack, Float> baseExperience) {
            if (rules.isEmpty()) {
                return new Applied(baseSmelting, baseExperience);
            }
            Obj2ObjOrderedMap<ItemStack, ItemStack> smeltingMap = Obj2ObjMap.linked(baseSmelting.size());
            smeltingMap.putAll(baseSmelting);
            Map<ItemStack, ItemStack> smelting = smeltingMap.asMap();
            Obj2ObjOrderedMap<ItemStack, Float> experienceMap = Obj2ObjMap.linked(baseExperience.size());
            experienceMap.putAll(baseExperience);
            Map<ItemStack, Float> experience = experienceMap.asMap();
            for (Rule rule : rules.values()) {
                switch (rule) {
                    case Rule.Remove remove -> {
                        if ((remove.filterInputs() && remove.inputs().isEmpty())
                                || (remove.filterOutputs() && remove.outputs().isEmpty())) {
                            continue;
                        }
                        Iterator<Map.Entry<ItemStack, ItemStack>> it = smelting.entrySet().iterator();
                        while (it.hasNext()) {
                            Map.Entry<ItemStack, ItemStack> existing = it.next();
                            boolean inputMatches = !remove.filterInputs()
                                    || matchesAny(remove.inputs(), existing.getKey());
                            boolean outputMatches = !remove.filterOutputs()
                                    || matchesAny(remove.outputs(), existing.getValue());
                            if (inputMatches && outputMatches) {
                                it.remove();
                            }
                        }
                    }
                    case Rule.Add add -> {
                        for (ItemStack input : add.inputs()) {
                            putRecipe(smelting, input, add.output());
                        }
                        // Remove exact matching base XP entries so FurnaceIndex.addExperience's putIfAbsent picks ours
                        experience.entrySet()
                                .removeIf(existing -> existing.getKey().getItem() == add.output().getItem()
                                        && existing.getKey().getMetadata() == add.output().getMetadata());
                        experience.put(add.output().copy(), add.xp());
                    }
                    default -> throw new IllegalStateException("Unexpected smelting rule: " + rule);
                }
            }
            return new Applied(smelting, experience);
        }

    }

}
