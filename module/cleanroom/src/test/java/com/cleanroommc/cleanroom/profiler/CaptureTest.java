/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.profiler;

import com.cleanroommc.cleanroom.event.Event.Priority;
import com.cleanroommc.cleanroom.event.EventHooks.ListenerInfo;
import com.cleanroommc.cleanroom.profiler.ProfileReport.Kind;
import com.cleanroommc.cleanroom.profiler.ProfileReport.Row;
import com.cleanroommc.cleanroom.profiler.ProfileReport.Target;
import com.cleanroommc.cleanroom.util.BytesReader;
import com.cleanroommc.cleanroom.util.BytesWriter;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class CaptureTest {

    private static final Capture.Names NAMES = new Capture.Names() {

        @Override
        public String type(Kind kind, Class<?> type) {
            return "test:" + type.getSimpleName().toLowerCase();
        }

        @Override
        public String mod(String modId) {
            return modId;
        }

    };

    private final AtomicLong now = new AtomicLong();
    private final ListenerInfo listener = new ListenerInfo(String.class, Priority.NORMAL, null, this, "slow");

    @Test
    void nestedListenerTimeComesOffTheParentsSelfTime() {
        Capture capture = capture();
        Furnace furnace = new Furnace();
        capture.objectStart(furnace);
        now.set(10);
        Object state = capture.before(listener, "event");
        now.set(40);
        capture.after(listener, "event", state, null);
        now.set(100);
        capture.objectEnd(furnace, Kind.BLOCK_ENTITY, Furnace.class, 0, 1, 0, 64, 0);

        ProfileReport report = capture.stop();
        assertThat(report.types()).singleElement().satisfies(row -> {
            assertThat(row.name()).isEqualTo("test:furnace");
            assertThat(row.total()).isEqualTo(100);
            assertThat(row.self()).isEqualTo(70);
        });
        assertThat(report.listeners()).singleElement().satisfies(row -> {
            assertThat(row.detail()).isEqualTo("String");
            assertThat(row.total()).isEqualTo(30);
            assertThat(row.self()).isEqualTo(30);
        });
        assertThat(report.mods())
                .extracting(Row::owner, Row::self)
                .containsExactly(tuple("test", 70L), tuple("unknown", 30L));
    }

    @Test
    void anEndSkippedByAThrowDropsOnlyThatFrame() {
        Capture capture = capture();
        Furnace outer = new Furnace();
        capture.objectStart(outer);
        now.set(10);
        capture.objectStart(new Hopper());
        now.set(50);
        capture.objectEnd(outer, Kind.BLOCK_ENTITY, Furnace.class, 0, 1, 0, 64, 0);

        ProfileReport report = capture.stop();
        assertThat(report.types())
                .singleElement()
                .extracting(Row::name, Row::total)
                .containsExactly("test:furnace", 50L);
    }

    @Test
    void workerTimeStaysApart() throws InterruptedException {
        Capture capture = capture();
        Thread worker = Thread.ofPlatform().start(() -> {
            Object state = capture.before(listener, "event");
            now.addAndGet(25);
            capture.after(listener, "event", state, null);
        });
        worker.join();

        ProfileReport report = capture.stop();
        assertThat(report.listeners()).singleElement().extracting(Row::worker, Row::total).containsExactly(true, 25L);
        assertThat(report.mods()).singleElement().extracting(Row::worker).isEqualTo(true);
    }

    @Test
    void reportsSurviveTheWire() {
        Capture capture = capture();
        capture.objectStart(new Furnace());
        Object state = capture.before(listener, "event");
        now.set(7);
        capture.after(listener, "event", state, null);
        ProfileReport report = capture.stop();

        BytesWriter out = new BytesWriter();
        report.write(out);
        assertThat(ProfileReport.read(new BytesReader(out.toArray()))).isEqualTo(report);
    }

    private Capture capture() {
        return new Capture(Target.SERVER, now::get, Thread.currentThread(), _ -> false, NAMES);
    }

    private static final class Furnace { }

    private static final class Hopper { }

}
