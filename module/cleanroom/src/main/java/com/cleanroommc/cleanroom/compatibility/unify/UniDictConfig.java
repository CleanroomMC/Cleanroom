/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.compatibility.unify;

import com.cleanroommc.cleanroom.label.Labelable;
import com.cleanroommc.cleanroom.label.Labels;
import com.cleanroommc.cleanroom.label.legacy.OreLabels;
import com.cleanroommc.cleanroom.strata.Vein;
import com.cleanroommc.cleanroom.unify.Integrations;
import com.cleanroommc.cleanroom.unify.UnifyRules;
import com.cleanroommc.cleanroom.util.CleanroomEnvironment;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.cleanroom.util.Namespaced;
import com.cleanroommc.vectra.api.map.objs.Obj2BooleanOrderedMap;
import com.cleanroommc.vectra.map.objs.Obj2BooleanLinkedMap;

import com.google.common.base.CaseFormat;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import gnu.trove.map.hash.THashMap;
import org.jspecify.annotations.Nullable;

import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraftforge.common.config.ConfigCategory;
import net.minecraftforge.common.config.Configuration;
import net.minecraftforge.common.config.Property;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Reads UniDict 3's {@code config/unidict} files into the code band of {@code Unification.RULES} and of the item
 * labels, so a pack that kept them unifies as before and its own {@code unify.json} overrides them.
 */
public final class UniDictConfig {

    public static final List<String> INTEGRATIONS = Stream
            .concat(Stream.of("crafting", "furnace", "villager"), ModUnification.MACHINE_IDS.stream())
            .toList();
    public static final List<String> PREFERENCES = ModUnification.PREFERENCE_IDS;
    static final Pattern NOT_METAL = Pattern.compile("(?i)Brick|Dense|Nether|Dye|Glass|Tiny|Small|Slime|Coralium|Fuel|Certus|ore|Redstone");

    private static final Namespaced ID = new Identifier("unidict", "unify");
    private static final String MAIN = "UniDict.cfg";
    private static final String INTEGRATION = "IntegrationModule.cfg";
    private static final String MOD_CONFIG = "ModConfigModule.cfg";
    private static final String ENTRY_SORTING = "specificEntrySorting.json";
    private static final String KIND_SORTING = "specificKindSorting.json";

    private UniDictConfig() { }

    public static void rules(Vein.Entries<JsonObject> out) {
        JsonObject rules = rules(directory());
        if (rules != null) {
            CleanroomLog.unify().info("Unifying from config/unidict, which data/<namespace>/unify.json files override");
            out.add(ID, rules);
        }
    }

