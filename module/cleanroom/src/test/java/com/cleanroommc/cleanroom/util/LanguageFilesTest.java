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

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.InputStreamReader;
import java.util.Objects;
import java.util.Properties;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

class LanguageFilesTest {

    private static Properties language(String code) throws IOException {
        Properties keys = new Properties();
        try (InputStreamReader in = new InputStreamReader(Objects.requireNonNull(
                        LanguageFilesTest.class.getResourceAsStream("/assets/cleanroom/lang/" + code + ".lang")),
                UTF_8)) {
            keys.load(in);
        }
        return keys;
    }

    @ParameterizedTest
    @ValueSource(strings = { "zh_cn", "zh_tw" })
    void translatesEveryKeyWithTheSamePlaceholders(String code) throws IOException {
        Properties english = language("en_us");
        Properties translated = language(code);
        assertThat(translated.keySet()).isEqualTo(english.keySet());
        assertThat(translated).allSatisfy((key, text) -> assertThat(((String) text).split("%s", -1))
                .as("%s", key)
                .hasSameSizeAs(((String) english.get(key)).split("%s", -1)));
    }

}
