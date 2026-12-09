/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata.client;

import com.cleanroommc.cleanroom.strata.ClientStrataHooks;
import com.cleanroommc.cleanroom.strata.Decoder;
import com.cleanroommc.cleanroom.strata.StrataSystem;
import com.cleanroommc.cleanroom.strata.Vein;
import com.cleanroommc.cleanroom.strata.merge.Deposit;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.cleanroom.util.Namespaced;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;
import com.cleanroommc.vectra.api.set.objs.ObjOrderedSet;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import com.google.gson.JsonSyntaxException;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import org.apache.commons.lang3.Validate;
import org.jspecify.annotations.Nullable;

import net.minecraft.client.audio.Sound;
import net.minecraft.client.audio.SoundList;
import net.minecraft.client.resources.IResource;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.Tuple;
import net.minecraftforge.fml.relauncher.Side;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Each namespace's {@code sounds.json} as a client ASSETS category, streamed directly without building a JSON DOM.
 */
public final class VanillaSounds {

    private static final String FILE = "sounds";
    private static final boolean ENABLED = !"false".equalsIgnoreCase(System.getProperty("cleanroom.assets.sounds"));

    public static final Vein<SoundsFile, Map<Namespaced, List<Deposit<SoundsFile>>>> SOUNDS = Vein
            .client(FILE, Decoder.bytes(".json", SoundsFile::parseBytes))
            .candidates()
            .namespaceFile()
            .build();

    private VanillaSounds() { }

    /**
     * Every namespace's sounds, for {@code SoundHandler}.
     */
    public static List<Tuple<ResourceLocation, SoundList>> load(IResourceManager manager) {
        Map<Namespaced, List<Deposit<SoundsFile>>> files = files(manager);
        StrataResourceManager strata = StrataResourceManager.of(manager);
        return load(manager, files, strata == null ? _ -> false : strata::foreignHolds);
    }

    static List<Tuple<ResourceLocation, SoundList>> load(IResourceManager manager,
            @Nullable Map<Namespaced, List<Deposit<SoundsFile>>> files, Predicate<ResourceLocation> foreign) {
        List<Tuple<ResourceLocation, SoundList>> out = new ArrayList<>();
        ObjOrderedSet<String> domains = ObjSet.linked();
        domains.asSet().addAll(manager.getResourceDomains());
        if (files != null) {
            for (Namespaced id : files.keySet()) {
                if (FILE.equals(id.path())) {
                    domains.add(id.namespace());
                }
            }
        }
        for (String namespace : domains) {
            ResourceLocation file = new ResourceLocation(namespace, "sounds.json");
            if (files == null || foreign.test(file)) {
                read(manager, file, out);
                continue;
            }
            for (Deposit<SoundsFile> entry : files.getOrDefault(new Identifier(namespace, FILE), List.of())) {
                entry.value().addTo(namespace, out);
            }
        }
        return out;
    }

    /**
     * @return null when the resource manager reads them instead
     */
    private static @Nullable Map<Namespaced, List<Deposit<SoundsFile>>> files(IResourceManager manager) {
        if (!ENABLED) {
            return null;
        }
        StrataResourceManager strata = StrataResourceManager.of(manager);
        if (strata == null || !ClientStrataHooks.isGame(strata) || !StrataSystem.registry().frozen()) {
            return null;
        }
        if (ClientStrataHooks.reloadedAssets(strata, SOUNDS)) {
            return SOUNDS.live(Side.CLIENT);
        }
        return StrataSystem.clientPipeline().prepareNow(SOUNDS);
    }

    private static void read(IResourceManager manager, ResourceLocation file,
            List<Tuple<ResourceLocation, SoundList>> out) {
        List<IResource> resources;
        try {
            resources = manager.getAllResources(file);
        } catch (IOException e) {
            return;
        }
        for (IResource resource : resources) {
            try (IResource current = resource; InputStream in = current.getInputStream(); BufferedReader reader = new BufferedReader(
                    new InputStreamReader(in, StandardCharsets.UTF_8))) {
                reader.mark(1);
                if (reader.read() != '\uFEFF') {
                    reader.reset();
                }
                SoundsFile.parse(reader).addTo(file.namespace(), out);
            } catch (IOException | RuntimeException e) {
                CleanroomLog.strata().warn("Invalid sounds.json in {}", resource.getResourcePackName(), e);
            }
        }
    }

    /**
     * One {@code sounds.json}, read as {@code SoundHandler} reads it.
     */
    public record SoundsFile(Map<String, SoundList> events) {

