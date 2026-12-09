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
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.google.gson.Strictness;
import com.google.gson.TypeAdapter;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.google.gson.stream.MalformedJsonException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIOException;

/**
 * Differential equivalence tests between {@link JsonDialect}'s fast byte parser and Gson at
 * {@link Strictness#LEGACY_STRICT}.
 */
class FastJsonEquivalenceTest {

    private static final TypeAdapter<JsonElement> GSON = new Gson().getAdapter(JsonElement.class);

    private static JsonElement gsonParse(String text) throws IOException {
        JsonReader reader = new JsonReader(new StringReader(text));
        reader.setStrictness(Strictness.LEGACY_STRICT);
        JsonElement value = GSON.read(reader);
        if (reader.peek() != JsonToken.END_DOCUMENT) {
            throw new MalformedJsonException("Trailing token " + reader.peek());
        }
        return value;
    }

    private static void assertTreesMatch(JsonElement actual, JsonElement expected, String context) {
        assertThat(actual.getClass()).as(context).isEqualTo(expected.getClass());
        if (expected instanceof JsonObject expObj) {
            JsonObject actObj = actual.getAsJsonObject();
            assertThat(actObj.keySet()).as(context).containsExactlyElementsOf(expObj.keySet());
            for (Map.Entry<String, JsonElement> entry : expObj.entrySet()) {
                assertTreesMatch(actObj.get(entry.getKey()), entry.getValue(), context + "." + entry.getKey());
            }
        } else if (expected instanceof JsonArray expArr) {
            JsonArray actArr = actual.getAsJsonArray();
            assertThat(actArr).as(context).hasSize(expArr.size());
            for (int i = 0; i < expArr.size(); i++) {
                assertTreesMatch(actArr.get(i), expArr.get(i), context + "[" + i + "]");
            }
        } else if (expected instanceof JsonPrimitive expPrim) {
            JsonPrimitive actPrim = actual.getAsJsonPrimitive();
            assertThat(actPrim.isBoolean()).as(context).isEqualTo(expPrim.isBoolean());
            assertThat(actPrim.isNumber()).as(context).isEqualTo(expPrim.isNumber());
            assertThat(actPrim.isString()).as(context).isEqualTo(expPrim.isString());
            if (expPrim.isNumber()) {
                assertThat(actPrim.getAsString()).as(context).isEqualTo(expPrim.getAsString());
            } else {
                assertThat(actPrim).as(context).isEqualTo(expPrim);
            }
        } else {
            assertThat(actual).as(context).isEqualTo(expected);
        }
    }

    @Test
    void matchesGsonAcrossEscapesUnicodeNumbersAndNestedStructures() throws IOException {
        List<String> samples = List.of("null", "true", "false", "0", "-0", "42", "-12345678901234567890",
                "3.141592653589793", "1e10", "1.25E-4", "\"\"", "\"plain ascii\"",
                "\"escaped \\\" \\\\ \\/ \\b \\f \\n \\r \\t\"", "\"unicode \\u0041 \\u00e9 \\u4e2d \\uD83D\\uDE00\"",
                "\"utf8 café 日本語 \uD83D\uDE00\"", "\"raw\ttab\"", "\"raw\nnewline\"",
                "\uFEFF{\"bom\":true,\"arr\":[1,2.0,-3e+2,null,true,false,\"x\"]}",
                "{\"type\":\"minecraft:crafting_shaped\",\"pattern\":[\"###\",\" # \",\" # \"],"
                        + "\"key\":{\"#\":{\"item\":\"minecraft:planks\",\"data\":0}},"
                        + "\"result\":{\"item\":\"minecraft:wooden_pickaxe\",\"count\":1}}",
                "{\"criteria\":{\"has_iron\":{\"trigger\":\"minecraft:inventory_changed\","
                        + "\"conditions\":{\"items\":[{\"item\":\"minecraft:iron_ingot\"}]}}},"
                        + "\"requirements\":[[\"has_iron\"]]}",
                "{\"pools\":[{\"rolls\":1,\"entries\":[{\"type\":\"item\",\"name\":\"minecraft:diamond\","
                        + "\"functions\":[{\"function\":\"set_count\",\"count\":{\"min\":1,\"max\":3}}]}]}]}",
                "{\"a\":1,\"a\":2}", "{\"empty\":{},\"list\":[]}");
        for (String sample : samples) {
            byte[] utf8 = sample.getBytes(StandardCharsets.UTF_8);
            JsonElement fast = JsonDialect.parse(utf8);
            JsonElement expected = gsonParse(sample);
            assertTreesMatch(fast, expected, sample);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = { 1023, 1024, 1025 })
    void numberTokenLimitMatchesGson(int length) throws IOException {
        String sample = "[" + "1".repeat(length) + "]";
        byte[] bytes = sample.getBytes(StandardCharsets.UTF_8);
        if (length < 1024) {
            assertTreesMatch(JsonDialect.parse(bytes), gsonParse(sample), "number");
        } else {
            assertThatIOException().isThrownBy(() -> gsonParse(sample));
            assertThatIOException().isThrownBy(() -> JsonDialect.parse(bytes));
            assertThatIOException().isThrownBy(() -> JsonDialect.parse(bytes, () -> "numbers.json"));
        }
    }

    @Test
    void nestingBeyondFastDepthMatchesGson() throws IOException {
        String deep = "[".repeat(80) + "{\"ok\":true}" + "]".repeat(80);
        assertTreesMatch(JsonDialect.parse(deep.getBytes(StandardCharsets.UTF_8)), gsonParse(deep), "depth-80");
    }

    @ParameterizedTest
    @ValueSource(strings = {
                    "", "   \n\t\r  ", "{", "}", "[1,]", "{\"a\":1,}", "{a:1}", "{'a':1}", "01", "-", "1.", "1e", "1e+",
                    "NaN", "Infinity", "\"unterminated", "\"bad \\x escape\"", "\"bad \\u123\"", "true false",
                    "{\"a\":1} {\"b\":2}", "tru", "nul", "fals", "{\"a\": 1 // c\n}", "{\"a\": }"
            })
    void malformedAndTrailingInputsRejectLikeGson(String bad) {
        assertThatIOException().isThrownBy(() -> gsonParse(bad));
        assertThatIOException().isThrownBy(() -> JsonDialect.parse(bad.getBytes(StandardCharsets.UTF_8)));
    }

}
