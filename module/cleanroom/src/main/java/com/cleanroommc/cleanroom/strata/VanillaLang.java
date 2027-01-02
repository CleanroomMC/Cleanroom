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

import com.cleanroommc.cleanroom.strata.dialect.JsonDialect;
import com.cleanroommc.cleanroom.strata.merge.Deposit;
import com.cleanroommc.vectra.api.map.objs.Obj2IntMap;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonSyntaxException;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.dedicated.DedicatedServer;
import net.minecraft.util.text.translation.LanguageMap;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Translations as categories, one for a dedicated server and one for a client.
 */
public final class VanillaLang {

    private static final String EN_US = "en_us";
    private static final List<String> ONLY_EN_US = List.of(EN_US);
    private static final Pattern NUMERIC_VARIABLE_PATTERN = Pattern.compile("%(\\d+\\$)?[\\d\\.]*[df]");

    private static volatile String serverLanguage = EN_US;

    /**
     * Read from {@code assets/}, where a dedicated server finds its lang files too.
     */
    public static final Vein<Map<String, String>, Map<String, String>> LANG = lang(Vein.server("lang", Decoder.bytes(
                            ".lang", VanillaLang::parseLang)),
            () -> serverLanguage)
            .directory("assets")
            .legacyAssets()
            .build();
    public static final Vein<Map<String, String>, Map<String, String>> CLIENT_LANG = lang(Vein.client("lang",
                    Decoder.bytes(".lang", VanillaLang::parseLang)),
            ClientStrataHooks::language).build();

    private VanillaLang() { }

    static List<String> locales(String language) {
        return language.equals(EN_US) ? ONLY_EN_US : List.of(EN_US, language);
    }

    private static boolean readsLocale(String language, String path) {
        return path.equals(EN_US) || (!language.equals(EN_US) && path.equals(language));
    }

    private static Map<String, String> mergeLang(List<Deposit<Map<String, String>>> entries, String language) {
        Map<String, String> out = new HashMap<>();
        for (String locale : locales(language)) {
            Obj2IntMap<String> removed = Obj2IntMap.create();
            for (int i = 0; i < entries.size(); i++) {
                Deposit<Map<String, String>> entry = entries.get(i);
                if (entry.id().path().equals(locale) && entry.value() == null) {
                    removed.put(entry.id().namespace(), i);
                }
            }
            for (int i = 0; i < entries.size(); i++) {
                Deposit<Map<String, String>> entry = entries.get(i);
                if (entry.id().path().equals(locale)
                        && entry.value() != null
                        && i > removed.getOrDefault(entry.id().namespace(), -1)) {
                    out.putAll(entry.value());
                }
            }
        }
        return out;
    }

    private static Map<String, String> parseJsonLang(byte[] bytes) throws IOException {
        JsonElement parsed = JsonDialect.parse(bytes, () -> "lang json");
        if (!(parsed instanceof JsonObject object)) {
            throw new JsonSyntaxException("Expected a JSON object mapping translation keys to strings");
        }
        Map<String, String> out = new HashMap<>(object.size());
        for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
            JsonElement value = entry.getValue();
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
                throw new JsonSyntaxException("Translation key '" + entry.getKey() + "' must map to a string");
            }
            out.put(entry.getKey(), NUMERIC_VARIABLE_PATTERN.matcher(value.getAsString()).replaceAll("%$1s"));
        }
        return out;
    }

    private static Map<String, String> parseLang(byte[] bytes) throws IOException {
        try (InputStream in = new ByteArrayInputStream(bytes)) {
            return LanguageMap.parseLangFile(in);
        }
    }

    private static Vein.Builder<Map<String, String>, Map<String, String>, Map<String, String>> lang(
            Vein.Builder<Map<String, String>, ?, ?> builder, Supplier<String> language) {
        return builder.also(Decoder.bytes(".json", VanillaLang::parseJsonLang))
                .reads(id -> readsLocale(language.get(), id.path()))
                .merge(entries -> mergeLang(entries, language.get()))
                .empty(Map.of());
    }

    static void serverStarting(MinecraftServer server) {
        if (server.isDedicatedServer() && server instanceof DedicatedServer dedicated) {
            serverLanguage = dedicated.getStringProperty("language", EN_US).toLowerCase(Locale.ROOT);
        }
    }

}
