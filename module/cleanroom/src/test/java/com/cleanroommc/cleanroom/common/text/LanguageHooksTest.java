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

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Drives the hooks with maps of its own, in the order the game calls them.
 */
class LanguageHooksTest {

    private final Map<String, String> list = new HashMap<>();
    private final Map<String, String> locale = new HashMap<>();

    @AfterEach
    void forgetTheLocale() {
        load(Map.of(), Map.of());
    }

    @Test
    void aLaterApplyChangesAndDropsOnlyWhatStrataGave() {
        load(Map.of(), Map.of("a", "A", "b", "B", "c", "C", "foreign", "Read"));
        LanguageHooks.apply(list, Map.of("a", "A", "b", "B", "c", "C", "d", "D"));
        list.put("b", "mod");
        list.put("d", "mod");

        LanguageHooks.apply(list, Map.of("a", "A2", "b", "B2", "foreign", "Pack"));

        assertThat(list)
                .containsEntry("a", "A2")
                .containsEntry("b", "mod")
                .containsEntry("d", "mod")
                .containsEntry("foreign", "Pack")
                .doesNotContainKey("c");
        assertThat(locale).containsEntry("a", "A2").containsEntry("b", "B2").doesNotContainKeys("c", "d");
    }

    /**
     * A dedicated server never loads a {@code Locale}. Each mod's own lang file counts as a file.
     */
    @Test
    void aServersModFilesGiveWayAndItsInjectedLinesStay() {
        LanguageHooks.replace(list, Map.of("vanilla", "Vanilla"));
        LanguageHooks.injectFile(list, Map.of("mod.item", "English", "coremod.item", "Fake source"));
        LanguageHooks.inject(list, Map.of("hooks.script", "Script"));

        LanguageHooks.apply(list, Map.of("vanilla", "Vanilla", "mod.item", "Deutsch", "hooks.script", "File"));

        assertThat(list)
                .containsEntry("mod.item", "Deutsch")
                .containsEntry("coremod.item", "Fake source")
                .containsEntry("hooks.script", "Script");
    }

    @Test
    void theLanguageStillGoesOverInjectedLinesOnAReload() {
        load(Map.of(), Map.of());
        LanguageHooks.inject(list, Map.of("hooks.default", "Default", "hooks.other", "Other"));
        load(Map.of("hooks.default", "Pack"), Map.of());
        assertThat(list).containsEntry("hooks.default", "Pack").containsEntry("hooks.other", "Other");

        LanguageHooks.apply(list, Map.of());
        assertThat(list).containsEntry("hooks.default", "Default");
    }

    /**
     * {@code Locale.loadLocaleDataFiles}, then {@code LanguageMap.replaceWith}.
     */
    private void load(Map<String, String> strata, Map<String, String> files) {
        locale.clear();
        LanguageHooks.loading(locale, strata);
        locale.putAll(files);
        LanguageHooks.replace(list, locale);
    }

}
