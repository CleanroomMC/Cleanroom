/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.util;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;

/**
 * The versions of a JSON file format, from 1 to the current one. A file names its version in {@code schema}. An older
 * file is upgraded step by step, a newer one stops the load, and a file that names none is version 1.
 * {@snippet lang = java:
 * static final FileSchema SCHEMA = FileSchema.FIRST.then(json -> {
 *     json.add("ordering", json.remove("order"));
 *     return json;
 * });
 * }
 */
public final class FileSchema {

    public static final String MEMBER = "schema";
    /**
     * A format that has only had version 1.
     */
    public static final FileSchema FIRST = new FileSchema(List.of());

    private final List<UnaryOperator<JsonObject>> upgrades;

    private FileSchema(List<UnaryOperator<JsonObject>> upgrades) {
        this.upgrades = upgrades;
    }

    /**
     * Adds the next version.
     *
     * @param upgrade turns a file of the version before it into this one, and may change the object it's given
     */
    public FileSchema then(UnaryOperator<JsonObject> upgrade) {
        List<UnaryOperator<JsonObject>> next = new ArrayList<>(upgrades);
        next.add(upgrade);
        return new FileSchema(List.copyOf(next));
    }

    public int version() {
        return upgrades.size() + 1;
    }

    /**
     * @param where names the file
     * @return the file in the current version
     * @throws UnsupportedSchemaException when the file is newer, or its {@code schema} isn't a version
     */
    public JsonObject read(JsonObject json, String where) {
        JsonElement schema = json.get(MEMBER);
        double version = schema == null
                ? 1
                : schema.isJsonPrimitive() && schema.getAsJsonPrimitive().isNumber() ? schema.getAsDouble() : 0;
        if (version < 1 || version != Math.rint(version)) {
            throw new UnsupportedSchemaException(where + " has the schema " + schema + ", which must be a whole number "
                            + "from 1 to " + version());
        }
        if (version > version()) {
            throw new UnsupportedSchemaException(where + " has the schema " + schema
                            + ", and this Cleanroom reads up to " + version() + ". Update Cleanroom to use it");
        }
        if (version < version()) {
            for (UnaryOperator<JsonObject> upgrade : upgrades.subList((int) version - 1, upgrades.size())) {
                json = upgrade.apply(json);
            }
            json.addProperty(MEMBER, version());
        }
        return json;
    }

    /**
     * Not a parse error, so readers that skip malformed files let it through.
     */
    public static final class UnsupportedSchemaException extends RuntimeException {

        public UnsupportedSchemaException(String message) {
            super(message);
        }

    }

}
