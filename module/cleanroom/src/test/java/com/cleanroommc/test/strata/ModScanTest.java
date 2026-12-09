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
import com.cleanroommc.cleanroom.boot.bedrock.DeclaredPrimer;
import com.cleanroommc.cleanroom.boot.bedrock.Facets;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Dependency;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.EnabledSide;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Entrypoints;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Network;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Order;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Person;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Presence;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Relation;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Tamper;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptors;
import com.cleanroommc.cleanroom.boot.bedrock.ScanReport;
import com.cleanroommc.cleanroom.boot.bedrock.SourceIndex;
import com.cleanroommc.cleanroom.boot.bedrock.SourceScan;
import com.cleanroommc.cleanroom.boot.scala.provider.ScalaProvider;
import com.cleanroommc.cleanroom.cache.Instance;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.cleanroommc.test.TestZips.zip;
import static com.cleanroommc.test.strata.BedrockTest.launch;
import static com.cleanroommc.test.strata.BedrockTest.scan;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@code mod.json}, {@code stratum.json} and entrypoints, as the scan reads them.
 */
public class ModScanTest {

    private static final String CACHE = "cleanroom.bedrock.cache";
    private static final String MINIMAL = "{\"id\": \"example\", \"version\": \"1.2.0\"}";

    @TempDir Path dir;

    private static byte[] type(String name, int flags, String superName, String... interfaces) {
        return ClassFile.of()
                .build(ClassDesc.ofInternalName(name),
                        builder -> builder
                                .withFlags(flags)
                                .withSuperclass(ClassDesc.ofInternalName(superName))
                                .withInterfaceSymbols(List.of(interfaces)
                                                .stream()
                                                .map(ClassDesc::ofInternalName)
                                                .toList()));
    }

    private static byte[] entrypoint(String name, String... interfaces) {
        return type(name, ClassFile.ACC_PUBLIC, "java/lang/Object", interfaces);
    }

    @BeforeEach
    @AfterEach
    void noCache() {
        System.setProperty(CACHE, "false");
    }

    @Test
    void modJsonDeclaresACleanroomMod() throws IOException {
        String json = """
                      {
                        "schema": 1,
                        "id": "example",
                        "version": "1.2.0",
                        "name": "Example Mod",
                        "summary": "Adds gears.",
                        "license": "MIT",
                        "authors": ["Rongmario", { "name": "Someone", "role": "Artist" }],
                        "links": { "homepage": "https://example.com" },
                        "art": { "icon": "assets/example/icon.png", "screenshots": ["a.png"] },
                        "kind": "library",
                        "requires": { "jei": "[4.16,)" },
                        "optional": { "crafttweaker": "*" },
                        "conflicts": { "optifine": { "reason": "Replaces the renderer.", "side": "client" } },
                        "before": ["somemod"],
                        "provides": ["example_api"],
                        "network": "optional",
                        "compatibleSince": { "network": "1.2.0", "saves": "1.0.0" },
                        "mixins": ["mixins.example.json"],
                        "accessTransformers": ["example_at.cfg"],
                        "instance": ["config/example", "example.json"],
                        "custom": { "other:shelf": "tech" }
                      }
                      """;
        mod("mod.jar", Map.of("mod.json", json.getBytes(UTF_8), "mcmod.info",
                        "[{\"modid\": \"ignored\"}]".getBytes(UTF_8), "META-INF/example_at.cfg",
                        "public net.minecraft.A\n".getBytes(UTF_8), "data/example/recipes/a.json", new byte[0],
                        "com/example/ExampleMod.class", entrypoint("com/example/ExampleMod", ModDescriptors.MOD),
                        "com/example/Base.class", type("com/example/Base",
                                ClassFile.ACC_PUBLIC | ClassFile.ACC_ABSTRACT, "java/lang/Object",
                                ModDescriptors.CLIENT_MOD),
                        "com/example/ExampleClient.class", type("com/example/ExampleClient", ClassFile.ACC_PUBLIC,
                                "com/example/Base")));
        mod("jei.jar", Map.of("mcmod.info", "[{\"modid\": \"jei\", \"version\": \"4.16.1\"}]".getBytes(UTF_8)));

        SourceScan scan = scan(Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide), "mod.jar");
        ModDescriptor mod = scan.facet(Facets.MOD);

