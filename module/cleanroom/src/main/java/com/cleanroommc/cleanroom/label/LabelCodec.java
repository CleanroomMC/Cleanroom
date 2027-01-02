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

import com.cleanroommc.cleanroom.strata.Preparation;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.cleanroom.util.Namespaced;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonSyntaxException;
import org.jspecify.annotations.Nullable;

import net.minecraft.util.JsonUtils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Decodes label JSON files and runs their {@code @namespace}, {@code /regex/} and {@code ?query} selectors. Selector
 * results are cached for one preparation.
 */
final class LabelCodec<T> {

    private static final LabelEntry.Op[] OPS = LabelEntry.Op.values();

    private final Namespaced id;
    private final Function<String, List<T>> selector;
    private final Function<T, String> namer;
    private final @Nullable Supplier<? extends Collection<String>> universe;
    private final Obj2ObjMap<String, Function<@Nullable String, Predicate<T>>> queries;
    private final boolean tests;
    private final Obj2ObjMap<Object, Obj2ObjMap<String, List<T>>> selections = Obj2ObjMap.concurrentWeakIdentity();

    LabelCodec(Namespaced id, Function<String, List<T>> selector, Function<T, String> namer,
            @Nullable Supplier<? extends Collection<String>> universe,
            Obj2ObjMap<String, Function<@Nullable String, Predicate<T>>> queries, boolean tests) {
        this.id = id;
        this.selector = selector;
        this.namer = namer;
        this.universe = universe;
        this.queries = queries;
        this.tests = tests;
    }

    static boolean selects(String value) {
        return !value.isEmpty() && "@/?".indexOf(value.charAt(0)) >= 0;
    }

    List<T> read(String value) {
        List<T> elements = elements(value);
        if (elements.isEmpty()) {
            throw new JsonSyntaxException("Unknown " + id + " element '" + value + "'");
        }
        return elements;
    }

    LabelEntry.Elements<T> element(String value) {
        return element(value, null, true);
    }

    LabelEntry.Elements<T> element(String value, @Nullable NbtTest nbt, boolean required) {
        String name = value;
        NbtTest test = nbt;
        int end = tests && !selects(value) ? ItemSupport.testStart(value) : value.length();
        if (end < value.length()) {
            if (nbt != null) {
                throw new JsonSyntaxException("'" + value + "' already holds an NBT test, got another one beside it");
            }
            name = value.substring(0, end);
            test = NbtTest.parse(value.substring(end));
        }
        List<T> elements = elements(name);
        if (elements.isEmpty()) {
            if (required) {
                throw new JsonSyntaxException("Unknown " + id + " element '" + name + "'");
            }
            CleanroomLog.labels().debug("[{}] Optional element '{}' doesn't exist", id, name);
        }
        if (test == null) {
            return wrap(name, elements);
        }
        List<T> examples = new ArrayList<>(elements.size());
        List<String> names = new ArrayList<>(elements.size());
        for (T element : elements) {
            String tested = namer.apply(element) + test;
            names.add(tested);
            examples.addAll(selector.apply(tested));
        }
        return LabelEntry.Elements.of(names.size() == 1 ? names.getFirst() : name + test, examples, names);
    }

    LabelEntry.Elements<T> wrap(String value, List<T> elements) {
        List<String> names = new ArrayList<>(elements.size());
        for (T element : elements) {
            names.add(namer.apply(element));
        }
        return LabelEntry.Elements.of(elements.size() == 1 ? names.getFirst() : value, elements, names);
    }

    LabelEntry<T> decode(JsonElement json) {
        JsonObject object = JsonUtils.getJsonObject(json, "label");
        if (!object.has("values") && !object.has("retain") && !object.has("remove")) {
            throw new JsonSyntaxException("Missing values, expected to find a JsonArray");
        }
        return new LabelEntry<>(JsonUtils.getBoolean(object, "replace", false), decodeList(object, "values"),
                decodeList(object, "retain"), decodeList(object, "remove"), -1);
    }

    private List<LabelEntry.Value<T>> decodeList(JsonObject object, String member) {
        if (!object.has(member)) {
            return List.of();
        }
        List<LabelEntry.Value<T>> out = new ArrayList<>();
        for (JsonElement json : JsonUtils.getJsonArray(object, member)) {
            LabelEntry.Value<T> value = decodeValue(json, member);
            if (!(value instanceof LabelEntry.Elements<T> elems && elems.elements().isEmpty())) {
                out.add(value);
            }
        }
        return out;
    }

