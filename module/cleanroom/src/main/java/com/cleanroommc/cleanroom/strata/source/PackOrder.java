/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata.source;

import com.cleanroommc.cleanroom.strata.dialect.JsonDialect;
import com.cleanroommc.cleanroom.util.AtomicFiles;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.FileSchema;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.set.objs.ObjOrderedSet;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSyntaxException;
import org.jspecify.annotations.Nullable;

import net.minecraft.util.JsonUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;

/**
 * A pack maker's ordering and deactivation over the DATA root,
 * read from {@code order.json} in {@code <gamedir>/strata/} and then in {@code <world>/strata/}.
 * {@snippet lang = json:
 * { "order": ["thermalfoundation", "strata/tweaks"], "disabled": ["strata/old"] }
 * }
 * Listed strata sit above the unlisted ones of their band, with a later entry winning over an earlier one.
 * <p>
 * A stratum never leaves its band; listing a mod never lifts it above a pack.
 * A mod entry matches any mod id its source provides. It orders and never disables.
 */
public record PackOrder(List<String> order, Set<String> disabled) implements UnaryOperator<List<Stratum>> {

    public static final String FILE = "order.json";
    public static final PackOrder NONE = new PackOrder(List.of(), Set.of());

    private static final FileSchema SCHEMA = FileSchema.FIRST;

    public PackOrder {
        order = List.copyOf(order);
        ObjOrderedSet<String> copy = ObjSet.linked();
        copy.asSet().addAll(disabled);
        disabled = Collections.unmodifiableSet(copy.asSet());
    }

    /**
     * @param dir a {@code strata/} folder, or null when there is none
     * @return {@link #NONE} when the file is missing, and also when it is malformed, with a WARN
     * @throws FileSchema.UnsupportedSchemaException if the file is of a newer schema
     */
    public static PackOrder read(@Nullable Path dir) {
        if (dir == null) {
            return NONE;
        }
        Path file = dir.resolve(FILE);
        if (!Files.isRegularFile(file)) {
            return NONE;
        }
        try {
            JsonObject json = SCHEMA.read(JsonUtils.getJsonObject(JsonDialect.parse(Files.readAllBytes(file)), FILE),
                    file.toString());
            ObjOrderedSet<String> disabledSet = ObjSet.linked();
            disabledSet.asSet().addAll(names(json, "disabled"));
            return new PackOrder(names(json, "order"), disabledSet.asSet());
        } catch (IOException | JsonParseException e) {
            CleanroomLog.strata().warn("Malformed {}, ignoring it: {}", file, e.getMessage());
            return NONE;
        }
    }

    /**
     * Replaces {@code order} and {@code disabled} in {@code dir}'s file and keeps every other member.
     * The file goes away once it holds nothing.
     *
     * @throws JsonParseException if the existing file is malformed, which is left as it is
     * @throws FileSchema.UnsupportedSchemaException if it is of a newer schema, which is left as it is too
     */
    public static void write(Path dir, List<String> order, Collection<String> disabled) throws IOException {
        Path file = dir.resolve(FILE);
        JsonObject json = Files.isRegularFile(file)
                ? SCHEMA.read(JsonUtils.getJsonObject(JsonDialect.parse(Files.readAllBytes(file)), FILE),
                        file.toString())
                : new JsonObject();
        setNames(json, "order", order);
        ObjOrderedSet<String> disabledSet = ObjSet.linked();
        disabledSet.asSet().addAll(disabled);
        setNames(json, "disabled", disabledSet.asSet());
        if (json.size() == 0) {
            Files.deleteIfExists(file);
            return;
        }
        AtomicFiles.write(file, temp -> Files.writeString(temp,
                        new GsonBuilder().setPrettyPrinting().create().toJson(json) + "\n"));
    }

    private static void setNames(JsonObject json, String member, Collection<String> values) {
        json.remove(member);
        if (!values.isEmpty()) {
            JsonArray array = new JsonArray();
            values.forEach(array::add);
            json.add(member, array);
        }
    }

