/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.test.strata;

import com.cleanroommc.cleanroom.boot.bedrock.Bedrock;
import com.cleanroommc.cleanroom.boot.bedrock.DeclaredMods;
import com.cleanroommc.cleanroom.boot.bedrock.Facets;
import com.cleanroommc.cleanroom.boot.bedrock.ManifestKeys;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Dependency;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.EnabledSide;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Order;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Relation;
import com.cleanroommc.cleanroom.boot.bedrock.ScanReport;
import com.cleanroommc.cleanroom.boot.bedrock.Source;
import com.cleanroommc.cleanroom.boot.bedrock.SourceIndex;
import com.cleanroommc.cleanroom.boot.bedrock.SourceScans;
import com.cleanroommc.cleanroom.boot.scala.provider.ScalaProvider;
import com.cleanroommc.cleanroom.common.ConfigAnytimeContainer;
import com.cleanroommc.cleanroom.language.scala.ScalaContainer;
import com.cleanroommc.kirino.mod.KirinoECSModContainer;
import com.cleanroommc.kirino.mod.KirinoEngineModContainer;
import com.cleanroommc.kirino.mod.KirinoGLModContainer;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import net.minecraftforge.common.ForgeVersion;
import net.minecraftforge.fml.common.FMLContainer;
import net.minecraftforge.fml.common.ModContainer;

import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.Annotation;
import java.lang.classfile.AnnotationElement;
import java.lang.classfile.ClassFile;
import java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute;
import java.lang.constant.ClassDesc;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static com.cleanroommc.test.TestZips.zip;
import static com.cleanroommc.test.strata.BedrockTest.launch;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

/**
 * The declared mod list {@link SourceIndex#mods()} builds at freeze.
 */
public class DeclaredModsTest {

    private static final String CACHE = "cleanroom.bedrock.cache";

    @TempDir Path dir;

    private static byte[] forgeMod(String id, String version, String dependencies, AnnotationElement... extra) {
        List<AnnotationElement> elements = new ArrayList<>(List.of(AnnotationElement.ofString("modid", id),
                AnnotationElement.ofString("name", id), AnnotationElement.ofString("version", version),
                AnnotationElement.ofString("dependencies", dependencies)));
        elements.addAll(List.of(extra));
        return ClassFile.of()
                .build(ClassDesc.ofInternalName("com/example/" + id + "/Mod"),
                        builder -> builder
                                .withFlags(ClassFile.ACC_PUBLIC)
                                .with(RuntimeVisibleAnnotationsAttribute.of(Annotation.of(
                                        ClassDesc.ofDescriptor("Lnet/minecraftforge/fml/common/Mod;"), elements))));
    }

    private static boolean hides(Map<String, String> manifest) {
        return DeclaredMods.hides(SourceScans.of(new Source(Path.of("mod.jar"), Source.Origin.MOD), manifest), false);
    }

    @BeforeEach
    @AfterEach
    void reset() {
        System.setProperty(CACHE, "false");
    }

    @Test
    void forgeRulesBecomeDependencies() throws IOException {
        forge("a", "1.0", "required-after:b@[2.0,);client-after:c;before:*;bogus");
        forge("b", "2.1", "");

        ModDescriptor a = mods().get("a");

        assertThat(a).isNotNull();
        assertThat(a.relations().dependencies()).containsExactly(new Dependency(Relation.REQUIRES, "b", "[2.0,)", null,
                        null, EnabledSide.BOTH, Order.AFTER),
                new Dependency(Relation.OPTIONAL, "c", "*", null, null, EnabledSide.CLIENT, Order.AFTER));
        assertThat(a.relations().before()).isEmpty();
    }

    @Test
    void mcmodInfoRulesCountWhenForgeReadsThem() throws IOException {
        mod("info.jar", Map.of("mcmod.info",
                        """
                        [{"modid": "info", "name": "Info", "version": "3", "useDependencyInformation": true,
                          "requiredMods": ["b"], "dependencies": ["b"], "dependants": ["c"]}]
                        """.getBytes(UTF_8)));

        ModDescriptor info = mods().get("info");

        assertThat(info).isNotNull();
        assertThat(info.relations().dependencies())
                .extracting(Dependency::relation, Dependency::id, Dependency::order)
                .containsExactly(tuple(Relation.REQUIRES, "b", Order.NONE), tuple(Relation.OPTIONAL, "b", Order.AFTER),
                        tuple(Relation.OPTIONAL, "c", Order.BEFORE));
    }