        assertThat(mod).isNotNull();
        assertThat(mod.stratum()).isFalse();
        assertThat(mod.name()).isEqualTo("Example Mod");
        assertThat(mod.java()).isEqualTo(ModDescriptor.DEFAULT_JAVA_VERSION);
        assertThat(mod.about().authors()).containsExactly(new Person("Rongmario", null, null), new Person("Someone",
                        "Artist", null));
        assertThat(mod.kind()).isEqualTo(ModDescriptor.Kind.LIBRARY);
        assertThat(mod.relations().dependencies()).containsExactly(new Dependency(Relation.REQUIRES, "jei", "[4.16,)",
                        null, null, EnabledSide.BOTH, Order.AFTER),
                new Dependency(Relation.OPTIONAL, "crafttweaker", "*", null, null, EnabledSide.BOTH, Order.AFTER),
                new Dependency(Relation.CONFLICTS, "optifine", "*", "Replaces the renderer.", null, EnabledSide.CLIENT,
                        Order.NONE));
        assertThat(mod.compatibility().network()).isEqualTo(new Network(Presence.OPTIONAL, Presence.OPTIONAL));
        assertThat(mod.compatibility().networkSince()).isEqualTo("1.2.0");
        assertThat(mod.compatibility().savesSince()).isEqualTo("1.0.0");
        assertThat(mod.custom().get("other:shelf").getAsString()).isEqualTo("tech");
        assertThat(mod.code().entrypoints()).isEqualTo(new Entrypoints("com/example/ExampleMod",
                "com/example/ExampleClient", null, null));
        assertThat(mod.instance()).containsExactly("config/example", "example.json");
        assertThat(mod.tamper()).isEqualTo(Tamper.NONE);
        assertThat(Facets.MOD.marshal().fromBytes(Facets.MOD.marshal().toBytes(mod))).isEqualTo(mod);

