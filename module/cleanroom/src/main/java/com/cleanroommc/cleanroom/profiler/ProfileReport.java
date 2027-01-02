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

import com.cleanroommc.cleanroom.util.BytesReader;
import com.cleanroommc.cleanroom.util.BytesWriter;
import com.cleanroommc.cleanroom.util.Named;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

/**
 * What one capture measured, with names in place of the objects it saw.
 *
 * @param nanos     how long the capture ran
 * @param ticks     server or client ticks that started and ended inside the capture
 * @param frames    the time from each frame's start to the next one's, client captures only
 * @param mods      self time per mod, with worker time in separate rows
 * @param listeners each owned listener and concrete event it heard
 * @param types     each entity and block entity type, ticked or rendered
 * @param spots     the slowest entities and block entities by total time
 * @param chunks    the slowest chunks by total time of what ticked or rendered in them
 * @param sections  the vanilla profiler's sections as a tree, depth first and slowest first among siblings
 */
public record ProfileReport(Target target,
        long nanos,
        Timing ticks,
        Timing frames,
        List<Row> mods,
        List<Row> listeners,
        List<Row> types,
        List<Spot> spots,
        List<Spot> chunks,
        List<Section> sections) {

    public static ProfileReport read(BytesReader in) {
        Target target = in.constant(Target.class);
        long nanos = in.varUnsignedLong();
        List<Timing> timings = new ArrayList<>(2);
        for (int i = 0; i < 2; i++) {
            timings.add(new Timing(in.varUnsignedInt(), in.varUnsignedLong(), in.varUnsignedLong(),
                    in.varUnsignedLong(), in.varUnsignedLong(), in.varUnsignedLong()));
        }
        List<List<Row>> rows = new ArrayList<>(3);
        for (int i = 0; i < 3; i++) {
            rows.add(in.list(each -> new Row(each.constant(Kind.class), each.text(), each.text(), each.text(),
                    each.booleanValue(), each.varUnsignedLong(), each.varUnsignedLong(), each.varUnsignedLong(),
                    each.varUnsignedLong(), each.varUnsignedLong())));
        }
        List<List<Spot>> spots = new ArrayList<>(2);
        for (int i = 0; i < 2; i++) {
            spots.add(in.list(each -> new Spot(each.constant(Kind.class), each.text(), each.text(), each.varSignedInt(),
                    each.varSignedInt(), each.varSignedInt(), each.varSignedInt(), each.varSignedInt(),
                    each.varUnsignedLong(), each.varUnsignedLong(), each.varUnsignedLong())));
        }
        List<Section> sections = in.list(each -> new Section(each.text(), each.varUnsignedInt(), each.varUnsignedLong(),
                each.varUnsignedLong(), each.varUnsignedLong(), each.varUnsignedLong()));
        in.expectEnd();
        return new ProfileReport(target, nanos, timings.get(0), timings.get(1), rows.get(0), rows.get(1), rows.get(2),
                spots.get(0), spots.get(1), sections);
    }

    public static String micros(long nanos) {
        return String.format(Locale.ROOT, "%.1f µs", nanos / 1e3);
    }

    public static String millis(long nanos) {
        return String.format(Locale.ROOT, "%.2f ms", nanos / 1e6);
    }

    private static List<Row> rows(List<Row> rows, boolean worker) {
        return rows.stream().filter(row -> row.worker == worker).toList();
    }

    private static String[] cells(String name, String where, String time, String rest) {
        return new String[] { name, where, time, rest };
    }

    private static <T> void table(List<String> lines, String title, List<T> rows, Function<T, String[]> cells) {
        lines.add("");
        lines.add("== " + title + " ==");
        for (T row : rows) {
            String[] each = cells.apply(row);
            lines.add(String.format(Locale.ROOT, "%14s  %-60s %s  %s", each[2], each[0], each[1], each[3]));
        }
    }

    /**
     * Spreads a time over the ticks of a server capture or the frames of a client capture.
     */
    public long per(long nanos) {
        return nanos / Math.max(1, (target == Target.CLIENT ? frames : ticks).count());
    }

    /**
     * {@code /t} or {@code /f}, matching {@link #per}.
     */
    public String unit() {
        return target == Target.CLIENT ? "/f" : "/t";
    }

    public void write(BytesWriter out) {
        out.constant(target).varUnsignedLong(nanos);
        for (Timing timing : List.of(ticks, frames)) {
            out.varUnsignedInt(timing.count)
                    .varUnsignedLong(timing.mean)
                    .varUnsignedLong(timing.p50)
                    .varUnsignedLong(timing.p95)
                    .varUnsignedLong(timing.p99)
                    .varUnsignedLong(timing.max);
        }
        for (List<Row> rows : List.of(mods, listeners, types)) {
            out.list(rows, (each, row) -> each.constant(row.kind)
                            .text(row.name)
                            .text(row.owner)
                            .text(row.detail)
                            .booleanValue(row.worker)
                            .varUnsignedLong(row.calls)
                            .varUnsignedLong(row.failures)
                            .varUnsignedLong(row.total)
                            .varUnsignedLong(row.self)
                            .varUnsignedLong(row.max));
        }
        for (List<Spot> spots : List.of(spots, chunks)) {
            out.list(spots, (each, spot) -> each.constant(spot.kind)
                            .text(spot.name)
                            .text(spot.owner)
                            .varSignedInt(spot.dimension)
                            .varSignedInt(spot.x)
                            .varSignedInt(spot.y)
                            .varSignedInt(spot.z)
                            .varSignedInt(spot.entityId)
                            .varUnsignedLong(spot.calls)
                            .varUnsignedLong(spot.total)
                            .varUnsignedLong(spot.max));
        }
        out.list(sections, (each, section) -> each.text(section.name)
                        .varUnsignedInt(section.depth)
                        .varUnsignedLong(section.calls)
                        .varUnsignedLong(section.total)
                        .varUnsignedLong(section.self)
                        .varUnsignedLong(section.max));
    }

    /**
     * A short headline for chat.
     */
    public String headline() {
        if (target == Target.SERVER) {
            return String.format(Locale.ROOT, "%.1f s, %d ticks, tick median %s, p95 %s, p99 %s, max %s", nanos / 1e9,
                    ticks.count, millis(ticks.p50), millis(ticks.p95), millis(ticks.p99), millis(ticks.max));
        }
        double fps = nanos <= 0 ? 0.0 : frames.count / (nanos / 1e9);
        return String.format(Locale.ROOT,
                "%.1f s, %d frames at %.0f fps, frame median %s, p95 %s, p99 %s, max %s, " + "client tick median %s",
                nanos / 1e9, frames.count, fps, millis(frames.p50), millis(frames.p95), millis(frames.p99),
                millis(frames.max), millis(ticks.p50));
    }

    /**
     * The whole report as plain text tables.
     */
    public List<String> lines() {
        String side = target == Target.SERVER ? "server" : "client";
        List<String> lines = new ArrayList<>();
        lines.add("Cleanroom " + side + " profile: " + headline());
        lines.add("Times are " + (target == Target.SERVER ? "per tick" : "per frame")
                        + ". Forge posts ran on the listener loop while capturing. Raw IEventListeners a mod put "
                        + "into a Forge list are not timed.");
        table(lines, "Mods, " + side + " thread self time", rows(mods, false), row -> cells(row.name, "",
                        time(row.self), row.calls + " calls"));
        table(lines, "Mods, worker thread time", rows(mods, true), row -> cells(row.name, "", time(row.self),
                        row.calls + " calls"));
        table(lines, "Listeners", listeners, row -> cells(row.name + (row.worker ? " (worker)" : ""),
                        row.owner + " " + row.detail, time(row.total),
                        row.calls + " calls, " + row.failures + " failed, max " + micros(row.max)));
        table(lines, "Entities and block entities", types, row -> cells(row.name,
                        row.kind.name().toLowerCase(Locale.ROOT), time(row.total),
                        row.calls + " calls, max " + micros(row.max)));
        table(lines, "Slowest positions", spots, spot -> cells(spot.name,
                        spot.kind.name().toLowerCase(Locale.ROOT) + ", dim " + spot.dimension + " at " + spot.x + " "
                                + spot.y + " " + spot.z,
                        time(spot.total), "max " + micros(spot.max)));
        table(lines, "Slowest chunks", chunks, spot -> cells("chunk " + spot.x + " " + spot.z,
                        "dim " + spot.dimension + ", slowest " + spot.name, time(spot.total), spot.calls + " calls"));
        table(lines, "Sections", sections, section -> cells("  ".repeat(section.depth) + section.name, "",
                        time(section.total), "self " + time(section.self) + ", max " + micros(section.max)));
        return lines;
    }

    private String time(long nanos) {
        return micros(per(nanos)) + unit();
    }

    public enum Target {

        SERVER,
        CLIENT

    }

    public enum Kind {

        MOD,
        LISTENER,
        ENTITY,
        BLOCK_ENTITY,
        ENTITY_RENDER,
        BLOCK_ENTITY_RENDER,
        CHUNK;

        public boolean entity() {
            return this == ENTITY || this == ENTITY_RENDER;
        }

        public boolean blockEntity() {
            return this == BLOCK_ENTITY || this == BLOCK_ENTITY_RENDER;
        }

    }

    public record Timing(int count, long mean, long p50, long p95, long p99, long max) { }

    /**
     * @param worker whether the time was spent off the main thread, where calls overlap each other and the tick
     * @param total  time from entering to leaving, nested calls included
     * @param self   total minus the nested calls that other rows count
     */
    public record Row(Kind kind,
            String name,
            String owner,
            String detail,
            boolean worker,
            long calls,
            long failures,
            long total,
            long self,
            long max) implements Named { }

    /**
     * @param name     the registry name, or for a chunk the slowest spot kept inside it
     * @param x        a block position, or the chunk position for a chunk
     * @param entityId the entity's network id, or -1
     */
    public record Spot(Kind kind,
            String name,
            String owner,
            int dimension,
            int x,
            int y,
            int z,
            int entityId,
            long calls,
            long total,
            long max) implements Named { }

    /**
     * @param depth 0 for the root
     * @param self  total minus the child sections
     */
    public record Section(String name, int depth, long calls, long total, long self, long max) implements Named { }

}