    @Test
    void anMcmodInfoReadsLikeForgeReadsItAndNeverCostsTheJar() throws IOException {
        mod("lenient.jar", Map.of("mcmod.info",
                        "[ // written by hand\n{modid: 'lenient', \"version\": \"3\"},]".getBytes(UTF_8)));
        mod("odd.jar", Map.of("mcmod.info", "{\"modList\": {\"modid\": \"odd\"}}".getBytes(UTF_8)));

        SourceIndex index = Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide);

        assertThat(index.mods().get("lenient")).isNotNull().extracting(ModDescriptor::version).isEqualTo("3");
        assertThat(index.source(dir.resolve("mods/odd.jar"))).isNotNull();
    }

    @Test
    void wildcardRulesAreIgnoredAndNamedRulesBesideThemStillOrder() throws IOException {
        forge("a", "1", "after:*;after:b");
        forge("b", "1", "before:*");
        forge("c", "1", "before:a;after:*");
        forge("d", "1", "required-after:*;after:c");

        DeclaredMods mods = mods();

        assertThat(mods.all())
                .extracting(ModDescriptor::id)
                .containsSubsequence("b", "a")
                .containsSubsequence("c", "a")
                .containsSubsequence("c", "d");
        assertThat(mods.get("d").relations().dependencies()).extracting(Dependency::id).containsExactly("c");
    }

    @Test
    void otherSideOnlyForgeModsAreNotDeclared() throws IOException {
        mod("client.jar", Map.of("com/example/client/Mod.class", forgeMod("client", "1.0", "",
                                AnnotationElement.ofBoolean("clientSideOnly", true))));
        mod("server.jar", Map.of("com/example/server/Mod.class", forgeMod("server", "1.0", "",
                                AnnotationElement.ofBoolean("serverSideOnly", true))));

        DeclaredMods mods = mods();

        assertThat(mods.get("client")).isNotNull().extracting(ModDescriptor::side).isEqualTo(EnabledSide.CLIENT);
        assertThat(mods.get("server")).isNull();
    }

    @Test
    void apiIdsAreDeclaredAndNeverLoaded() throws IOException {
        byte[] api = ClassFile.of()
                .build(ClassDesc.ofInternalName("com/example/api/package-info"),
                        builder -> builder
                                .withFlags(ClassFile.ACC_INTERFACE | ClassFile.ACC_ABSTRACT | ClassFile.ACC_SYNTHETIC)
                                .with(RuntimeVisibleAnnotationsAttribute.of(Annotation.of(
                                        ClassDesc.ofDescriptor("Lnet/minecraftforge/fml/common/API;"),
                                        AnnotationElement.ofString("owner", "a"), AnnotationElement.ofString("provides",
                                                "a_api"),
                                        AnnotationElement.ofString("apiVersion", "1.0")))));
        forge("a", "1.0", "");
        mod("api.jar", Map.of("com/example/api/package-info.class", api));

        SourceIndex index = Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide);
        DeclaredMods mods = index.mods();

        assertThat(mods.api("a_api")).isNotNull().satisfies(descriptor -> {
            assertThat(descriptor.kind()).isEqualTo(ModDescriptor.Kind.API);
            assertThat(descriptor.version()).isEqualTo("1.0");
            assertThat(descriptor.relations().dependencies()).extracting(Dependency::id).containsExactly("a");
        });
        assertThat(mods.isLoaded("a_api")).isFalse();
        assertThat(mods.get("a_api")).isNull();
        assertThat(mods.all()).extracting(ModDescriptor::id).doesNotContain("a_api");
        assertThat(mods.of(Objects.requireNonNull(index.source(dir.resolve("mods/api.jar"))).source())).isEmpty();
    }

    @Test
    void jarsWithASkippedPluginDeclareNothing() throws IOException {
        mod("jeid.jar", Map.of("com/example/jeid/Mod.class", forgeMod("jeid", "1.0", ""), "META-INF/MANIFEST.MF",
                        """
                        Manifest-Version: 1.0
                        FMLCorePlugin: org.dimdev.jeid.JEIDLoadingPlugin
                        FMLCorePluginContainsFMLMod: true
                        """.getBytes(UTF_8)));

        SourceIndex index = Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide);

        assertThat(index.mods().get("jeid")).isNull();
        assertThat(index.mods()
                        .skipped(Objects.requireNonNull(index.source(dir.resolve("mods/jeid.jar"))).source())).isTrue();
    }

    @Test
    void cleanroomFailuresAreProblems() throws IOException {
        mod("mod.jar", Map.of("mod.json",
                        """
                        {"id": "example", "version": "1.0", "requires": {"missing": "*"},
                         "provides": ["original"], "conflicts": {"b": "[1,2)", "original": "*"}}
                        """.getBytes(UTF_8)));
        forge("b", "1.5", "");

        List<String> problems = new ArrayList<>();
        assertThatThrownBy(() -> Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide)).isInstanceOfSatisfying(
                ScanReport.class, report -> problems.addAll(report.problems()));

        assertThat(problems).hasSize(2);
        assertThat(problems.get(0)).contains("needs missing", "which is missing");
        assertThat(problems.get(1)).contains("conflicts with b 1.5");
    }

    @Test
    void forgeHidesTweakerAndCoremodJarsAsCoreModManagerDoes() {
        assertThat(hides(Map.of())).isFalse();
        assertThat(hides(Map.of("TweakClass", "mod.Tweaker"))).isTrue();
        assertThat(hides(Map.of("TweakClass", "mod.Tweaker", "FMLCorePluginContainsFMLMod", "true"))).isTrue();
        assertThat(hides(Map.of("TweakClass", ManifestKeys.MIXIN_TWEAKER))).isTrue();
        assertThat(hides(Map.of("TweakClass", ManifestKeys.MIXIN_TWEAKER, "ForceLoadAsMod", "true"))).isFalse();
        assertThat(hides(Map.of("TweakClass", "mod.Tweaker", "ForceLoadAsMod", "true"))).isTrue();
        assertThat(hides(Map.of("TweakClass", "mod.Tweaker", "ForceLoadAsMod", "true", "MixinConfigs",
                "mod.json"))).isFalse();
        assertThat(hides(Map.of("ModType", "LiteLoader"))).isTrue();
        assertThat(hides(Map.of("ModType", "LiteLoader,FML"))).isFalse();
        assertThat(hides(Map.of("FMLCorePlugin", "mod.Plugin"))).isTrue();
        assertThat(hides(Map.of("FMLCorePlugin", "mod.Plugin", "FMLCorePluginContainsFMLMod", ""))).isFalse();
        assertThat(DeclaredMods.hides(SourceScans.of(new Source(Path.of("library.jar"), Source.Origin.NESTED),
                        Map.of()),
                true)).isTrue();
        assertThat(DeclaredMods.hides(SourceScans.of(new Source(Path.of("mod.jar"), Source.Origin.MOD), Map.of(
                                "ModType", "CRL", "TweakClass", "mod.Tweaker"),
                        Map.of(Facets.PRE_BEDROCK_MOD, true)),
                false)).isFalse();
    }

    @Test
    void builtInTableMatchesTheCode() throws IOException {
        Map<String, String> versions = new HashMap<>();
        try (InputStream in = Objects.requireNonNull(
                DeclaredModsTest.class.getResourceAsStream("/META-INF/cleanroom/builtin-mods.json"))) {
            for (JsonElement mod : JsonParser.parseString(new String(in.readAllBytes(), UTF_8)).getAsJsonArray()) {
                versions.put(mod.getAsJsonObject().get("id").getAsString(),
                        mod.getAsJsonObject().get("version").getAsString());
            }
        }

        assertThat(versions)
                .containsEntry("minecraft", ForgeVersion.mcVersion)
                .containsEntry("mcp", ForgeVersion.mcpVersion)
                .containsEntry("forge", ForgeVersion.getVersion());
        // The build writes the versions of Cleanroom and CleanMix into the table, and their containers read them there
        assertThat(versions)
                .allSatisfy((id, version) -> assertThat(version).as(id).isNotBlank().doesNotContain("@{"))
                .containsKeys("cleanroom", "cleanmix");
        List<ModContainer> containers = List.of(new ConfigAnytimeContainer(), new ScalaContainer(),
                new KirinoEngineModContainer(), new KirinoECSModContainer(), new KirinoGLModContainer(),
                new FMLContainer());
        assertThat(containers).allSatisfy(container -> assertThat(versions).containsEntry(container.getModId(),
                container.getVersion()));
    }

    private DeclaredMods mods() {
        return Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide).mods();
    }

    private void forge(String id, String version, String dependencies) throws IOException {
        mod(id + ".jar", Map.of("com/example/" + id + "/Mod.class", forgeMod(id, version, dependencies)));
    }

    private void mod(String jar, Map<String, byte[]> entries) throws IOException {
        Files.createDirectories(dir.resolve("mods"));
        Files.write(dir.resolve("mods/" + jar), zip(entries));
    }

}
