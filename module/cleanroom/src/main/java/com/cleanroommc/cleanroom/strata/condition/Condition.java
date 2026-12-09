/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata.condition;

import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.cleanroom.util.Namespaced;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSyntaxException;
import org.jspecify.annotations.Nullable;

import net.minecraft.util.JsonUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * A structured, format-neutral condition that can come from JSON files or be constructed in code.
 */
public record Condition(Namespaced type, Map<String, Object> parameters) {

    public Condition {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(parameters, "parameters");
        if (parameters.isEmpty()) {
            parameters = Map.of();
        } else {
            Map<String, Object> copy = new LinkedHashMap<>(parameters.size());
            parameters.forEach((key, value) -> copy.put(Objects.requireNonNull(key, "parameter key"), value));
            parameters = Collections.unmodifiableMap(copy);
        }
    }

    public static Condition of(Namespaced type) {
        return new Condition(Identifier.of(type), Map.of());
    }

    public static Condition of(Namespaced type, Map<String, Object> parameters) {
        return new Condition(Identifier.of(type), parameters);
    }

    public static Condition of(String type) {
        return of(parseType(type), Map.of());
    }

    public static Condition of(String type, Map<String, Object> parameters) {
        return of(parseType(type), parameters);
    }

    static Condition parse(JsonElement element) {
        if (!element.isJsonObject()) {
            throw new JsonSyntaxException("Expected a condition object, was " + JsonUtils.toString(element));
        }
        JsonObject object = element.getAsJsonObject();
        String type = JsonUtils.getString(object, "type");
        if (type.indexOf(':') < 0) {
            throw new JsonSyntaxException("Condition type '" + type + "' has no namespace");
        }
        return parse(Identifier.parse(type), object);
    }

    static Condition parse(Namespaced type, JsonObject object) {
        if (object.isEmpty() || (object.size() == 1 && object.has("type"))) {
            return of(type);
        }
        Map<String, Object> params = new LinkedHashMap<>(object.size());
        for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
            if (!"type".equals(entry.getKey())) {
                params.put(entry.getKey(), fromElement(entry.getValue()));
            }
        }
        return of(type, params);
    }

    private static @Nullable Object fromElement(JsonElement element) {
        if (element.isJsonNull()) {
            return null;
        }
        if (element.isJsonPrimitive()) {
            JsonPrimitive primitive = element.getAsJsonPrimitive();
            if (primitive.isBoolean()) {
                return primitive.getAsBoolean();
            }
            if (primitive.isNumber()) {
                return primitive.getAsNumber();
            }
            return primitive.getAsString();
        }
        if (element.isJsonArray()) {
            JsonArray array = element.getAsJsonArray();
            List<Object> list = new ArrayList<>(array.size());
            for (JsonElement child : array) {
                list.add(fromElement(child));
            }
            return list;
        }
        JsonObject object = element.getAsJsonObject();
        Map<String, Object> map = new LinkedHashMap<>(object.size());
        for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
            map.put(entry.getKey(), fromElement(entry.getValue()));
        }
        return map;
    }

    private static JsonElement toElement(@Nullable Object value) {
        return switch (value) {
            case null -> JsonNull.INSTANCE;
            case JsonElement element -> element;
            case Condition condition -> condition.toJson();
            case Boolean flag -> new JsonPrimitive(flag);
            case Number number -> new JsonPrimitive(number);
            case String text -> new JsonPrimitive(text);
            case List<?> list -> {
                JsonArray array = new JsonArray(list.size());
                for (Object item : list) {
                    array.add(toElement(item));
                }
                yield array;
            }
            case Map<?, ?> map -> {
                JsonObject object = new JsonObject();
                map.forEach((key, child) -> object.add(String.valueOf(key), toElement(child)));
                yield object;
            }
            default -> new JsonPrimitive(String.valueOf(value));
        };
    }

    private static Namespaced parseType(String type) {
        if (type.indexOf(':') < 0) {
            throw new IllegalArgumentException("Condition type '" + type + "' has no namespace");
        }
        return Identifier.parse(type);
    }

    @SuppressWarnings("unchecked")
    private static Condition fromMap(Map<?, ?> raw, String where) {
        Object rawType = raw.get("type");
        if (!(rawType instanceof String type)) {
            throw new IllegalArgumentException("Expected " + where + ".type to be a string");
        }
        Map<String, Object> params = new LinkedHashMap<>();
        raw.forEach((k, v) -> {
            if (!"type".equals(k)) {
                params.put(String.valueOf(k), v);
            }
        });
        return Condition.of(type, params);
    }

    public boolean has(String key) {
        return parameters.containsKey(key);
    }

    public @Nullable Object get(String key) {
        return parameters.get(key);
    }

    public String string(String key) {
        return required(key, String.class, "a string");
    }

    public String string(String key, String fallback) {
        return parameters.get(key) == null ? fallback : string(key);
    }

    public boolean bool(String key) {
        return required(key, Boolean.class, "a boolean");
    }

    public boolean bool(String key, boolean fallback) {
        return parameters.get(key) == null ? fallback : bool(key);
    }

    public int integer(String key) {
        return required(key, Number.class, "an integer").intValue();
    }

    public int integer(String key, int fallback) {
        return parameters.get(key) == null ? fallback : integer(key);
    }

    public double decimal(String key) {
        return required(key, Number.class, "a number").doubleValue();
    }

    public double decimal(String key, double fallback) {
        return parameters.get(key) == null ? fallback : decimal(key);
    }

    public Condition condition(String key) {
        Object value = required(key);
        if (value instanceof Condition nested) {
            return nested;
        }
        if (value instanceof Map<?, ?> map) {
            return fromMap(map, key);
        }
        throw wrongType(key, "a condition", value);
    }

    public List<Condition> conditions(String key) {
        List<?> values = list(key);
        List<Condition> out = new ArrayList<>(values.size());
        for (int i = 0; i < values.size(); i++) {
            Object item = values.get(i);
            if (item instanceof Condition nested) {
                out.add(nested);
            } else if (item instanceof Map<?, ?> map) {
                out.add(fromMap(map, key + "[" + i + "]"));
            } else {
                throw wrongType(key + "[" + i + "]", "a condition", item);
            }
        }
        return out;
    }

    public List<?> list(String key) {
        return required(key, List.class, "a list");
    }

    JsonObject toJson() {
        JsonObject object = new JsonObject();
        object.addProperty("type", type.toString());
        parameters.forEach((key, value) -> object.add(key, toElement(value)));
        return object;
    }

    private Object required(String key) {
        Object value = parameters.get(key);
        if (value == null) {
            throw new IllegalArgumentException("Missing '" + key + "' in condition '" + type + "'");
        }
        return value;
    }

    private <T> T required(String key, Class<T> type, String expected) {
        Object value = required(key);
        if (type.isInstance(value)) {
            return type.cast(value);
        }
        throw wrongType(key, expected, value);
    }

    private IllegalArgumentException wrongType(String key, String expected, @Nullable Object actual) {
        return new IllegalArgumentException("Expected '" + key + "' in condition '" + type + "' to be " + expected
                        + ", was " + actual);
    }

}