    private LabelEntry.Value<T> decodeValue(JsonElement json, String member) {
        if (!json.isJsonObject()) {
            return decodeName(JsonUtils.getString(json, member), null, true);
        }
        JsonObject object = json.getAsJsonObject();
        if (object.has("nbt") && !tests) {
            throw new JsonSyntaxException(id + " elements take no NBT, got " + object);
        }
        for (LabelEntry.Op op : OPS) {
            if (!object.has(op.key)) {
                continue;
            }
            if (object.size() != 1) {
                throw new JsonSyntaxException("Expected only '" + op.key + "' in " + object);
            }
            List<LabelEntry.Value<T>> operands = new ArrayList<>();
            for (JsonElement operand : JsonUtils.getJsonArray(object, op.key)) {
                operands.add(decodeValue(operand, op.key));
            }
            if (operands.isEmpty()) {
                throw new JsonSyntaxException("Expected at least one value in '" + op.key + "'");
            }
            return new LabelEntry.Expr<>(op, operands);
        }
        NbtTest test = object.has("nbt") ? NbtTest.read(object.get("nbt")) : null;
        return decodeName(JsonUtils.getString(object, "id"), test, JsonUtils.getBoolean(object, "required", true));
    }

    private LabelEntry.Value<T> decodeName(String name, @Nullable NbtTest test, boolean required) {
        if (name.startsWith("#")) {
            String target = name.substring(1);
            LabelEntry.Value<T> base = LabelQuery.isQuery(target)
                    ? new LabelEntry.Query<>(LabelQuery.parse(target))
                    : new LabelEntry.Ref<>(Identifier.parse(target), required);
            return test == null ? base : new LabelEntry.Tested<>(base, test);
        }
        return element(name, test, required);
    }

    private List<T> elements(String value) {
        if (!selects(value)) {
            return selector.apply(value);
        }
        Object preparation = Preparation.current();
        return preparation == null
                ? List.copyOf(select(value))
                : selections.computeIfAbsent(preparation, _ -> Obj2ObjMap.concurrent())
                        .computeIfAbsent(value, key -> List.copyOf(select(key)));
    }

    private List<T> select(String value) {
        if (universe == null) {
            throw new JsonSyntaxException(id + " elements can't be selected by '" + value + "'");
        }
        if (value.startsWith("?")) {
            return query(value);
        }
        Predicate<String> test;
        if (value.startsWith("@")) {
            String namespace = value.substring(1) + ':';
            test = name -> name.startsWith(namespace);
        } else {
            int end = value.lastIndexOf('/');
            String flags = value.substring(end + 1);
            if (end == 0 || !flags.isEmpty() && !flags.equals("i")) {
                throw new JsonSyntaxException("Expected '/regex/' or '/regex/i', got '" + value + "'");
            }
            try {
                Pattern pattern = Pattern.compile(value.substring(1, end),
                        flags.isEmpty() ? 0 : Pattern.CASE_INSENSITIVE);
                test = name -> pattern.matcher(name).find();
            } catch (PatternSyntaxException e) {
                throw new JsonSyntaxException("Bad pattern in '" + value + "': " + e.getDescription());
            }
        }
        List<T> out = new ArrayList<>();
        for (String name : universe.get()) {
            if (test.test(name)) {
                out.addAll(selector.apply(name));
            }
        }
        return out;
    }

    private List<T> query(String value) {
        int equals = value.indexOf('=');
        String name = value.substring(1, equals < 0 ? value.length() : equals);
        Function<@Nullable String, Predicate<T>> fn = queries.get(name);
        if (fn == null) {
            throw new JsonSyntaxException("Unknown " + id + " query '?" + name + "', expected one of "
                            + queries.keyStream().sorted().toList());
        }
        Predicate<T> test = fn.apply(equals < 0 ? null : value.substring(equals + 1));
        List<T> out = new ArrayList<>();
        for (String element : universe.get()) {
            for (T each : selector.apply(element)) {
                if (test.test(each)) {
                    out.add(each);
                }
            }
        }
        return out;
    }

}
