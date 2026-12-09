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

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonDeserializer;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import net.minecraft.util.ResourceLocation;

import java.io.IOException;
import java.io.StringReader;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIOException;

class DialectTest {

    private static final ResourceLocation ID = new ResourceLocation("test:entry");
    private static final String BOM = "\uFEFF";
    // Longer than the reader's fast path
    private static final String PADDING = "\"" + "x".repeat(8192) + "\"";

    private static byte[] bytes(String text) {
        return text.getBytes(UTF_8);
    }

    @Test
    void jsonTakesABomBeforeAPaddedFile() throws IOException {
        assertThat(JsonDialect.parse(bytes(BOM + "[" + PADDING + "]")).getAsJsonArray()).hasSize(1);
    }

    @Test
    void jsonErrorsSayWhere() {
        for (String prefix : List.of("", "\"p\": " + PADDING + ", ")) {
            assertThatIOException()
                    .isThrownBy(() -> JsonDialect.parse(bytes("{" + prefix + "\"a\": [1,\n }")))
                    .withMessageContaining("line 2 column 2 path $.a[1]");
        }
        assertThatIOException()
                .isThrownBy(() -> JsonDialect.parse(bytes("[".repeat(200_000))))
                .withMessageStartingWith("Nesting limit 255");
    }

    @Test
    void aFilesTrailingTextIsIgnored() throws IOException {
        for (String trailing : List.of("}", " {\"b\": 2}", "\n// left over", ",")) {
            AtomicInteger named = new AtomicInteger();
            byte[] file = bytes("{\"a\": 1}" + trailing);
            JsonElement json = JsonDialect.parse(file, () -> "file " + named.incrementAndGet());
            assertThat(json.getAsJsonObject().size()).isEqualTo(1);
            assertThat(named).as(trailing).hasValue(1);
            assertThat(JsonDialect.parseFirst(file)).as(trailing).isEqualTo(json);
        }
        JsonDialect.parse(bytes("{\"a\": 1}\n\n"), () -> {
            throw new AssertionError("asked for the name of a clean file");
        });
    }

    @Test
    void directBindingMatchesGsonsAndDoesNotKeepIt() throws Exception {
        String tree = "{\"name\":\"root\",\"size\":[1,2],\"children\":[{\"name\":\"a\",\"size\":null},{\"name\":\"b\"}]}";
        Gson gson = Node.gson();
        assertThat(DirectJson.of(gson).<Node>read(new StringReader(tree), Node.class))
                .usingRecursiveComparison()
                .isEqualTo(gson.fromJson(tree, Node.class));
        assertThat(DirectJson.of(gson)).isSameAs(DirectJson.of(gson));

        WeakReference<Gson> dropped = Node.readOnce(tree);
        for (int i = 0; i < 100 && dropped.get() != null; i++) {
            System.gc();
            Thread.sleep(10);
        }
        assertThat(dropped.get()).isNull();
    }

    private record Node(String name, List<Node> children, int[] size) {

        static Gson gson() {
            return new GsonBuilder().registerTypeAdapter(Node.class, (JsonDeserializer<Node>) (json, _, context) -> {
                        JsonObject object = json.getAsJsonObject();
                        List<Node> children = new ArrayList<>();
                        if (object.has("children")) {
                            object.getAsJsonArray("children")
                                    .forEach(child -> children.add(context.deserialize(child, Node.class)));
                        }
                        return new Node(object.get("name").getAsString(), children, context.deserialize(
                                        object.get("size"), int[].class));
                    }).create();
        }

        static WeakReference<Gson> readOnce(String tree) throws Exception {
            Gson gson = gson();
            DirectJson.of(gson).<Node>read(new StringReader(tree), Node.class);
            return new WeakReference<>(gson);
        }

    }

}
