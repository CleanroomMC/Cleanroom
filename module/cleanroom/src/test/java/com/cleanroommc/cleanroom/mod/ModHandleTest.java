/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.mod;

import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptors;
import com.cleanroommc.cleanroom.client.strata.ModEntry;
import com.cleanroommc.cleanroom.discovery.ModSource;
import zone.rong.imaginebreaker.Index;
import zone.rong.imaginebreaker.api.ImagineBreaker;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.client.resources.I18n;
import net.minecraft.client.resources.Locale;
import net.minecraftforge.fml.common.DummyModContainer;
import net.minecraftforge.fml.common.ModContainer;
import net.minecraftforge.fml.common.ModMetadata;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

class ModHandleTest {

    private static Map<String, String> lang;

    @BeforeAll
    @SuppressWarnings("unchecked")
    static void locale() {
        ImagineBreaker breaker = Index.get();
        Locale locale = new Locale();
        breaker.set(null, breaker.declaredField(I18n.class, "i18nLocale"), locale);
        lang = (Map<String, String>) breaker.get(locale, breaker.declaredField(Locale.class, "properties"));
    }

    private static CleanroomModContainer container(String json) {
        List<String> problems = new ArrayList<>();
        ModDescriptor mod = ModDescriptors.parse(json.getBytes(UTF_8), ModDescriptor.MOD_FILE, "test", problems);
        assertThat(problems).isEmpty();
        File jar = new File(mod.id() + ".jar");
        return new CleanroomModContainer(mod, new ModSource(jar, jar));
    }

    @AfterEach
    void clearLang() {
        lang.clear();
    }

    @Test
    void modListReadsALegacyModsLiveMetadata() {
        ModMetadata meta = new ModMetadata();
        meta.modId = "legacy";
        meta.name = "Legacy Mod";
        meta.version = "1.0";
        meta.description = "Adds pipes.";
        meta.authorList = List.of("cpw", "fry");
        meta.url = "https://example.com";
        meta.logoFile = "/logo.png";
        meta.credits = null;
        meta.updateJSON = null;
        meta.modProperties.put("license", "LGPL v2.1");
        meta.modProperties.put("issueTrackerUrl", "https://example.com/issues");
        ModContainer container = new DummyModContainer(meta) {

            @Override
            public String getDisplayVersion() {
                return "1.0 (Display)";
            }

        };

        ModHandle handle = Mods.handle(container);
        assertThat(handle).isInstanceOf(LegacyModHandle.class);
        ModEntry data = ModEntry.of(handle);
        assertThat(data.name()).isEqualTo("Legacy Mod");
        assertThat(data.version()).isEqualTo("1.0 (Display)");
        assertThat(data.innerVersion()).isEqualTo("1.0");
        assertThat(data.description()).isEqualTo("Adds pipes.");
        assertThat(data.authors()).isEqualTo("cpw, fry");
        assertThat(data.homepage()).isEqualTo("https://example.com");
        assertThat(data.license()).isEqualTo("LGPL v2.1");
        assertThat(data.issueTracker()).isEqualTo("https://example.com/issues");
        assertThat(data.banner()).isEqualTo("/logo.png");
        assertThat(data.credits()).isNull();
    }

}