        static SoundsFile parseBytes(byte[] bytes) throws IOException {
            int offset = bytes.length >= 3
                    && bytes[0] == (byte) 0xEF
                    && bytes[1] == (byte) 0xBB
                    && bytes[2] == (byte) 0xBF
                    ? 3
                    : 0;
            return parse(new StringReader(new String(bytes, offset, bytes.length - offset, StandardCharsets.UTF_8)));
        }

        static SoundsFile parse(Reader input) throws IOException {
            JsonReader reader = new JsonReader(input);
            reader.setStrictness(Strictness.LEGACY_STRICT);
            if (reader.peek() == JsonToken.NULL) {
                reader.nextNull();
                return new SoundsFile(Map.of());
            }
            Obj2ObjOrderedMap<String, SoundList> events = Obj2ObjMap.linked();
            reader.beginObject();
            while (reader.hasNext()) {
                String name = reader.nextName();
                if (events.put(name, readSoundList(reader)) != null) {
                    throw new JsonSyntaxException("Duplicate sound event " + name);
                }
            }
            reader.endObject();
            return new SoundsFile(events.asMap());
        }

        private static SoundList readSoundList(JsonReader reader) throws IOException {
            if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                throw new JsonSyntaxException("Expected entry to be a JsonObject, was " + reader.peek());
            }
            boolean replace = false;
            String subtitle = null;
            List<Sound> sounds = new ArrayList<>(4);
            reader.beginObject();
            while (reader.hasNext()) {
                switch (reader.nextName()) {
                    case "replace" -> replace = ModelReader.bool(reader, "replace");
                    case "subtitle" -> subtitle = ModelReader.string(reader, "subtitle");
                    case "sounds" -> readSounds(reader, sounds);
                    default -> reader.skipValue();
                }
            }
            reader.endObject();
            return new SoundList(sounds, replace, subtitle);
        }

        private static void readSounds(JsonReader reader, List<Sound> sounds) throws IOException {
            if (reader.peek() != JsonToken.BEGIN_ARRAY) {
                throw new JsonSyntaxException("Expected sounds to be a JsonArray, was " + reader.peek());
            }
            // The last of repeated members counts, as in a JSON tree
            sounds.clear();
            reader.beginArray();
            while (reader.hasNext()) {
                if (reader.peek() == JsonToken.STRING) {
                    sounds.add(new Sound(reader.nextString(), 1.0F, 1.0F, 1, Sound.Type.FILE, false));
                } else if (reader.peek() == JsonToken.BEGIN_OBJECT) {
                    sounds.add(readSound(reader));
                } else {
                    throw new JsonSyntaxException("Expected sound to be a string or object, was " + reader.peek());
                }
            }
            reader.endArray();
        }

        private static Sound readSound(JsonReader reader) throws IOException {
            String name = null;
            Sound.Type type = Sound.Type.FILE;
            float volume = 1.0F;
            float pitch = 1.0F;
            int weight = 1;
            boolean stream = false;
            reader.beginObject();
            while (reader.hasNext()) {
                switch (reader.nextName()) {
                    case "name" -> name = ModelReader.string(reader, "name");
                    case "type" -> {
                        String raw = ModelReader.string(reader, "type");
                        type = Sound.Type.getByName(raw);
                        Validate.notNull(type, "Invalid type");
                    }
                    case "volume" -> {
                        volume = ModelReader.number(reader, "volume");
                        Validate.isTrue(volume > 0.0F, "Invalid volume");
                    }
                    case "pitch" -> {
                        pitch = ModelReader.number(reader, "pitch");
                        Validate.isTrue(pitch > 0.0F, "Invalid pitch");
                    }
                    case "weight" -> {
                        weight = ModelReader.integer(reader, "weight");
                        Validate.isTrue(weight > 0, "Invalid weight");
                    }
                    case "stream" -> stream = ModelReader.bool(reader, "stream");
                    default -> reader.skipValue();
                }
            }
            reader.endObject();
            if (name == null) {
                throw new JsonSyntaxException("Missing name, expected to find a string");
            }
            return new Sound(name, volume, pitch, weight, type, stream);
        }

        void addTo(String namespace, List<Tuple<ResourceLocation, SoundList>> out) {
            for (Map.Entry<String, SoundList> event : events.entrySet()) {
                out.add(new Tuple<>(new ResourceLocation(namespace, event.getKey()), event.getValue()));
            }
        }

    }

}
