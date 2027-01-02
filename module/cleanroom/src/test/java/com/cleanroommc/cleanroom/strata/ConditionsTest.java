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

import com.cleanroommc.cleanroom.strata.condition.Conditions;
import com.cleanroommc.cleanroom.strata.condition.LegacyConditions;
import com.cleanroommc.cleanroom.util.Identifier;
import zone.rong.imaginebreaker.Index;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import net.minecraft.launchwrapper.Launch;
import net.minecraftforge.common.config.ConfigManager;
import net.minecraftforge.common.crafting.IConditionFactory;
import net.minecraftforge.common.crafting.JsonContext;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

import static com.cleanroommc.cleanroom.strata.StrataFixture.folder;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

class ConditionsTest {

    private static final Conditions CONDITIONS = new Conditions();
    private static final String CONFIG = "'type': 'cleanroom:config_value', 'config': '" + Config.class.getName()
            + "::";

    private static boolean unannotatedLoaded;

    @BeforeAll
    static void register() {
        CONDITIONS.register(Identifier.parse("test:on"), (_, _) -> true);
        CONDITIONS.register(Identifier.parse("test:boom"), (_, _) -> {
            throw new AssertionError("evaluated past the answer");
        });
        CONDITIONS.register(Identifier.parse("test:mod_id"), (_, context) -> context.modId().equals("mymod"));
        configs().computeIfAbsent("mymod", _ -> new HashSet<>()).add(Config.class);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Set<Class<?>>> configs() {
        Index.get().ensureInitialized(ConfigManager.class);
        return (Map<String, Set<Class<?>>>) Index.get()
                .get(null, Index.get().declaredField(ConfigManager.class, "MOD_CONFIG_CLASSES"));
    }

    private static boolean holds(Conditions conditions, String json) {
        return conditions.holds(JsonParser.parseString(json.replace('\'', '"')), "mymod",
                BooleanSupplier::getAsBoolean);
    }

    private static boolean holds(String... conditions) {
        return holds(CONDITIONS, "[{" + String.join("}, {", conditions) + "}]");
    }

    private static JsonObject factories(String name, Class<?> type) {
        return JsonParser.parseString("{\"conditions\": {\"" + name + "\": \"" + type.getName() + "\"}}")
                .getAsJsonObject();
    }

    private static @Nullable IConditionFactory legacy(Conditions conditions, String kind, String type) {
        return LegacyConditions.inKind(kind, () -> conditions.legacyBridge().legacy(Identifier.parse(type)));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`',
            value = {
                    "[] | true", "[{'type': 'forge:false'}, {'type': 'test:boom'}] | false",
                    "[{'type': 'forge:not', 'value': {'type': 'forge:false'}}] | true",
                    "[{'type': 'forge:and', 'values': []}] | true",
                    "[{'type': 'forge:and', 'values': [{'type': 'forge:false'}, {'type': 'test:boom'}]}] | false",
                    "[{'type': 'forge:or', 'values': []}] | false",
                    "[{'type': 'forge:or', 'values': [{'type': 'test:on'}, {'type': 'absent:type'}]}] | true",
                    "[{'type': 'test:mod_id'}] | true", "[{'type': 'cleanroom:mod', 'id': 'absent'}] | false",
                    "[{'type': 'cleanroom:library', 'key': 'com.example:absent', 'version': '[1,)'}] | false"
            })
    void evaluatesInOrderUntilTheAnswerIsKnown(String conditions, boolean expected) {
        assertThat(holds(CONDITIONS, conditions)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`',
            value = {
                    "enableSteel' | true", "enableSteel', 'value': 'TRUE' | true",
                    "enableSteel', 'value': false | false", "disabled' | false", "answer', 'value': 42 | true",
                    "general.tier', 'value': 'Iron' | true", "general.nothing' | false",
                    "general', 'value': 'x' | false", "enablesteel' | false", "hidden' | false", "ignored' | false"
            })
    void configValueReadsConfigClasses(String rest, boolean expected) {
        assertThat(holds(CONFIG + rest)).isEqualTo(expected);
    }

    @Test
    void configValueReadsOnlyRegisteredConfigsAndWithoutLoadingOthers() {
        String type = "'type': 'cleanroom:config_value', 'config': '";
        assertThat(holds(type + Unannotated.class.getName() + "::loaded'")).isFalse();
        assertThat(unannotatedLoaded).isFalse();
        assertThat(holds(type + "absent.Config::x'")).isFalse();

        String late = type + Late.class.getName() + "::on'";
        assertThat(holds(late)).isFalse();
        configs().put("late", Set.of(Late.class));
        try {
            assertThat(holds(late)).isTrue();
        } finally {
            configs().remove("late");
        }
    }

    @Test
    void configValueReadsConfigFilesInsideTheFolder(@TempDir Path home) throws IOException {
        folder(home, Map.of("config/mymod/common.cfg", "general {\n    B:steel=true\n    S:tier=iron\n}\n",
                        "outside.cfg", "general {\n    B:x=true\n}\n"));
        Files.createSymbolicLink(home.resolve("config/link.cfg"), home.resolve("outside.cfg"));
        File previous = Launch.minecraftHome;
        Launch.minecraftHome = home.toFile();
        try {
            String type = "'type': 'cleanroom:config_value', 'config': '";
            assertThat(holds(type + "mymod/common.cfg::general.steel'")).isTrue();
            assertThat(holds(type + "mymod/common.cfg::general.tier', 'value': 'IRON'")).isTrue();
            assertThat(holds(type + "mymod/common.cfg::general.missing'")).isFalse();
            assertThat(holds(type + "link.cfg::general.x'")).isTrue();
            assertThat(holds(type + "../outside.cfg::general.x'")).isFalse();
            assertThat(holds(type + "absent.cfg::general.x'")).isFalse();
            assertThat(home.resolve("config/absent.cfg")).doesNotExist();
        } finally {
            Launch.minecraftHome = previous;
        }
    }

    @Test
    void legacyFilesSeeTheFactoryOfTheirOwnKind() {
        Conditions conditions = new Conditions();
        conditions.legacyBridge().registerForge(Identifier.parse("mymod:code"), new Never());
        conditions.legacyBridge().factories("mymod", "recipes", factories("x", Always.class));
        conditions.legacyBridge().factories("mymod", "advancements", factories("x", Never.class));
        conditions.legacyBridge().factories("mymod", "recipes", factories("only", Always.class));
        conditions.legacyBridge().factories("mymod", "recipes", factories("code", Always.class));

        assertThat(conditions.legacyBridge().legacy(Identifier.parse("mymod:x"))).isNull();
        assertThat(legacy(conditions, "recipes", "mymod:x")).isInstanceOf(Always.class);
        assertThat(legacy(conditions, "advancements", "mymod:x")).isInstanceOf(Never.class);
        assertThatExceptionOfType(JsonSyntaxException.class).isThrownBy(() -> legacy(conditions, "advancements",
                "mymod:only"));
        assertThat(legacy(conditions, "recipes", "mymod:code")).isInstanceOf(Always.class);
        assertThat(legacy(conditions, "advancements", "mymod:code")).isInstanceOf(Never.class);
        assertThat(legacy(conditions, "advancements", "forge:false")).isNull();
        // New-layout files keep the first registration
        assertThat(holds(conditions, "[{'type': 'mymod:x'}]")).isTrue();
    }

    @Test
    void aBadFactoryIsSkippedAlone() {
        Conditions conditions = new Conditions();
        JsonObject factories = factories("string", String.class);
        JsonObject entries = factories.getAsJsonObject("conditions");
        entries.addProperty("absent", "absent.Factory");
        entries.addProperty("exploding", Exploding.class.getName());
        entries.addProperty("number", 1);
        entries.addProperty("always", Always.class.getName());
        conditions.legacyBridge().factories("mymod", "recipes", factories);

        assertThat(holds(conditions, "[{'type': 'mymod:always'}]")).isTrue();
        for (String skipped : List.of("string", "absent", "exploding", "number")) {
            conditions.register(new Identifier("mymod", skipped), (_, _) -> false);
        }
    }

    @net.minecraftforge.common.config.Config(modid = "mymod")
    public static final class Config {

        public static boolean enableSteel = true;
        public static boolean disabled = false;
        public static int answer = 42;
        public static Category general = new Category();
        @net.minecraftforge.common.config.Config.Ignore public static boolean ignored = true;
        static boolean hidden = true;

        public static final class Category {

            public String tier = "iron";
            public Object nothing;

        }

    }

    @net.minecraftforge.common.config.Config(modid = "late")
    public static final class Late {

        public static boolean on = true;

    }

    public static final class Unannotated {

        public static boolean loaded = true;

        static {
            unannotatedLoaded = true;
        }

    }

    public static final class Always implements IConditionFactory {

        @Override
        public BooleanSupplier parse(JsonContext context, JsonObject json) {
            return () -> true;
        }

    }

    public static final class Never implements IConditionFactory {

        @Override
        public BooleanSupplier parse(JsonContext context, JsonObject json) {
            return () -> false;
        }

    }

    public static final class Exploding implements IConditionFactory {

        static {
            if (true) {
                throw new IllegalStateException("static initializer");
            }
        }

        @Override
        public BooleanSupplier parse(JsonContext context, JsonObject json) {
            return () -> true;
        }

    }

}
