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

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FileSchemaTest {

    private static final FileSchema SCHEMA = FileSchema.FIRST.then(json -> {
        json.add("b", json.remove("a"));
        return json;
    }).then(json -> {
        json.add("c", json.remove("b"));
        return json;
    });

    private static JsonObject read(String json) {
        return SCHEMA.read(JsonParser.parseString(json).getAsJsonObject(), "file.json");
    }

    @Test
    void olderFilesUpgradeStepByStepAndUnversionedOnesCountAsTheFirst() {
        assertThat(read("{\"schema\": 1, \"a\": 0}")).hasToString("{\"schema\":3,\"c\":0}");
        assertThat(read("{\"schema\": 2, \"b\": 0}")).hasToString("{\"schema\":3,\"c\":0}");
        assertThat(read("{\"schema\": 3, \"a\": 0}")).hasToString("{\"schema\":3,\"a\":0}");
        assertThat(read("{\"a\": 0}")).hasToString("{\"c\":0,\"schema\":3}");
    }

    @Test
    void newerFilesAndBadVersionsAreRefused() {
        for (String schema : new String[] { "4", "0", "1.5", "\"1\"", "null" }) {
            assertThatThrownBy(() -> read("{\"schema\": " + schema + "}"))
                    .as(schema)
                    .isInstanceOf(FileSchema.UnsupportedSchemaException.class)
                    .hasMessageContaining("file.json");
        }
    }

}
