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

import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.cleanroom.util.Namespaced;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonSyntaxException;
import org.jspecify.annotations.Nullable;

import net.minecraft.util.JsonUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * The merged {@code unify.json} rules. Elements are named as item labels name them, {@code ns:path:meta}, or
 * {@code ns:path} for every meta. A missing field takes its default, so empty rules unify nothing.
 * {@snippet lang = json:
 * {
 *   "owners": ["minecraft", "thermalfoundation"],
 *   "resources": ["Copper", "Tin"],
 *   "kinds": ["ingot", "nugget", "block", "dust"],
 *   "resource_kinds": { "Coal": ["dust"] },
 *   "labels": ["mymod:alloys"],
 *   "exclude_resources": ["Aluminium"],
 *   "owners_by_label": { "cleanroom:ores/copper": ["thermalfoundation"] },
 *   "owners_by_kind": { "ore": ["minecraft"] },
 *   "main": { "cleanroom:ingots/tin": "thermalfoundation:material:129" },
 *   "ignore": ["erebus:materials:46"],
 *   "keep_one": { "all": false, "labels": [], "kinds": [], "resources": [], "owners": [] },
 *   "hide": { "all": true, "labels": [], "kinds": ["ore"], "resources": [], "items": [] },
 *   "recipes": { "ignore": ["minecraft:iron_block"], "ignore_namespaces": [], "remove": [], "remove_patterns": [] },
 *   "furnace": { "ignore_inputs": [], "ignore_outputs": [] },
 *   "integrations": { "villager": false },
 *   "replace_inputs": ["furnace"],
 *   "keep_duplicates": ["immersive_engineering"]
 * }
 * }
 *
 * @param owners          mod ids, highest first. Elements of other mods keep their order after them
 * @param resources       with {@code kinds}, unifies the label of every ore name {@code <kind><Resource>} that exists
 * @param resourceKinds   more kinds for one resource
 * @param labels          more labels to unify, by id
 * @param ownersByLabel   owners for one label, over {@code ownersByKind} and {@code owners}
 * @param main            the element a label starts with, over its owners
 * @param ignore          elements never replaced
 * @param keepOne         labels that keep only their main element and the elements of {@code keepOne.owners}
 * @param hide            labels whose other elements recipe viewers hide, except {@code hide.items}
 * @param integrations    integrations by id, each on unless listed as false
 * @param replaceInputs   integrations that replace inputs as well as outputs
 * @param keepDuplicates  integrations that keep recipes their unification made identical
 */