    static @Nullable JsonObject rules(Path directory) {
        Configuration cfg = config(directory, MAIN);
        if (cfg == null || cfg.getBoolean("libraryMode", "general", false, null)) {
            return null;
        }
        JsonObject json = new JsonObject();
        json.add("owners", names(cfg, "ownerOfEveryThing", "resources", "minecraft", "thermalfoundation", "substratum",
                        "ic2", "mekanism", "immersiveengineering", "techreborn"));
        json.add("resources", names(cfg, "metalsToUnify", "resources", "Iron", "Gold", "Copper", "Tin", "Silver",
                        "Lead", "Nickel", "Platinum", "Zinc", "Aluminium", "Aluminum", "Alumina", "Chromium", "Chrome",
                        "Uranium", "Iridium", "Osmium", "Bronze", "Steel", "Brass", "Invar", "Electrum", "Cupronickel",
                        "Constantan"));
        json.add("kinds", names(cfg, "childrenOfMetals", "resources", "ore", "dustTiny", "dustSmall", "chunk", "dust",
                        "nugget", "ingot", "block", "plate", "gear", "rod"));
        JsonObject custom = new JsonObject();
        for (String line : list(cfg, "customUnifiedResources", "resources", "Obsidian:dustTiny|dust", "Stone:dust",
                "Obsidian:dust|dustSmall", "Coal:dust|dustSmall", "Sulfur:dust|dustSmall", "Salt:dust")) {
            int colon = line.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            Set<String> seen = new LinkedHashSet<>();
            for (String kind : line.substring(colon + 1).split("\\|")) {
                if (!kind.isEmpty()) {
                    seen.add(kind);
                }
            }
            if (!seen.isEmpty()) {
                JsonArray kinds = new JsonArray();
                seen.forEach(kinds::add);
                custom.add(line.substring(0, colon), kinds);
            }
        }
        json.add("resource_kinds", custom);
        if (cfg.getBoolean("enableSpecificEntrySort", "resources", false, null)) {
            json.add("owners_by_label", sorting(directory, ENTRY_SORTING, "entryName",
                            name -> OreLabels.label(name).toString()));
        }
        if (cfg.getBoolean("enableSpecificKindSort", "resources", false, null)) {
            json.add("owners_by_kind", sorting(directory, KIND_SORTING, "kindName", UnaryOperator.identity()));
        }
        json.add("ignore", array(list(cfg, "itemStacksNamesToIgnore", "general"), UniDictConfig::element));

        boolean keepOne = cfg.getBoolean("keepOneEntry", "general", false, null);
        boolean whiteLists = cfg.getBoolean("keepOneEntryBlackListsAsWhiteLists", "general", false, null);
        boolean keepNoHide = keepOne && cfg.getBoolean("keepOneEntryDisableHideFromJEI", "general", false, null);
        JsonObject legacy = new JsonObject();
        legacy.addProperty("keep_one", keepOne);
        legacy.addProperty("stack_inputs", cfg.getBoolean("registerNewCraftingIngredientsAsItemStacks", "general",
                        false, null));
        legacy.add("blacklist", names(cfg, "resourceBlackList", "resources", "Aluminium", "Alumina", "Chrome",
                        "Redstone"));
        json.add("unidict", legacy);

        JsonArray keepLabels = array(list(cfg, "keepOneEntryEntryBlackList", "general"),
                name -> OreLabels.label(name).toString());
        JsonArray keepKinds = names(cfg, "keepOneEntryKindBlackList", "general");
        JsonObject keep = new JsonObject();
        keep.addProperty("all", keepOne && !whiteLists);
        if (keepOne) {
            keep.add("labels", keepLabels);
            keep.add("kinds", keepKinds);
            keep.add("owners", names(cfg, "keepOneEntryModBlackList", "general"));
        }
        json.add("keep_one", keep);

        JsonObject hide = new JsonObject();
        boolean hiding = cfg.getBoolean("autoHideInJEI", "general", true, null);
        hide.add("items", array(list(cfg, "autoHideInJEIItemBlackList", "general"), UniDictConfig::element));
        if (hiding && keepNoHide && whiteLists) {
            hide.addProperty("all", false);
            hide.add("labels", keepLabels);
            hide.add("kinds", keepKinds);
        } else {
            hide.addProperty("all", hiding);
            JsonArray labels = array(list(cfg, "autoHideInJEIEntryBlackList", "general"),
                    name -> OreLabels.label(name).toString());
            JsonArray kinds = names(cfg, "autoHideInJEIKindBlackList", "general", "ore");
            if (keepNoHide) {
                labels.addAll(keepLabels);
                kinds.addAll(keepKinds);
            }
            hide.add("labels", labels);
            hide.add("kinds", kinds);
            hide.add("resources", names(cfg, "autoHideInJEIResourceBlackList", "general"));
        }
        json.add("hide", hide);

        JsonObject recipes = new JsonObject();
        recipes.add("ignore", names(cfg, "recipeToIgnoreList", "resources", "minecraft:iron_nugget",
                        "minecraft:iron_block", "minecraft:iron_ingot_from_block", "minecraft:iron_ingot_from_nuggets",
                        "minecraft:gold_nugget", "minecraft:gold_ingot_from_block", "minecraft:gold_ingot_from_nuggets",
                        "minecraft:gold_block"));
        recipes.add("ignore_namespaces", names(cfg, "ignoreModIdRecipes", "resources", "oreshrubs"));
        recipes.add(cfg.getBoolean("treatRecipeToRemoveAsRegex", "resources", false, null)
                        ? "remove_patterns"
                        : "remove",
                names(cfg, "recipeToRemoveList", "resources"));
        json.add("recipes", recipes);

        JsonObject furnace = new JsonObject();
        furnace.add("ignore_inputs", array(list(cfg, "furnaceInputsToIgnore", "resources"), UniDictConfig::element));
        furnace.add("ignore_outputs", array(list(cfg, "furnaceOutputsToIgnore", "resources"), UniDictConfig::element));
        json.add("furnace", furnace);

        JsonObject integrations = new JsonObject();
        boolean integrating = cfg.getBoolean("integration", "modules", true, null);
        Configuration module = config(directory, INTEGRATION);
        for (String id : INTEGRATIONS) {
            integrations.addProperty(id, integrating && enabled(module, "integrations", id));
        }
        boolean configuring = cfg.getBoolean("modConfig", "modules", true, null);
        Configuration modConfig = config(directory, MOD_CONFIG);
        for (String id : PREFERENCES) {
            integrations.addProperty(id, configuring && enabled(modConfig, "modconfigs", id));
        }
        json.add("integrations", integrations);

        JsonArray inputs = new JsonArray();
        if (cfg.getBoolean("furnace", "inputReplacement", false, null)) {
            inputs.add("furnace");
        }
        if (cfg.getBoolean("mekanism", "inputReplacement", false, null)) {
            inputs.add("mekanism");
        }
        json.add("replace_inputs", inputs);
        JsonArray duplicates = new JsonArray();
        if (!cfg.getBoolean("ieIntegrationDuplicateRemoval", "integrations", true, null)) {
            duplicates.add("immersive_engineering");
        }
        json.add("keep_duplicates", duplicates);
        return json;
    }

