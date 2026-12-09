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

import com.cleanroommc.cleanroom.util.Namespaced;
import zone.rong.imaginebreaker.Index;
import zone.rong.imaginebreaker.api.ImagineBreaker;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.FileResourcePack;
import net.minecraft.client.resources.IResource;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.client.resources.LanguageManager;
import net.minecraft.client.resources.Locale;
import net.minecraft.client.resources.SimpleReloadableResourceManager;
import net.minecraft.client.resources.data.MetadataSerializer;
import net.minecraft.client.settings.GameSettings;
import net.minecraft.init.Bootstrap;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.relauncher.Side;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.cleanroommc.cleanroom.strata.StrataFixture.load;
import static com.cleanroommc.cleanroom.strata.StrataFixture.zip;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * How the language Strata read reaches the game's locale, through the calls mods hook.
 */
class LocaleLoadTest {

    private static final ImagineBreaker BREAKER = Index.get();
    private static final ResourceLocation FILE = new ResourceLocation("corelib", "lang/en_us.lang");

    private final Manager manager = new Manager();
    private final LanguageManager languages = new LanguageManager(new MetadataSerializer(), "en_us");

    @TempDir Path dir;

    private Path pack;
    private Object before;

    @BeforeAll
    static void bootstrap() {
        Bootstrap.register();
    }

    private static void set(Class<?> owner, @Nullable Object on, String field, @Nullable Object value) {
        BREAKER.set(on, BREAKER.declaredField(owner, field), value);
    }

    private static Locale load(IResourceManager manager) {
        Locale locale = new Locale();
        locale.loadLocaleDataFiles(manager, List.of("en_us"));
        return locale;
    }

    @BeforeEach
    void game() throws IOException {
        pack = zip(dir.resolve("pack.zip"), Map.of("pack.mcmeta", "{}", "assets/corelib/lang/en_us.lang",
                        "item.chest=Disk chest\nitem.disk=Disk"));
        manager.reloadResourcePack(new FileResourcePack(pack.toFile()));
        Minecraft minecraft = BREAKER.allocate(Minecraft.class);
        GameSettings settings = BREAKER.allocate(GameSettings.class);
        settings.language = "en_us";
        set(Minecraft.class, minecraft, "gameSettings", settings);
        set(Minecraft.class, minecraft, "resourceManager", manager);
        before = BREAKER.get(null, BREAKER.declaredField(Minecraft.class, "instance"));
        set(Minecraft.class, null, "instance", minecraft);
        languages.onResourceManagerReload(manager);
    }

    @AfterEach
    void restore() {
        set(ClientStrataHooks.class, null, "game", null);
        set(ClientStrataHooks.class, null, "lang", null);
        VanillaLang.CLIENT_LANG.reset(Side.CLIENT);
        languages.onResourceManagerReload(manager);
        set(Minecraft.class, null, "instance", before);
    }

    @Test
    void aServedLoadAsksForEveryFileAndGetsNone() throws IOException {
        apply(Map.of("item.chest", "Pack chest"));
        manager.asked.clear();
        Locale locale = load(manager);
        assertThat(manager.asked).contains(FILE);
        assertThat(locale.formatMessage("item.chest", new Object[0])).isEqualTo("Pack chest");
        assertThat(locale.hasKey("item.disk")).isFalse();
        // Anyone else still finds the file, and another manager's locale reads its own
        assertThat(manager.getAllResources(FILE)).hasSize(1);
        Manager other = new Manager();
        other.reloadResourcePack(new FileResourcePack(pack.toFile()));
        assertThat(load(other).formatMessage("item.chest", new Object[0])).isEqualTo("Disk chest");
    }

    /**
     * What an ASSETS apply does outside a resource reload.
     */
    private void apply(Map<String, String> translations) {
        set(ClientStrataHooks.class, null, "game", manager.strata());
        ClientStrataHooks.reading();
        VanillaLang.CLIENT_LANG.apply(Side.CLIENT, translations);
        ClientStrataHooks.langApplied();
    }

    private static final class Manager extends SimpleReloadableResourceManager {

        private final List<Namespaced> asked = new ArrayList<>();

        private Manager() {
            super(new MetadataSerializer());
        }

        @Override
        public List<IResource> getAllResources(ResourceLocation location) throws IOException {
            asked.add(location);
            return super.getAllResources(location);
        }

    }

}
