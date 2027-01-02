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

import com.cleanroommc.cleanroom.util.FileSchema;
import com.cleanroommc.cleanroom.util.Namespaced;
import com.cleanroommc.cleanroom.util.Parser;
import com.cleanroommc.cleanroom.util.ZipEntries;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonSyntaxException;
import com.google.gson.TypeAdapter;
import com.google.gson.reflect.TypeToken;
import org.jspecify.annotations.Nullable;

import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTSizeTracker;
import net.minecraft.nbt.NBTTagCompound;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.GZIPInputStream;

/**
 * Turns one file into a category's entry on a worker.
 * <p>
 * The {@code json} ones read {@code .json} files, whose {@code conditions} and {@code remove} Strata handles before the
 * parser runs. The others leave every byte to the category. A {@code JsonParseException} marks a file malformed.
 *
 * @param <E> the entry type
 */
public final class Decoder<E> {

    private final String suffix;
    private final @Nullable FileSchema schema;
    private final @Nullable Parser<? super JsonElement, ? extends E> json;
    private final @Nullable Parser<byte[], ? extends E> bytes;
    private final boolean ownsLegacyConditions;

    private Decoder(String suffix, @Nullable FileSchema schema, @Nullable Parser<? super JsonElement, ? extends E> json,
            @Nullable Parser<byte[], ? extends E> bytes, boolean ownsLegacyConditions) {
        this.suffix = suffix;
        this.schema = schema;
        this.json = json;
        this.bytes = bytes;
        this.ownsLegacyConditions = ownsLegacyConditions;
    }

    public static <E> Decoder<E> json(Parser<? super JsonElement, ? extends E> parser) {
        return new Decoder<>(".json", null, parser, null, false);
    }

    /**
     * For a format with versions. The parser sees each file in the current one, and a newer file fails the reload.
     */
    public static <E> Decoder<E> json(FileSchema schema, Parser<? super JsonElement, ? extends E> parser) {
        return new Decoder<>(".json", schema, parser, null, false);
    }

    /**
     * For an entry that {@code gson} reads.
     */
    public static <E> Decoder<E> json(Gson gson, Class<E> type) {
        return json(gson, TypeToken.get(type));
    }

    /**
     * For an entry that {@code gson} reads.
     */
    public static <E> Decoder<E> json(Gson gson, TypeToken<E> type) {
        TypeAdapter<E> adapter = gson.getAdapter(type);
        return json(json -> {
            E value = adapter.fromJsonTree(json);
            if (value == null) {
                throw new JsonParseException("Expected a value but was " + json);
            }
            return value;
        });
    }

    /**
     * Reads the lines of a UTF-8 text file without a leading BOM.
     */
    public static <E> Decoder<E> text(String suffix, Parser<? super List<String>, ? extends E> parser) {
        return bytes(suffix, bytes -> {
            String text = new String(bytes, StandardCharsets.UTF_8);
            return parser.parse((text.startsWith("\uFEFF") ? text.substring(1) : text).lines().toList());
        });
    }

    /**
     * Reads the root compound of a {@code .nbt} file, gzipped or plain.
     */
    public static <E> Decoder<E> nbt(Parser<? super NBTTagCompound, ? extends E> parser) {
        return bytes(".nbt", bytes -> parser.parse(readNbt(bytes)));
    }

    /**
     * Leaves the whole file to {@code parser}.
     */
    public static <E> Decoder<E> bytes(String suffix, Parser<byte[], ? extends E> parser) {
        return new Decoder<>(suffix, null, null, parser, false);
    }

    static boolean gzipped(byte[] bytes) {
        return bytes.length >= 2 && (bytes[0] & 0xFF) == 0x1F && (bytes[1] & 0xFF) == 0x8B;
    }

    /**
     * Stops at {@link ZipEntries#MAX_BYTES}, because a small gzip can inflate without limit.
     */
    static NBTTagCompound readNbt(byte[] bytes) throws IOException {
        InputStream in = new ByteArrayInputStream(bytes);
        if (gzipped(bytes)) {
            in = new BufferedInputStream(new GZIPInputStream(in));
        }
        try (DataInputStream data = new DataInputStream(in)) {
            return CompressedStreamTools.read(data, new NBTSizeTracker(ZipEntries.MAX_BYTES));
        } catch (RuntimeException e) {
            // The size and depth limits throw RuntimeException, a truncated tag ReportedException
            throw new IOException("Malformed NBT", e);
        }
    }

    /**
     * @return what its files end in, which ids leave out
     */
    public String suffix() {
        return suffix;
    }

    /**
     * @return whether Strata reads {@code conditions} and {@code remove} from its files
     */
    public boolean conditional() {
        return json != null;
    }

    /**
     * Whether a legacy file reaches the parser with its {@code conditions} and {@code remove} still in, for the
     * category to evaluate on the game thread.
     */
    public boolean ownsLegacyConditions() {
        return ownsLegacyConditions;
    }

    Decoder<E> ownLegacyConditions() {
        return new Decoder<>(suffix, schema, json, bytes, true);
    }

    /**
     * @param document the parsed file when this is {@link #conditional}, else null
     */
    @Nullable
    E decode(Namespaced id, byte[] file, @Nullable JsonElement document) throws Exception {
        if (json == null) {
            return bytes.parse(file);
        }
        if (schema != null) {
            if (!(document instanceof JsonObject object)) {
                throw new JsonSyntaxException("Expected a JSON object for versioned file " + id);
            }
            return json.parse(schema.read(object, id.toString()));
        }
        return json.parse(document);
    }

}
