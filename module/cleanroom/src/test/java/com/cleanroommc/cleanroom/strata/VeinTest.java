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

import com.cleanroommc.cleanroom.event.EventSubscription;
import com.cleanroommc.cleanroom.event.Events;
import com.cleanroommc.cleanroom.strata.event.VeinChangedEvent;
import com.cleanroommc.cleanroom.util.KeyDiff;
import com.cleanroommc.vectra.api.set.objs.ObjOrderedSet;

import org.junit.jupiter.api.Test;

import net.minecraftforge.fml.relauncher.Side;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.cleanroommc.cleanroom.strata.StrataFixture.VALUE;
import static com.cleanroommc.cleanroom.strata.StrataFixture.basin;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

class VeinTest {

    private static final Basin SERVER = basin();

    @Test
    void theReplacedResultAnswersOnlyWhileListenersRun() {
        Vein<?, Map<String, Object>> vein = Vein.server("cat", VALUE)
                .merge(_ -> Map.<String, Object>of())
                .empty(Map.of())
                .build();
        Vein<?, String> other = Vein.server("other", VALUE).merge(_ -> "").empty("").build();
        vein.apply(Side.SERVER, Map.of("gone", 1, "edited", 1, "same", List.of(1), "bytes", new byte[] { 1 }));
        List<VeinChangedEvent> events = new ArrayList<>();
        List<Object> seen = new ArrayList<>();
        EventSubscription listener = Events.on(VeinChangedEvent.class).listen(event -> {
            events.add(event);
            seen.add(event.stale(vein, Map::size));
            seen.add(event.diff(vein, parts -> parts));
            assertThat(event.diff(other, value -> Map.of(value, value))).isNull();
        });
        try {
            vein.apply(Side.SERVER, Map.of("new", 1, "edited", 2, "same", List.of(1), "bytes", new byte[] { 1 }));
        } finally {
            listener.close();
        }
        assertThat(seen).containsExactly(4, new KeyDiff<>(ObjOrderedSet.of("new"), ObjOrderedSet.of("gone"),
                        ObjOrderedSet.of("edited"), ObjOrderedSet.of("same", "bytes")));
        VeinChangedEvent kept = events.getFirst();
        assertThatIllegalStateException().isThrownBy(() -> kept.stale(vein, Map::size));
        assertThatIllegalStateException().isThrownBy(() -> kept.diff(vein, parts -> parts));
        assertThat(kept.live(vein)).containsKey("new");
    }

}
