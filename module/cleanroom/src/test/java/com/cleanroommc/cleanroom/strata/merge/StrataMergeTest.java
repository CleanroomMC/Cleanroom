/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata.merge;

import com.cleanroommc.cleanroom.strata.source.Stratum;
import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.cleanroom.util.Namespaced;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import net.minecraft.util.ResourceLocation;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class StrataMergeTest {

    private static final ResourceLocation A = new ResourceLocation("test:a");
    private static final ResourceLocation B = new ResourceLocation("test:b");
    private static final Stratum LOW = mod("low", 0);
    private static final Stratum MID = mod("mid", 1);
    private static final Stratum HIGH = mod("high", 2);

    private static Stratum mod(String id, int index) {
        return Stratum.mod(id, Set.of(id), null, false, Set.of());
    }

    private static <E> Deposit<E> entry(Namespaced id, Stratum source, E value) {
        return new Deposit<>(id, source, value);
    }

    /**
     * Written {@code [=] [+value | -value]...}, where {@code =} replaces what is below.
     */
    private static Deposit<Values> values(Stratum source, String text) {
        List<String> parts = List.of(text.split(" "));
        return entry(A, source, new Values(parts.contains("="), pick(parts, '+'), pick(parts, '-')));
    }

    private static List<String> pick(List<String> parts, char sign) {
        return parts.stream().filter(part -> part.charAt(0) == sign).map(part -> part.substring(1)).toList();
    }

    @Test
    void theTopLayerWinsAndRemembersWhatItHides() {
        Overrides<String> merged = StrataMerge.overriding("cat", List.of(entry(A, LOW, "low"), entry(B, LOW, "b"),
                        Deposit.removal(Identifier.parse("test:absent"), LOW), entry(A, MID, "mid"), entry(A, HIGH,
                                "high")));
        assertThat(merged.byId().keySet()).containsExactly(A, B);
        assertThat(merged.get(A).value()).isEqualTo("high");
        assertThat(merged.get(A).source()).isSameAs(HIGH);
        assertThat(merged.get(A).overridden()).containsExactly(LOW, MID);
    }

    @Test
    void aRemovalDropsEverythingBelowIt() {
        List<Deposit<String>> removed = List.of(entry(A, LOW, "low"), Deposit.removal(A, MID));
        assertThat(StrataMerge.overriding("cat", removed).byId()).isEmpty();

        List<Deposit<String>> again = List.of(removed.get(0), removed.get(1), entry(A, HIGH, "high"));
        assertThat(StrataMerge.overriding("cat", again).get(A).overridden()).isEmpty();
        assertThat(StrataMerge.candidates("cat", again).get(A)).extracting(Deposit::source).containsExactly(HIGH);
    }

    @Test
    void aCandidateThatFailsToBakeGivesWayToTheOneBelow() {
        List<String> problems = new ArrayList<>();
        Overrides<Integer> merged = StrataMerge.overriding("cat", StrataMerge.candidates("cat", List.of(entry(A, LOW,
                                        "1"),
                                entry(A, MID, "2"), entry(A, HIGH, "bad"), entry(B, LOW, "bad"))),
                entry -> Integer.valueOf(entry.value()), problems);
        assertThat(merged.byId()).containsOnlyKeys(A);
        assertThat(merged.get(A).value()).isEqualTo(2);
        assertThat(merged.get(A).overridden()).containsExactly(LOW);
        assertThat(problems).hasSize(2);
    }

    @ParameterizedTest
    @CsvSource(nullValues = "removal", emptyValue = "",
            value = {
                    // `low`, `mid`, `high`, `values`, `exclusions`
                    "+x +y,   +y +z,    +w,      x y z w, ''",
                    "+x,      = +y,     +z,      y z,     ''", "+x,      removal,  +z,      z,       ''",
                    "+x +y,   -x +z,    +w,      y z w,   x", "+x,      -x -w,    +x,      x,       w"
            })
    void layersAccumulateInOrder(String low, String mid, String high, String values, String excluded) {
        Overrides<Accumulated<String>> merged = StrataMerge.accumulating("cat", List.of(values(LOW, low),
                        mid == null ? Deposit.removal(A, MID) : values(MID, mid), values(HIGH, high)),
                Values::values, Values::exclude);
        assertThat(String.join(" ", merged.get(A).value().values())).isEqualTo(values);
        assertThat(String.join(" ", merged.get(A).value().excluded())).isEqualTo(excluded);
        assertThat(merged.get(A).value().values()).isUnmodifiable();
    }

    @Test
    void layeredKeepsEachLayerSinceTheLastReplacement() {
        var layered = StrataMerge.layered("cat", List.of(values(LOW, "+x"), values(MID, "= +y"), values(HIGH, "+z")));
        assertThat(layered.get(A).value()).extracting(Deposit::source).containsExactly(MID, HIGH);
        assertThat(layered.get(A).source()).isSameAs(HIGH);
        assertThat(layered.get(A).overridden()).containsExactly(LOW);
    }

    private record Values(boolean replace, List<String> values, List<String> exclude) implements LayeredValue<String>
    { }

}
