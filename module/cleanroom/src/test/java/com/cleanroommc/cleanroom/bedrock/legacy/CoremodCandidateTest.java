/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.bedrock.legacy;

import com.cleanroommc.cleanroom.boot.bedrock.Facets;
import com.cleanroommc.cleanroom.boot.bedrock.ManifestKeys;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptors;
import com.cleanroommc.cleanroom.boot.bedrock.Source;
import com.cleanroommc.cleanroom.boot.bedrock.SourceScan;
import com.cleanroommc.cleanroom.boot.bedrock.SourceScans;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

class CoremodCandidateTest {

    private static final String PLUGIN = "mod.Plugin";

    private static CoremodCandidate descriptorPlan(Map<String, String> manifest) {
        List<String> problems = new ArrayList<>();
        ModDescriptor mod = ModDescriptors.parse("{ \"id\": \"examplemod\", \"version\": \"1.0.0\" }".getBytes(UTF_8),
                ModDescriptor.MOD_FILE, "test", problems);
        assertThat(problems).isEmpty();
        SourceScan scan = SourceScans.of(new Source(Path.of("mod.jar"), Source.Origin.MOD), manifest, Map.of(Facets.MOD,
                        mod));
        return CoremodCandidate.of(scan);
    }

    private static CoremodCandidate plan(Map<String, String> manifest) {
        SourceScan scan = SourceScans.of(new Source(Path.of("mod.jar"), Source.Origin.MOD), manifest);
        return CoremodCandidate.of(scan);
    }

    @Test
    void pluginLoadsAloneOrWithTheMixinTweaker() {
        assertThat(plan(Map.of("FMLCorePlugin", PLUGIN))).isEqualTo(new CoremodCandidate(PLUGIN, null, 0, false));
        assertThat(plan(Map.of("TweakClass", ManifestKeys.MIXIN_TWEAKER, "FMLCorePlugin", PLUGIN))).isEqualTo(
                new CoremodCandidate(PLUGIN, ManifestKeys.MIXIN_TWEAKER, 0, false));
    }

    @Test
    void otherTweakersCascadeWithTheirOrderAndSkipThePlugin() {
        assertThat(plan(Map.of("TweakClass", "mod.Tweaker", "TweakOrder", " 5 ", "FMLCorePlugin", PLUGIN))).isEqualTo(
                new CoremodCandidate(null, "mod.Tweaker", 5, false));
        assertThat(plan(Map.of("TweakClass", "mod.Tweaker", "TweakOrder", "soon")).tweakOrder()).isZero();
    }

    @Test
    void tweakersCascadeWhateverTheModTypeAndPluginsNeedForge() {
        assertThat(plan(Map.of("ModType", "LiteLoader", "FMLCorePlugin", PLUGIN))).isEqualTo(new CoremodCandidate(null,
                null, 0, false));
        assertThat(plan(Map.of("ModType", "LiteLoader", "TweakClass", "mod.Tweaker"))).isEqualTo(new CoremodCandidate(
                null, "mod.Tweaker", 0, false));
        assertThat(plan(Map.of("ModType", "LiteLoader, FML", "FMLCorePlugin", PLUGIN)).plugin()).isEqualTo(PLUGIN);
    }

    @Test
    void modDescriptorsPluginsAndTweakersAreIgnoredWhateverTheModType() {
        CoremodCandidate ignored = new CoremodCandidate(null, null, 0, false);
        assertThat(descriptorPlan(Map.of("FMLCorePlugin", PLUGIN))).isEqualTo(ignored);
        assertThat(descriptorPlan(Map.of("ModType", "FML", "FMLCorePlugin", PLUGIN))).isEqualTo(ignored);
        assertThat(descriptorPlan(Map.of("TweakClass", ManifestKeys.MIXIN_TWEAKER))).isEqualTo(ignored);
    }

    @Test
    void skipsDirectoriesNonModDepsLibrariesAndSkippedSourcesBeforeTheManifest(@TempDir Path dir) {
        Source parent = new Source(dir.resolve("parent.jar"), Source.Origin.MOD);
        Source library = new Source(dir.resolve("library.jar"), Source.Origin.NESTED, parent, null);
        Source directory = new Source(dir, Source.Origin.GAME);
        Source skipped = new Source(dir.resolve("skipped.jar"), Source.Origin.MOD);

        Obj2ObjMap<Source, CoremodCandidate> plans = CoremodCandidate.decide(List.of(SourceScans.of(parent, Map.of(
                                        "NonModDeps", "true")),
                        SourceScans.of(library, Map.of("FMLCorePlugin", PLUGIN, "FMLCorePluginContainsFMLMod", "true")),
                        SourceScans.of(directory, Map.of("FMLCorePlugin", PLUGIN)), SourceScans.of(skipped, Map.of(
                                        "FMLCorePlugin", PLUGIN))),
                skipped::equals);

        assertThat(plans.get(parent)).isEqualTo(new CoremodCandidate(null, null, 0, false));
        assertThat(plans.get(library)).isEqualTo(new CoremodCandidate(null, null, 0, true));
        assertThat(plans.get(directory)).isEqualTo(new CoremodCandidate(null, null, 0, true));
        assertThat(plans.get(skipped)).isEqualTo(new CoremodCandidate(null, null, 0, true));
    }

}