    public static void entries(Labelable.Editor<ItemStack> editor) {
        Configuration config = Integrations.isInitialized() ? config(directory(), MAIN) : null;
        if (config == null || config.getBoolean("libraryMode", "general", false, null)) {
            return;
        }
        for (String line : config.getStringList("userOreDictEntries", "general", new String[0], null)) {
            int plus = line.indexOf('+');
            boolean add = plus > 0;
            int at = add ? plus : line.indexOf('-');
            if (at <= 0) {
                continue;
            }
            List<ItemStack> stacks;
            try {
                stacks = Labels.ITEM.read(element(line.substring(at + 1)));
            } catch (JsonParseException _) {
                CleanroomLog.unify().warn("userOreDictEntries names an unknown item: {}", line);
                continue;
            }
            var entry = editor.label(OreLabels.label(line.substring(0, at)));
            stacks.forEach(add ? entry::add : entry::remove);
        }
    }

    /**
     * The resources UniDict unifies and whether each is a metal. Preserves {@link THashMap} iteration order so ties
     * match UniDict's own map order.
     */
    public static Obj2BooleanOrderedMap<String> resources(UnifyRules rules, Set<Namespaced> labels) {
        Map<String, Boolean> found = new THashMap<>();
        for (String metal : new HashSet<>(rules.resources())) {
            boolean ingot = labels.contains(OreLabels.label("ingot" + metal)) || OreLabels.exists("ingot" + metal);
            if (ingot && !NOT_METAL.matcher(metal).find()) {
                found.put(metal, true);
            }
        }
        Map<String, List<String>> custom = new THashMap<>();
        custom.putAll(rules.resourceKinds());
        custom.keySet().forEach(resource -> found.putIfAbsent(resource, false));
        Obj2BooleanLinkedMap<String> out = new Obj2BooleanLinkedMap<>();
        found.forEach((resource, metal) -> {
            out.put(resource, metal);
            out.moveToFirst(resource);
        });
        return out;
    }

    public static int key(ItemStack stack) {
        int id = stack.isEmpty() ? 0 : Item.getIdFromItem(stack.getItem());
        return id <= 0 ? 0 : stack.getItemDamage() == Labels.WILDCARD ? id : id | stack.getItemDamage() + 1 << 16;
    }

    static String element(String name) {
        int hash = name.indexOf('#');
        return hash < 0 ? name + ":0" : name.substring(0, hash) + ':' + name.substring(hash + 1);
    }

    private static Path directory() {
        return CleanroomEnvironment.configDirectory().resolve("unidict");
    }

    private static @Nullable Configuration config(Path directory, String file) {
        Path path = directory.resolve(file);
        return Files.isRegularFile(path) ? new Configuration(path.toFile()) : null;
    }

    private static JsonObject sorting(Path directory, String file, String member, UnaryOperator<String> key) {
        JsonObject out = new JsonObject();
        Path path = directory.resolve(file);
        if (!Files.isRegularFile(path)) {
            return out;
        }
        try {
            for (JsonElement element : JsonParser.parseString(Files.readString(path)).getAsJsonArray()) {
                JsonObject entry = element.getAsJsonObject();
                if (entry.has(member) && entry.has("modIdPriorityList")) {
                    out.add(key.apply(entry.get(member).getAsString()), entry.getAsJsonArray("modIdPriorityList"));
                }
            }
        } catch (IOException | JsonParseException | IllegalStateException e) {
            CleanroomLog.unify().error("Couldn't read config/unidict/{}: {}", file, e.toString());
        }
        return out;
    }

    private static String[] list(Configuration config, String name, String category, String... defaults) {
        return config.getStringList(name, category, defaults, null);
    }

    private static JsonArray names(Configuration config, String name, String category, String... defaults) {
        return array(list(config, name, category, defaults), UnaryOperator.identity());
    }

    private static JsonArray array(String[] values, UnaryOperator<String> map) {
        JsonArray out = new JsonArray();
        for (String value : values) {
            if (!value.isEmpty()) {
                out.add(map.apply(value));
            }
        }
        return out;
    }

    private static boolean enabled(@Nullable Configuration config, String category, String id) {
        if (config == null || !config.hasCategory(category)) {
            return true;
        }
        String name = CaseFormat.LOWER_UNDERSCORE.to(CaseFormat.UPPER_CAMEL, id);
        ConfigCategory toggles = config.getCategory(category);
        Property toggle = toggles.get(name);
        if (toggle == null) {
            for (Map.Entry<String, Property> entry : toggles.getValues().entrySet()) {
                if (entry.getKey().equalsIgnoreCase(name)) {
                    toggle = entry.getValue();
                    break;
                }
            }
        }
        return toggle == null || toggle.getBoolean(true);
    }

}
