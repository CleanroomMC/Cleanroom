/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.common.text;

import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;

import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;

/**
 * What {@code LanguageMap} calls, under its instance lock.
 */
public final class LanguageHooks {

    // Mods such as IC2 find LanguageMap's translations as its only Map field, so this state lives here
    private static final Map<String, String> INJECTED = new HashMap<>();
    /**
     * Each {@code Locale}'s translations, with what Strata put in at its last load, empty when vanilla read it all
     */
    private static final Obj2ObjMap<Map<String, String>, Map<String, String>> LOCALES = Obj2ObjMap.concurrentWeakIdentity();

    /**
     * The translations of the game's {@code Locale}, null on a dedicated server
     */
    private static @Nullable Map<String, String> locale;
    /**
     * What lang files gave outside Strata, so another value under the same key is a mod's
     */
    private static @Nullable Map<String, String> loaded;
    /**
     * What Strata last gave
     */
    private static Map<String, String> applied = Map.of();

    private LanguageHooks() { }

    public static void inject(Map<String, String> languageList, Map<String, String> translations) {
        begin(languageList);
        INJECTED.putAll(translations);
        languageList.putAll(translations);
    }

    /**
     * A mod's own lang file on a dedicated server, which {@link #apply} may override.
     */
    public static void injectFile(Map<String, String> languageList, Map<String, String> translations) {
        begin(languageList).putAll(translations);
        languageList.putAll(translations);
    }

    /**
     * Fills a {@code Locale}'s translations with Strata's before its own load runs.
     *
     * @param strata empty when vanilla reads the lang files itself
     */
    public static void loading(Map<String, String> properties, Map<String, String> strata) {
        properties.putAll(strata);
        LOCALES.put(properties, strata);
    }

    /**
     * Whether Strata filled {@code properties} at its last load, so the lang files have nothing to add.
     */
    public static boolean filled(Map<String, String> properties) {
        return !LOCALES.getOrDefault(properties, Map.of()).isEmpty();
    }

    /**
     * Swaps the language's translations and keeps what mods injected. The language goes on top on purpose, so a lang
     * file, a pack's included, overrides an injected default for the same key. {@link #inject} still wins until the
     * next replacement, as in Forge.
     */
    public static void replace(Map<String, String> languageList, Map<String, String> translations) {
        languageList.clear();
        languageList.putAll(INJECTED);
        languageList.putAll(translations);
        Map<String, String> strata = LOCALES.get(translations);
        if (strata != null) {
            locale = translations;
        }
        applied = strata == null ? Map.of() : strata;
        loaded = applied.isEmpty() ? new HashMap<>(translations) : new HashMap<>();
    }

    /**
     * Brings in what Strata's lang category gives now, and keeps every entry a mod wrote or changed.
     */
    public static void apply(Map<String, String> languageList, Map<String, String> translations) {
        Map<String, String> files = begin(languageList);
        merge(languageList, translations, files);
        INJECTED.forEach(languageList::putIfAbsent);
        if (locale != null) {
            merge(locale, translations, files);
        }
        applied = translations;
        // Strata's own keys are in applied from now on
        Map<String, String> rest = new HashMap<>();
        files.forEach((key, text) -> {
            if (!translations.containsKey(key)) {
                rest.put(key, text);
            }
        });
        loaded = rest;
    }

    private static Map<String, String> begin(Map<String, String> languageList) {
        Map<String, String> files = loaded;
        if (files == null) {
            loaded = files = new HashMap<>(languageList);
        }
        return files;
    }

    private static void merge(Map<String, String> live, Map<String, String> translations, Map<String, String> files) {
        applied.forEach((key, text) -> {
            if (!translations.containsKey(key)) {
                live.remove(key, text);
            }
        });
        translations.forEach((key, text) -> {
            String now = live.get(key);
            if (now == null || now.equals(files.get(key)) || now.equals(applied.get(key))) {
                live.put(key, text);
            }
        });
    }

}
