/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.label;

import com.cleanroommc.cleanroom.strata.StrataFixture;
import com.cleanroommc.cleanroom.strata.StrataPipeline;
import com.cleanroommc.cleanroom.strata.StrataRegistry;
import com.cleanroommc.cleanroom.strata.event.StrataSetupEvent;
import com.cleanroommc.cleanroom.strata.merge.Deposit;
import com.cleanroommc.cleanroom.strata.source.Stratum;
import com.cleanroommc.cleanroom.util.Identifier;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.FutureTask;

import static org.assertj.core.api.Assertions.assertThat;

class LabelableContractTest {

    private static final Stratum CODE = Stratum.code("code", false);
    private static final Stratum PACK = Stratum.code("pack", false);
    private static final Labelable<String> WORDS = Labelable.of("test:word", String.class, name -> name, s -> s)
            .sort(Comparator.naturalOrder())
            .build();

    @Test
    void editorPreservesRemoveAfterLabelOrdering() {
        Label<String> target = WORDS.label("order:target");
        StrataRegistry registry = new StrataRegistry().open();
        StrataSetupEvent event = new StrataSetupEvent(registry);
        event.register(WORDS);
        event.labels(WORDS).contribute(editor -> {
            editor.label(target).add("first");
            editor.remove(target);
        });
        registry.freeze();
        List<Deposit<LabelEntry<String>>> deposits = new StrataPipeline(registry, _ -> { })
                .preparation(Runnable::run)
                .entries(WORDS.vein());
        assertThat(StrataFixture.bake(WORDS.vein(), deposits).isDefined(target)).isFalse();
    }

    /**
     * A recursive walk overflows this stack before 2500 levels.
     */
    @Test
    void deepLabelChainsNeedNoDeepStack() throws Exception {
        int depth = 10_000;
        List<Deposit<LabelEntry<String>>> deposits = new ArrayList<>(depth);
        for (int i = depth - 1; i > 0; i--) {
            deposits.add(new Deposit<>(new Identifier("deep", "l" + i), CODE,
                    LabelEntry.builder(WORDS).include(WORDS.label("deep:l" + (i - 1))).build()));
        }
        deposits.add(new Deposit<>(new Identifier("deep", "l0"), CODE, LabelEntry.builder(WORDS).add("v0").build()));
        FutureTask<LabelIndex<String>> bake = new FutureTask<>(() -> StrataFixture.bake(WORDS.vein(), deposits));
        new Thread(null, bake, "small stack", 256 * 1024).start();
        assertThat(bake.get().has(WORDS.label("deep:l" + (depth - 1)), "v0")).isTrue();
    }

    @Test
    void cyclesAndMissingLabelsAreProblemsButEmptyPatternsAreNot() {
        Label<String> cycA = WORDS.label("cyc:a");
        Label<String> cycB = WORDS.label("cyc:b");
        LabelIndex<String> index = StrataFixture.bake(WORDS.vein(), List.of(new Deposit<>(cycA.id(), CODE,
                                LabelEntry.builder(WORDS).include(cycB).build()),
                        new Deposit<>(cycB.id(), CODE, LabelEntry.builder(WORDS).include(cycA).build()), new Deposit<>(
                                new Identifier("missing", "ref"), CODE,
                                LabelEntry.builder(WORDS).include(WORDS.label("missing:target")).build()),
                        new Deposit<>(new Identifier("empty", "sel"), CODE,
                                LabelEntry.builder(WORDS).includeMatching("empty:nope/*").build())));
        assertThat(index.problems())
                .hasSize(2)
                .anySatisfy(problem -> assertThat(problem).contains("cycle", "#cyc:a", "#cyc:b"))
                .anySatisfy(problem -> assertThat(problem).contains("#missing:ref", "#missing:target"));
    }

    @Test
    void aHigherLayerRetainsAndRemovesFromALowerOne() {
        Label<String> base = WORDS.label("layer:base");
        Label<String> keep = WORDS.label("layer:keep");
        LabelIndex<String> index = StrataFixture.bake(WORDS.vein(), List.of(new Deposit<>(base.id(), CODE,
                                LabelEntry.builder(WORDS).add("a", "b", "c").build()),
                        new Deposit<>(keep.id(), CODE, LabelEntry.builder(WORDS).add("b", "c").build()), new Deposit<>(
                                base.id(), PACK, LabelEntry.builder(WORDS).retain(keep).remove("c").build())));
        assertThat(index.values(base)).containsExactly("b");
        assertThat(index.trimmed(base)).isEmpty();
    }

}