    private static List<String> names(JsonObject json, String member) {
        List<String> names = new ArrayList<>();
        for (JsonElement name : JsonUtils.getJsonArray(json, member, new JsonArray())) {
            // JsonUtils.isString is client only
            if (!(name instanceof JsonPrimitive primitive) || !primitive.isString()) {
                throw new JsonSyntaxException("Expected " + member + " to hold names, was " + JsonUtils.toString(name));
            }
            names.add(name.getAsString());
        }
        return names;
    }

    private static Set<String> names(Stratum stratum) {
        return stratum.isMod() ? stratum.modIds() : Set.of(stratum.name());
    }

    /**
     * Names each mod by its source's first mod id, so a later ordering overrides every id that source provides.
     *
     * @param aliases dropped pack names to the pack kept for the same source, so either name orders or disables it
     */
    public PackOrder resolve(List<Stratum> strata, Map<String, String> aliases) {
        Obj2ObjMap<String, String> canonical = Obj2ObjMap.create(aliases.size());
        canonical.putAll(aliases);
        for (Stratum stratum : strata) {
            stratum.modIds().forEach(id -> canonical.put(id, stratum.name()));
        }
        ObjOrderedSet<String> resolvedDisabled = ObjSet.linked();
        for (String name : disabled) {
            resolvedDisabled.add(canonical.getOrDefault(name, name));
        }
        return new PackOrder(order.stream().map(name -> canonical.getOrDefault(name, name)).toList(),
                resolvedDisabled.asSet());
    }

    /**
     * Layers {@code later} over this ordering.
     * Its list ranks higher. A pack listed in {@code later.order()} is re-enabled over this {@code disabled} set.
     */
    public PackOrder then(PackOrder later) {
        if (later.isEmpty()) {
            return this;
        }
        List<String> merged = new ArrayList<>(order);
        merged.removeAll(later.order);
        merged.addAll(later.order);
        ObjOrderedSet<String> mergedDisabled = ObjSet.linked();
        mergedDisabled.asSet().addAll(disabled);
        mergedDisabled.asSet().removeAll(later.order);
        mergedDisabled.asSet().addAll(later.disabled);
        return new PackOrder(merged, mergedDisabled.asSet());
    }

    public boolean isEmpty() {
        return order.isEmpty() && disabled.isEmpty();
    }

    /**
     * Sorts the strata lowest first, with listed ones on top of their band, and removes disabled packs. A name that
     * matches nothing logs a WARN.
     */
    @Override
    public List<Stratum> apply(List<Stratum> strata) {
        ObjOrderedSet<String> present = ObjSet.linked();
        ObjOrderedSet<String> fixed = ObjSet.linked();
        ObjOrderedSet<String> mods = ObjSet.linked();
        for (Stratum stratum : strata) {
            Set<String> stratumNames = names(stratum);
            present.asSet().addAll(stratumNames);
            if (stratum.isMod()) {
                mods.asSet().addAll(stratumNames);
            } else if (!stratum.isPack()) {
                fixed.add(stratum.name());
            }
        }
        for (String name : order) {
            if (fixed.contains(name)) {
                CleanroomLog.strata().warn("{} lists '{}', which can't be reordered", FILE, name);
            } else if (!present.contains(name)) {
                CleanroomLog.strata().warn("{} lists '{}', which contributes nothing to this root", FILE, name);
            }
        }
        for (String name : disabled) {
            if (fixed.contains(name) || mods.contains(name)) {
                CleanroomLog.strata().warn("{} disables '{}', which can't be disabled", FILE, name);
            } else if (!present.contains(name)) {
                CleanroomLog.strata().warn("{} disables '{}', which contributes nothing to this root", FILE, name);
            }
        }
        return place(strata);
    }

    /**
     * Sorts and removes as {@link #apply} does, with no warnings, for a root that holds only some of the strata this
     * ordering names.
     */
    public List<Stratum> place(List<Stratum> strata) {
        List<Stratum> out = new ArrayList<>(strata.size());
        for (Stratum stratum : strata) {
            if (stratum.isPack() && disabled.contains(stratum.name())) {
                StratumProviders.close(stratum);
                continue;
            }
            int position = names(stratum).stream().mapToInt(order::lastIndexOf).max().orElse(-1);
            out.add(position >= 0 && (stratum.isMod() || stratum.isPack()) ? stratum.listed(position) : stratum);
        }
        out.sort(Stratum.LAYER_ORDER);
        return out;
    }

}
