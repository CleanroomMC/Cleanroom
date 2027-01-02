/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata.dialect;

import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import zone.rong.imaginebreaker.Index;
import zone.rong.imaginebreaker.api.ImagineBreaker;

import com.google.gson.Gson;
import com.google.gson.JsonDeserializationContext;
import com.google.gson.JsonDeserializer;
import com.google.gson.JsonElement;
import com.google.gson.Strictness;
import com.google.gson.TypeAdapter;
import com.google.gson.reflect.TypeToken;
import com.google.gson.stream.JsonReader;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.io.StringReader;
import java.lang.ref.WeakReference;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;

/**
 * Binds JSON trees through the deserializers registered on a {@link Gson}, calling each one directly.
 * <p>
 * Gson's own context builds a tree reader and looks up the type's adapter for every nested value, which costs more than
 * most deserializers do. A type with no registered deserializer binds through its adapter as before.
 */
public final class DirectJson implements JsonDeserializationContext {

    private static final ImagineBreaker BREAKER = Index.get();
    private static final String TREE_TYPE_ADAPTER = "com.google.gson.internal.bind.TreeTypeAdapter";
    // Weak on both sides, because a context and its bindings hold the Gson
    private static final Obj2ObjMap<Gson, WeakReference<DirectJson>> CONTEXTS = Obj2ObjMap.concurrentWeakIdentity();

    private final Gson gson;
    private final Obj2ObjMap<Type, Object> bindings = Obj2ObjMap.concurrent();

    private DirectJson(Gson gson) {
        this.gson = gson;
    }

    /**
     * The context for {@code gson}, shared while something holds it and rebuilt after that.
     */
    public static DirectJson of(Gson gson) {
        WeakReference<DirectJson> held = CONTEXTS.get(gson);
        DirectJson context = held == null ? null : held.get();
        if (context == null) {
            context = new DirectJson(gson);
            CONTEXTS.put(gson, new WeakReference<>(context));
        }
        return context;
    }

    /**
     * A reader over the whole of {@code in}, decoded once.
     */
    public static Reader reader(InputStream in) throws IOException {
        return new StringReader(new String(in.readAllBytes(), StandardCharsets.UTF_8));
    }

    public static JsonElement parse(Reader reader, Strictness strictness) throws IOException {
        JsonReader json = new JsonReader(reader);
        json.setStrictness(strictness);
        return JsonDialect.ADAPTER.read(json);
    }

    /**
     * Reads one document as 1.12's {@code JsonUtils} reads it, at {@link Strictness#LEGACY_STRICT}.
     */
    public <T> T read(Reader reader, Class<T> type) throws IOException {
        return deserialize(parse(reader, Strictness.LEGACY_STRICT), type);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T deserialize(JsonElement json, Type type) {
        if (json == null) {
            return null;
        }
        Object binding = bindings.get(type);
        if (binding == null) {
            binding = bindings.computeIfAbsent(type, this::bind);
        }
        if (binding instanceof Deserializer deserializer) {
            return json.isJsonNull() && deserializer.nullSafe
                    ? null
                    : (T) deserializer.deserializer.deserialize(json, type, this);
        }
        return ((TypeAdapter<T>) binding).fromJsonTree(json);
    }

    private Object bind(Type type) {
        TypeAdapter<?> adapter = gson.getAdapter(TypeToken.get(type));
        if (adapter.getClass().getName().equals(TREE_TYPE_ADAPTER)) {
            Object deserializer = BREAKER.get(adapter, BREAKER.declaredField(adapter.getClass(), "deserializer"));
            if (deserializer != null) {
                return new Deserializer((JsonDeserializer<?>) deserializer, BREAKER.getBoolean(adapter,
                                BREAKER.declaredField(adapter.getClass(), "nullSafe")));
            }
        }
        return adapter;
    }

    private record Deserializer(JsonDeserializer<?> deserializer, boolean nullSafe) { }

}