        assertThat(scan.facet(Facets.FORGE_MOD)).isNull();
        assertThat(scan.facet(Facets.PRE_BEDROCK_MOD)).isNull();
        assertThat(scan.cleanroomMod()).isTrue();
        assertThat(scan.mods()).extracting(Facets.ModInfo::id).containsExactly("example");
        assertThat(scan.facet(Facets.MIXIN_CONTAINER)).isEqualTo(new Facets.MixinContainer(
                List.of("mixins.example.json"), null));
        assertThat(scan.facet(Facets.ACCESS_TRANSFORMERS)).containsExactly(Map.entry("META-INF/example_at.cfg",
                "public net.minecraft.A\n"));
        assertThat(scan.facet(Facets.STRATA_PACK)).isTrue();
    }

    @Test
    void instancePathsAreTheModsInput() throws IOException {
        mod("mod.jar", Map.of("mod.json",
                        "{\"id\": \"example\", \"version\": \"1\", \"instance\": [\"settings\"]}".getBytes(UTF_8)));
        Files.createDirectories(dir.resolve("settings"));
        Files.writeString(dir.resolve("settings/a.cfg"), "a=1");
        Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide);
        String before = Instance.current().digest("example");
        String unrelated = Instance.current().digest("other");

        Files.writeString(dir.resolve("settings/a.cfg"), "a=22");
        Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide);

        assertThat(Instance.current().digest("example")).isNotEqualTo(before);
        assertThat(Instance.current().digest("other")).isEqualTo(unrelated);
    }

    @Test
    void stratumJsonDeclaresAStratum() throws IOException {
        mod("pack.jar", Map.of("stratum.json", "{\"id\": \"pack\", \"version\": \"1\"}".getBytes(UTF_8),
                        "data/pack/recipes/a.json", new byte[0]));

        SourceScan scan = scan(Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide), "pack.jar");

        assertThat(scan.facet(Facets.MOD).stratum()).isTrue();
        assertThat(scan.facet(Facets.MOD).name()).isEqualTo("pack");
        assertThat(scan.cleanroomMod()).isFalse();
        assertThat(scan.facet(Facets.STRATA_PACK)).isTrue();
        assertThat(scan.mods()).extracting(Facets.ModInfo::id).containsExactly("pack");
    }

    @Test
    void mistakesInTheFileAreReportedTogetherWithTheirPaths() throws IOException {
        mod("mod.jar", Map.of("mod.json",
                        """
                        { "id": "Bad Id", "version": "${version}", "requires": { "jei": "4.16" }, "side": "left",
                          "authors": [{ "role": "Artist" }], "custom": { "shelf": 1 }, "network": 3,
                          "after": ["*"], "optional": { "*": "*" }, "instance": ["../outside"] }
                        """.getBytes(UTF_8)));

        assertThat(String.join("\n", problems())).contains("$.id 'Bad Id'", "$.version '${version}'",
                "$.requires.jei '4.16'", "$.side 'left'", "$.authors[0].name is required",
                "$.custom.shelf must be namespaced", "$.network must be a string", "$.after can't hold '*'",
                "$.optional can't hold '*'", "$.instance '../outside' must be a path inside the game directory",
                "mod.jar");
    }

    @Test
    void aStratumRefusesCodeAndModOnlyMembers() throws IOException {
        mod("pack.jar", Map.of("stratum.json",
                        "{\"id\": \"pack\", \"version\": \"1\", \"mixins\": [], \"java\": 25}".getBytes(UTF_8),
                        "com/example/A.class", entrypoint("com/example/A")));
        mod("both.jar", Map.of("mod.json", MINIMAL.getBytes(UTF_8), "stratum.json", MINIMAL.getBytes(UTF_8)));

        assertThat(String.join("\n", problems())).contains("$.mixins is not allowed in a stratum",
                "$.java is not allowed in a stratum", "is a stratum, which holds only data and assets",
                "holds both mod.json and stratum.json");
    }

    @Test
    void primersOrderByStageAtFreeze() throws IOException {
        primer("alpha", "{\"after\": [\"beta\", \"absent\"]}");
        primer("beta", "{}");
        primer("gamma", "{\"stage\": \"late\"}");
        primer("delta", "{\"coremods\": {\"after\": [\"com.example.LoadingPlugin\"]}}");

        SourceIndex index = Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide);

        assertThat(index.primers())
                .extracting(stage -> stage.stream().map(DeclaredPrimer::id).toList())
                .containsExactly(List.of("beta", "alpha"), List.of("delta"), List.of("gamma"));
        assertThat(index.primers().get(1).getFirst())
                .extracting(DeclaredPrimer::className, primer -> primer.order().coremodsAfter())
                .containsExactly("com/delta/Primer", List.of("com.example.LoadingPlugin"));
    }

    @Test
    void sideDropsAModOnTheOtherSideAndDuplicateIdsCountDescriptors() throws IOException {
        mod("client.jar", Map.of("mod.json",
                        "{\"id\": \"example\", \"version\": \"1\", \"side\": \"client\"}".getBytes(UTF_8)));
        mod("server.jar", Map.of("mod.json",
                        "{\"id\": \"example\", \"version\": \"1\", \"side\": \"server\"}".getBytes(UTF_8)));

        assertThat(Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide).sources())
                .extracting(scan -> scan.source().path().getFileName().toString())
                .contains("client.jar")
                .doesNotContain("server.jar");

        mod("forge.jar", Map.of("mcmod.info", "[{\"modid\": \"example\", \"version\": \"1\"}]".getBytes(UTF_8)));

        assertThat(String.join("\n", problems())).contains("Mod 'example' is in more than one jar");
    }

    @Test
    void checkForTamperComparesTheBuildsDigest() throws IOException {
        Map<String, byte[]> entries = new HashMap<>(Map.of("mod.json",
                "{\"id\": \"example\", \"version\": \"1\", \"checkForTamper\": true}".getBytes(UTF_8),
                "assets/example/a.txt", "a".getBytes(UTF_8)));
        mod("mod.jar", entries);
        assertThat(scan(Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide),
                        "mod.jar").tamper(false)).isEqualTo(Tamper.MODIFIED);

        entries.put(ModDescriptor.DIGEST_FILE, ModDescriptors.digest(dir.resolve("mods/mod.jar")).getBytes(UTF_8));
        mod("mod.jar", entries);
        assertThat(scan(Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide),
                        "mod.jar").tamper(false)).isEqualTo(Tamper.NONE);

        entries.put("assets/example/a.txt", "b".getBytes(UTF_8));
        mod("mod.jar", entries);
        SourceScan modified = scan(Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide), "mod.jar");
        assertThat(modified.tamper(false)).isEqualTo(Tamper.MODIFIED);
        assertThat(modified.tamper(true)).isEqualTo(Tamper.NONE);

        // A digest this build can't compute says nothing about the jar
        entries.put(ModDescriptor.DIGEST_FILE, "v2:00".getBytes(UTF_8));
        mod("mod.jar", entries);
        assertThat(scan(Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide),
                        "mod.jar").tamper(false)).isEqualTo(Tamper.NONE);
    }

    private void primer(String id, String order) throws IOException {
        mod(id + ".jar", Map.of("mod.json",
                        ("{\"id\": \"" + id + "\", \"version\": \"1\", \"primer\": " + order + "}").getBytes(UTF_8),
                        "com/" + id + "/Primer.class", entrypoint("com/" + id + "/Primer", ModDescriptors.PRIMER)));
    }

    private void mod(String jar, Map<String, byte[]> entries) throws IOException {
        Files.createDirectories(dir.resolve("mods"));
        Files.write(dir.resolve("mods/" + jar), zip(entries));
    }

    private List<String> problems() {
        List<String> out = new ArrayList<>();
        assertThatThrownBy(() -> Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide)).isInstanceOfSatisfying(
                ScanReport.class, report -> out.addAll(report.problems()));
        return out;
    }

}