public record UnifyRules(JsonObject json,
        List<String> owners,
        List<String> resources,
        List<String> kinds,
        Map<String, List<String>> resourceKinds,
        List<Namespaced> labels,
        Set<String> excludeResources,
        Map<Namespaced, List<String>> ownersByLabel,
        Map<String, List<String>> ownersByKind,
        Map<Namespaced, String> main,
        Set<String> ignore,
        KeepOne keepOne,
        Hide hide,
        Recipes recipes,
        Furnace furnace,
        Map<String, Boolean> integrations,
        Set<String> replaceInputs,
        Set<String> keepDuplicates,
        @Nullable Legacy legacy) {

    public static final UnifyRules NONE = read(new JsonObject());

    /**
     * @throws JsonSyntaxException when a field has the wrong shape
     */
    public static UnifyRules read(JsonObject json) {
        JsonObject keepOne = object(json, "keep_one");
        JsonObject hide = object(json, "hide");
        JsonObject recipes = object(json, "recipes");
        JsonObject furnace = object(json, "furnace");
        Legacy legacy = null;
        if (json.has("unidict")) {
            JsonObject unidict = JsonUtils.getJsonObject(json, "unidict");
            legacy = new Legacy(bool(unidict, "keep_one"), bool(unidict, "stack_inputs"), strings(unidict,
                            "blacklist"));
        }
        return new UnifyRules(json, strings(json, "owners"), strings(json, "resources"), strings(json, "kinds"), map(
                        json, "resource_kinds", Function.identity(), element -> strings(element, "resource_kinds")),
                List.copyOf(ids(strings(json, "labels"))), stringSet(json, "exclude_resources"), map(json,
                        "owners_by_label", Identifier::parse, element -> strings(element, "owners_by_label")),
                map(json, "owners_by_kind", Function.identity(), element -> strings(element, "owners_by_kind")), map(
                        json, "main", Identifier::parse, element -> JsonUtils.getString(element, "main")),
                stringSet(json, "ignore"), new KeepOne(Selector.read(keepOne, false), stringSet(keepOne, "owners")),
                new Hide(Selector.read(hide, true), stringSet(hide, "items")), new Recipes(Set.copyOf(ids(strings(
                                recipes, "ignore"))),
                        stringSet(recipes, "ignore_namespaces"), idSet(recipes, "remove"), patterns(strings(recipes,
                                "remove_patterns"))),
                new Furnace(stringSet(furnace, "ignore_inputs"), stringSet(furnace, "ignore_outputs")), map(json,
                        "integrations", Function.identity(), element -> JsonUtils.getBoolean(element, "integrations")),
                stringSet(json, "replace_inputs"), stringSet(json, "keep_duplicates"), legacy);
    }

    /**
     * Folds {@code from} into {@code into}. Objects merge by key, and anything else replaces what was there.
     */
    public static void merge(JsonObject into, JsonObject from) {
        for (Map.Entry<String, JsonElement> entry : from.entrySet()) {
            JsonElement was = into.get(entry.getKey());
            if (was != null && was.isJsonObject() && entry.getValue().isJsonObject()) {
                merge(was.getAsJsonObject(), entry.getValue().getAsJsonObject());
            } else {
                into.add(entry.getKey(), entry.getValue().deepCopy());
            }
        }
    }

    private static JsonObject object(JsonObject json, String member) {
        return json.has(member) ? JsonUtils.getJsonObject(json, member) : new JsonObject();
    }

    private static boolean bool(JsonObject json, String member) {
        if (!json.has(member)) {
            return false;
        }
        JsonElement element = json.get(member);
        if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isBoolean()) {
            throw new JsonSyntaxException("Expected " + member + " to be a Boolean");
        }
        return element.getAsBoolean();
    }

    private static Set<String> stringSet(JsonObject json, String member) {
        return Set.copyOf(strings(json, member));
    }

    private static Set<Namespaced> idSet(JsonObject json, String member) {
        return Set.copyOf(ids(strings(json, member)));
    }

    private static List<String> strings(JsonObject json, String member) {
        return json.has(member) ? strings(json.get(member), member) : List.of();
    }

    private static List<String> strings(JsonElement element, String member) {
        JsonArray array = JsonUtils.getJsonArray(element, member);
        List<String> out = new ArrayList<>(array.size());
        for (JsonElement value : array) {
            out.add(JsonUtils.getString(value, member));
        }
        return List.copyOf(out);
    }

    private static List<Namespaced> ids(List<String> names) {
        return names.stream().<Namespaced>map(Identifier::parse).toList();
    }

    private static List<Pattern> patterns(List<String> sources) {
        List<Pattern> out = new ArrayList<>(sources.size());
        for (String source : sources) {
            try {
                out.add(Pattern.compile(source));
            } catch (PatternSyntaxException e) {
                throw new JsonSyntaxException("Bad pattern in recipes.remove_patterns: " + e.getMessage());
            }
        }
        return List.copyOf(out);
    }

    private static <K, V> Map<K, V> map(JsonObject json, String member, Function<String, K> key,
            Function<JsonElement, V> value) {
        if (!json.has(member)) {
            return Map.of();
        }
        Obj2ObjOrderedMap<K, V> out = Obj2ObjMap.linked();
        for (Map.Entry<String, JsonElement> entry : JsonUtils.getJsonObject(json, member).entrySet()) {
            out.put(key.apply(entry.getKey()), value.apply(entry.getValue()));
        }
        return Collections.unmodifiableMap(out.asMap());
    }

    /**
     * Whether these rules come from UniDict's config, so unification follows UniDict where Cleanroom's own rules would
     * keep more recipes or data.
     */
    public boolean unidict() {
        return legacy != null;
    }

    public boolean legacyStackInputs() {
        return legacy != null && legacy.stackInputs();
    }

    public boolean integration(String id) {
        return integrations.getOrDefault(id, true);
    }

    public boolean integration(String id, boolean fallback) {
        return integrations.getOrDefault(id, fallback);
    }

    public boolean legacyKeepOne() {
        return legacy != null && legacy.keepOne();
    }

    /**
     * The resources UniDict hides from scripts.
     */
    public List<String> legacyBlacklist() {
        return legacy == null ? List.of() : legacy.blacklist();
    }

    /**
     * The owners that order {@code target}'s elements.
     */
    List<String> owners(Target target) {
        List<String> byLabel = ownersByLabel.get(target.label());
        if (byLabel != null) {
            return byLabel;
        }
        List<String> byKind = target.kind() == null ? null : ownersByKind.get(target.kind());
        return byKind != null ? byKind : owners;
    }

    /**
     * Picks unified labels. With {@code all} it picks every one it doesn't list, otherwise only those it lists.
     */
    public record Selector(boolean all, Set<Namespaced> labels, Set<String> kinds, Set<String> resources) {

        static Selector read(JsonObject json, boolean all) {
            return new Selector(json.has("all") ? JsonUtils.getBoolean(json, "all") : all, idSet(json, "labels"),
                    stringSet(json, "kinds"), stringSet(json, "resources"));
        }

        boolean picks(Target target) {
            boolean listed = labels.contains(target.label())
                    || target.kind() != null && kinds.contains(target.kind())
                    || target.resource() != null && resources.contains(target.resource());
            return all != listed;
        }

    }

    public record KeepOne(Selector labels, Set<String> owners) { }

    public record Hide(Selector labels, Set<String> items) { }

    /**
     * @param ignore           crafting recipes left as they are, by id
     * @param ignoreNamespaces crafting recipes left as they are, by namespace
     * @param remove           crafting recipes dropped, by id
     * @param removePatterns   crafting recipes dropped, by a pattern over the whole id
     */
    public record Recipes(Set<Namespaced> ignore,
            Set<String> ignoreNamespaces,
            Set<Namespaced> remove,
            List<Pattern> removePatterns) {

        public boolean ignores(Namespaced id) {
            Identifier key = Identifier.of(id);
            return ignore.contains(key) || ignoreNamespaces.contains(key.namespace());
        }

        public boolean removes(Namespaced id) {
            Identifier key = Identifier.of(id);
            if (remove.contains(key)) {
                return true;
            }
            if (removePatterns.isEmpty()) {
                return false;
            }
            String name = key.toString();
            for (Pattern pattern : removePatterns) {
                if (pattern.matcher(name).matches()) {
                    return true;
                }
            }
            return false;
        }

    }

    public record Furnace(Set<String> ignoreInputs, Set<String> ignoreOutputs) { }

    public record Legacy(boolean keepOne, boolean stackInputs, List<String> blacklist) { }

    /**
     * A unified label.
     *
     * @param resource null for a label from {@code labels}
     * @param kind     null for a label from {@code labels}
     */
    record Target(Namespaced label, @Nullable String resource, @Nullable String kind) { }

}
