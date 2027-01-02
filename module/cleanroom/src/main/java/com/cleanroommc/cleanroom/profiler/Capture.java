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

import com.cleanroommc.cleanroom.event.EventHooks;
import com.cleanroommc.cleanroom.event.EventHooks.ListenerInfo;
import com.cleanroommc.cleanroom.event.EventHooks.ListenerInterceptor;
import com.cleanroommc.cleanroom.profiler.ProfileReport.Kind;
import com.cleanroommc.cleanroom.profiler.ProfileReport.Row;
import com.cleanroommc.cleanroom.profiler.ProfileReport.Section;
import com.cleanroommc.cleanroom.profiler.ProfileReport.Spot;
import com.cleanroommc.cleanroom.profiler.ProfileReport.Target;
import com.cleanroommc.cleanroom.profiler.ProfileReport.Timing;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.table.ints.IntLong2ObjTable;
import com.cleanroommc.vectra.api.table.objs.ObjObj2ObjTable;
import com.cleanroommc.vectra.enums.Enum2ObjMap;

import org.jspecify.annotations.Nullable;

import net.minecraft.util.math.ChunkPos;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * One capture of listener calls, entity and block entity ticks and renders, profiler sections, and ticks or frames.
 * <p>
 * Each thread records into its own {@link Recorder}, and {@link #stop} merges them on the main thread. Nested calls
 * on one thread come off their parent's self time, so a mod's self time is counted once. Worker threads lock their
 * recorder so the merge reads them whole, while the main thread records without locking. Sections, ticks and frames
 * are main thread only.
 */
public final class Capture implements ListenerInterceptor {

    static final int MAX_LISTENERS = 1000;
    static final int MAX_TYPES = 500;
    static final int MAX_SPOTS = 300;
    static final int MAX_CHUNKS = 200;
    static final int MAX_SECTIONS = 500;

    // Positions one thread keeps apart
    // Later ones still count toward their type and chunk
    private static final int MAX_THREAD_SPOTS = 1 << 16;
    private static final int MAX_DEPTH = 512;
    private static final int MAX_SAMPLES = 1 << 18;
    private static final int MAX_NODES = 1 << 14;
    private static final String ROOT = "root";
    // "ASM: com.example.Handler@1f2e onTick(Lcom/example/TickEvent;)V" from legacy subscribers
    private static final Pattern LEGACY = Pattern.compile("ASM: (?:class "
                    + ")?(?:[\\w$]+\\.)*([\\w$]+)(?:@\\p{XDigit}+)? ([\\w$]+)\\(.*");
    private static final Pattern LAMBDA = Pattern.compile("(?:[\\w$]+\\.)*([\\w$]+?)\\$\\$Lambda.*");

    private final Target target;
    private final LongSupplier clock;
    private final Thread main;
    private final Predicate<Thread> ignored;
    private final Names names;
    private final ThreadLocal<Recorder> recorders = ThreadLocal.withInitial(this::recorder);
    private final Queue<Recorder> all = new ConcurrentLinkedQueue<>();
    private final long started;

    private volatile boolean open = true;

    // Main thread only
    private final Samples ticks = new Samples();
    private final Samples frames = new Samples();

    private long tickStart = -1;
    private long lastFrame = -1;

    private final Node root = new Node(ROOT);

    private Node[] sections = new Node[16];
    private long[] sectionStarts = new long[16];
    private int sectionDepth;
    // Sections a capture saw open before the first root, which it never times
    private int skippedSections;
    private int nodes;

    /**
     * @param main    the thread whose sections, ticks and frames this capture times
     * @param ignored threads whose calls and posts belong to another capture, such as the client thread for a server
     *                capture
     */
    public Capture(Target target, LongSupplier clock, Thread main, Predicate<Thread> ignored, Names names) {
        this.target = target;
        this.clock = clock;
        this.main = main;
        this.ignored = ignored;
        this.names = names;
        this.started = clock.getAsLong();
    }

    public long elapsed() {
        return clock.getAsLong() - started;
    }

    public boolean onMainThread() {
        return Thread.currentThread() == main;
    }

    private Recorder recorder() {
        Thread thread = Thread.currentThread();
        Recorder recorder = new Recorder(thread != main, ignored.test(thread));
        // An ignored pool worker still records the concurrent posts this capture's threads make
        all.add(recorder);
        return recorder;
    }

    @Override
    public @Nullable Object before(ListenerInfo listener, Object event) {
        if (!open) {
            return null;
        }
        Recorder recorder = recorders.get();
        Thread poster = EventHooks.postingThread();
        if (poster == Thread.currentThread() ? recorder.ignored : ignored.test(poster)) {
            return null;
        }
        recorder.push(listener, clock.getAsLong());
        return recorder;
    }

    @Override
    public void after(ListenerInfo listener, Object event, @Nullable Object state, @Nullable Throwable failure) {
        if (state instanceof Recorder recorder) {
            recorder.popListener(listener, event.getClass(), failure != null, clock.getAsLong());
        }
    }

    void objectStart(Object subject) {
        if (open) {
            Recorder recorder = recorders.get();
            if (!recorder.ignored) {
                recorder.push(subject, clock.getAsLong());
            }
        }
    }

    /**
     * @param id the entity id, or the block entity's packed position
     */
    void objectEnd(Object subject, Kind kind, Class<?> type, int dimension, long id, int x, int y, int z) {
        if (open) {
            Recorder recorder = recorders.get();
            if (!recorder.ignored) {
                recorder.popObject(subject, kind, type, dimension, id, x, y, z, clock.getAsLong());
            }
        }
    }

    void objectDrop(Object subject) {
        if (open) {
            Recorder recorder = recorders.get();
            if (!recorder.ignored) {
                recorder.dropObject(subject, clock.getAsLong());
            }
        }
    }

    /**
     * Main thread only. Timing starts at the first root section, so a capture never sees half a frame.
     */
    void sectionStart(String name) {
        if (!open) {
            return;
        }
        if (sectionDepth == 0 && (skippedSections > 0 || !name.equals(ROOT))) {
            skippedSections++;
            return;
        }
        Node node = sectionDepth == 0 ? root : child(sections[sectionDepth - 1], name);
        if (sectionDepth == sections.length) {
            if (sectionDepth == MAX_DEPTH) {
                sectionDepth = 0;
                return;
            }
            sections = Arrays.copyOf(sections, sectionDepth * 2);
            sectionStarts = Arrays.copyOf(sectionStarts, sectionDepth * 2);
        }
        sections[sectionDepth] = node;
        sectionStarts[sectionDepth] = clock.getAsLong();
        sectionDepth++;
    }

    /**
     * Main thread only.
     */
    void sectionEnd() {
        if (!open) {
            return;
        }
        if (sectionDepth == 0) {
            if (skippedSections > 0) {
                skippedSections--;
            }
            return;
        }
        sectionDepth--;
        long elapsed = clock.getAsLong() - sectionStarts[sectionDepth];
        Node node = sections[sectionDepth];
        sections[sectionDepth] = null;
        node.calls++;
        node.total += elapsed;
        node.max = Math.max(node.max, elapsed);
        if (sectionDepth > 0) {
            sections[sectionDepth - 1].children += elapsed;
        }
    }

    /**
     * Past the node cap, new sections share one child per parent.
     */
    private Node child(Node parent, String name) {
        if (parent.next == null) {
            parent.next = Obj2ObjMap.create();
        }
        Node child = parent.next.get(name);
        if (child == null) {
            if (nodes == MAX_NODES) {
                name = "(more)";
                child = parent.next.get(name);
            }
            if (child == null) {
                child = new Node(name);
                parent.next.put(name, child);
                nodes++;
            }
        }
        return child;
    }

    /**
     * Main thread only.
     */
    void tickStart() {
        tickStart = clock.getAsLong();
    }

    /**
     * Main thread only.
     */
    void tickEnd() {
        if (tickStart >= 0) {
            ticks.add(clock.getAsLong() - tickStart);
            tickStart = -1;
        }
    }

    /**
     * Main thread only. Each frame is timed from its start to the next one's.
     */
    void frameStart() {
        long now = clock.getAsLong();
        if (lastFrame >= 0) {
            frames.add(now - lastFrame);
        }
        lastFrame = now;
    }

    /**
     * Ends the capture and merges what every thread saw. Calls still running are left out. Runs on the main thread
     * after the listener hook closed.
     */
    public ProfileReport stop() {
        open = false;
        long nanos = elapsed();
        Merge merge = new Merge();
        for (Recorder recorder : all) {
            if (recorder.worker) {
                synchronized (recorder) {
                    merge.add(recorder);
                }
            } else {
                merge.add(recorder);
            }
        }
        all.clear();
        return new ProfileReport(target, nanos, ticks.timing(), frames.timing(), merge.mods(), merge.listeners(),
                merge.types(), merge.spots(), merge.chunks(), sections());
    }

    private List<Section> sections() {
        List<Section> rows = new ArrayList<>();
        long floor = root.total / 2000;
        flatten(rows, root, 0, floor);
        return List.copyOf(rows);
    }

    private static void flatten(List<Section> rows, Node node, int depth, long floor) {
        if (rows.size() == MAX_SECTIONS || node.calls == 0 || depth > 1 && node.total < floor) {
            return;
        }
        rows.add(new Section(node.name, depth, node.calls, node.total, node.total - node.children, node.max));
        if (node.next != null) {
            node.next
                    .valueStream()
                    .sorted(Comparator.comparingLong((Node child) -> child.total).reversed())
                    .forEach(child -> flatten(rows, child, depth + 1, floor));
        }
    }

    /**
     * Shortens a listener's name to its class and method, or its class for a lambda.
     */
    private static String readable(String name) {
        Matcher legacy = LEGACY.matcher(name);
        if (legacy.matches()) {
            return legacy.group(1) + "." + legacy.group(2);
        }
        Matcher lambda = LAMBDA.matcher(name);
        return lambda.matches() ? lambda.group(1) + " lambda" : name;
    }

    /**
     * Turns classes and mod ids into the names a report shows.
     */
    public interface Names {

        /**
         * The registry name of an entity or block entity class, or its class name when it has none.
         */
        String type(Kind kind, Class<?> type);

        String mod(String modId);

    }

    private static final class Samples {

        private long[] values = new long[1024];
        private int count;

        private static long percentile(long[] sorted, int percent) {
            return sorted[Math.min(sorted.length - 1, sorted.length * percent / 100)];
        }

        void add(long value) {
            if (count == MAX_SAMPLES) {
                return;
            }
            if (count == values.length) {
                values = Arrays.copyOf(values, count * 2);
            }
            values[count++] = value;
        }

        Timing timing() {
            long[] sorted = Arrays.copyOf(values, count);
            Arrays.sort(sorted);
            long sum = 0;
            for (long value : sorted) {
                sum += value;
            }
            return count == 0
                    ? new Timing(0, 0, 0, 0, 0, 0)
                    : new Timing(count, sum / count, percentile(sorted, 50), percentile(sorted, 95), percentile(sorted,
                                    99),
                            sorted[count - 1]);
        }

    }

    private static final class Node {

        final String name;

        @Nullable Obj2ObjMap<String, Node> next;
        long calls;
        long total;
        long children;
        long max;

        Node(String name) {
            this.name = name;
        }

    }

    static class Stat {

        long calls;
        long failures;
        long total;
        long self;
        long max;

        void add(long elapsed, long self, boolean failed) {
            calls++;
            total += elapsed;
            this.self += self;
            max = Math.max(max, elapsed);
            if (failed) {
                failures++;
            }
        }

        void add(Stat other) {
            calls += other.calls;
            failures += other.failures;
            total += other.total;
            self += other.self;
            max = Math.max(max, other.max);
        }

    }

    static final class SpotStat {

        final Kind kind;
        final Class<?> type;
        final int dimension;
        final long id;
        final Stat stat = new Stat();

        int x;
        int y;
        int z;

        SpotStat(Kind kind, Class<?> type, int dimension, long id) {
            this.kind = kind;
            this.type = type;
            this.dimension = dimension;
            this.id = id;
        }

    }

    static final class Recorder {

        final boolean worker;
        final boolean ignored;

        private Object[] subjects = new Object[16];
        private long[] starts = new long[16];
        private long[] children = new long[16];
        private int depth;

        final Obj2ObjMap<ListenerInfo, Obj2ObjMap<Class<?>, Stat>> listeners = Obj2ObjMap.identity();
        final ObjObj2ObjTable<Kind, Class<?>, Stat> types = ObjObj2ObjTable.create();
        // Kind, dimension, then entity id or packed block position
        final Enum2ObjMap<Kind, IntLong2ObjTable<SpotStat>> spots = new Enum2ObjMap<>(Kind.class);
        // Dimension, then packed chunk position
        final IntLong2ObjTable<Stat> chunks = IntLong2ObjTable.create();

        int spotCount;

        Recorder(boolean worker, boolean ignored) {
            this.worker = worker;
            this.ignored = ignored;
        }

        void push(Object subject, long now) {
            if (worker) {
                synchronized (this) {
                    pushUnlocked(subject, now);
                }
            } else {
                pushUnlocked(subject, now);
            }
        }

        private void pushUnlocked(Object subject, long now) {
            if (depth == MAX_DEPTH) {
                // An end the game skipped after a throw left frames behind
                depth = 0;
            }
            if (depth == subjects.length) {
                subjects = Arrays.copyOf(subjects, depth * 2);
                starts = Arrays.copyOf(starts, depth * 2);
                children = Arrays.copyOf(children, depth * 2);
            }
            subjects[depth] = subject;
            starts[depth] = now;
            children[depth] = 0;
            depth++;
        }

        /**
         * Pops frames down to the one for {@code subject}, dropping frames whose end a throw skipped.
         *
         * @return the elapsed time, with the self time in {@code children[depth]}, or -1 when no frame matched
         */
        private long pop(Object subject, long now) {
            int at = depth - 1;
            while (at >= 0 && subjects[at] != subject) {
                at--;
            }
            if (at < 0) {
                return -1;
            }
            Arrays.fill(subjects, at, depth, null);
            depth = at;
            long elapsed = now - starts[at];
            children[at] = elapsed - children[at];
            if (at > 0) {
                children[at - 1] += elapsed;
            }
            return elapsed;
        }

        void popListener(ListenerInfo listener, Class<?> event, boolean failed, long now) {
            if (worker) {
                synchronized (this) {
                    popListenerUnlocked(listener, event, failed, now);
                }
            } else {
                popListenerUnlocked(listener, event, failed, now);
            }
        }

        private void popListenerUnlocked(ListenerInfo listener, Class<?> event, boolean failed, long now) {
            long elapsed = pop(listener, now);
            if (elapsed >= 0) {
                listeners.computeIfAbsent(listener, _ -> Obj2ObjMap.identity())
                        .computeIfAbsent(event, _ -> new Stat())
                        .add(elapsed, children[depth], failed);
            }
        }

        void popObject(Object subject, Kind kind, Class<?> type, int dimension, long id, int x, int y, int z,
                long now) {
            if (worker) {
                synchronized (this) {
                    popObjectUnlocked(subject, kind, type, dimension, id, x, y, z, now);
                }
            } else {
                popObjectUnlocked(subject, kind, type, dimension, id, x, y, z, now);
            }
        }

        void dropObject(Object subject, long now) {
            if (worker) {
                synchronized (this) {
                    pop(subject, now);
                }
            } else {
                pop(subject, now);
            }
        }

        private void popObjectUnlocked(Object subject, Kind kind, Class<?> type, int dimension, long id, int x, int y,
                int z, long now) {
            long elapsed = pop(subject, now);
            if (elapsed < 0) {
                return;
            }
            long self = children[depth];
            types.computeIfAbsent(kind, type, (_, _) -> new Stat()).add(elapsed, self, false);
            long chunk = ChunkPos.asLong(x >> 4, z >> 4);
            chunks.computeIfAbsent(dimension, chunk, (_, _) -> new Stat()).add(elapsed, self, false);
            IntLong2ObjTable<SpotStat> byId = spots.computeIfAbsent(kind, _ -> IntLong2ObjTable.create());
            SpotStat spot = byId.get(dimension, id);
            if (spot == null || spot.type != type) {
                if (spotCount == MAX_THREAD_SPOTS) {
                    return;
                }
                spotCount++;
                spot = new SpotStat(kind, type, dimension, id);
                byId.put(dimension, id, spot);
            }
            spot.x = x;
            spot.y = y;
            spot.z = z;
            spot.stat.add(elapsed, self, false);
        }

    }

    private final class Merge {

        private final Obj2ObjMap<ListenerKey, Stat> listeners = Obj2ObjMap.create();
        private final ObjObj2ObjTable<Kind, Class<?>, Stat> types = ObjObj2ObjTable.create();
        private final List<SpotStat> spots = new ArrayList<>();
        private final IntLong2ObjTable<Stat> chunks = IntLong2ObjTable.create();

        private static String owner(ListenerInfo listener) {
            return listener.owner() == null ? "unknown" : listener.owner().getModId();
        }

        private static String namespace(String name) {
            int colon = name.indexOf(':');
            return colon < 0 ? "unknown" : name.substring(0, colon);
        }

        private static List<Row> sorted(List<Row> rows, Comparator<Row> by, int limit) {
            rows.sort(by.reversed());
            return List.copyOf(rows.subList(0, Math.min(rows.size(), limit)));
        }

        void add(Recorder recorder) {
            recorder.listeners.forEach((listener, events) -> events.forEach((event, stat) -> listeners.computeIfAbsent(
                    new ListenerKey(listener, event, recorder.worker), _ -> new Stat())
                    .add(stat)));
            recorder.types.forEach((kind, type, stat) -> types.computeIfAbsent(kind, type, (_, _) -> new Stat())
                    .add(stat));
            recorder.spots.forEach((_, byId) -> byId.forEach((_, _, spot) -> spots.add(spot)));
            recorder.chunks.forEach((dimension, chunk, stat) -> chunks
                    .computeIfAbsent(dimension, chunk, (_, _) -> new Stat())
                    .add(stat));
            recorder.listeners.clear();
            recorder.types.clear();
            recorder.spots.clear();
            recorder.chunks.clear();
        }

        List<Row> mods() {
            Obj2ObjMap<String, Stat> main = Obj2ObjMap.create();
            Obj2ObjMap<String, Stat> workers = Obj2ObjMap.create();
            listeners.forEach((key, stat) -> (key.worker ? workers : main)
                    .computeIfAbsent(owner(key.listener), _ -> new Stat())
                    .add(stat));
            types.forEach((kind, type, stat) -> main
                    .computeIfAbsent(namespace(names.type(kind, type)), _ -> new Stat())
                    .add(stat));
            List<Row> rows = new ArrayList<>();
            for (Obj2ObjMap<String, Stat> byMod : List.of(main, workers)) {
                byMod.forEach((mod, stat) -> rows.add(new Row(Kind.MOD, names.mod(mod), mod, "", byMod == workers,
                        stat.calls, stat.failures, stat.self, stat.self, stat.max)));
            }
            return sorted(rows, Comparator.comparingLong(Row::self), Integer.MAX_VALUE);
        }

        List<Row> listeners() {
            List<Row> rows = new ArrayList<>(listeners.size());
            listeners.forEach((key, stat) -> rows.add(new Row(Kind.LISTENER, readable(key.listener.name()),
                    owner(key.listener), key.event.getSimpleName(), key.worker, stat.calls, stat.failures, stat.total,
                    stat.self, stat.max)));
            return sorted(rows, Comparator.comparingLong(Row::total), MAX_LISTENERS);
        }

        List<Row> types() {
            List<Row> rows = new ArrayList<>(types.size());
            types.forEach((kind, type, stat) -> {
                String name = names.type(kind, type);
                rows.add(new Row(kind, name, namespace(name), type.getName(), false, stat.calls, 0, stat.total,
                        stat.self, stat.max));
            });
            return sorted(rows, Comparator.comparingLong(Row::total), MAX_TYPES);
        }

        List<Spot> spots() {
            spots.sort(Comparator.comparingLong((SpotStat spot) -> spot.stat.total).reversed());
            List<Spot> kept = new ArrayList<>(Math.min(spots.size(), MAX_SPOTS));
            for (SpotStat spot : spots.subList(0, Math.min(spots.size(), MAX_SPOTS))) {
                String name = names.type(spot.kind, spot.type);
                kept.add(new Spot(spot.kind, name, namespace(name), spot.dimension, spot.x, spot.y, spot.z,
                        spot.kind.entity() ? (int) spot.id : -1, spot.stat.calls, spot.stat.total, spot.stat.max));
            }
            return kept;
        }

        List<Spot> chunks() {
            IntLong2ObjTable<SpotStat> slowestByChunk = IntLong2ObjTable.create();
            for (SpotStat spot : spots) {
                long chunk = ChunkPos.asLong(spot.x >> 4, spot.z >> 4);
                SpotStat current = slowestByChunk.get(spot.dimension, chunk);
                if (current == null || spot.stat.total > current.stat.total) {
                    slowestByChunk.put(spot.dimension, chunk, spot);
                }
            }
            List<ChunkStat> sorted = new ArrayList<>(chunks.size());
            chunks.forEach((dimension, chunk, stat) -> sorted.add(new ChunkStat(dimension, chunk, stat)));
            sorted.sort(Comparator.comparingLong((ChunkStat each) -> each.stat.total).reversed());
            List<Spot> kept = new ArrayList<>(Math.min(sorted.size(), MAX_CHUNKS));
            for (ChunkStat each : sorted.subList(0, Math.min(sorted.size(), MAX_CHUNKS))) {
                int chunkX = (int) each.chunk;
                int chunkZ = (int) (each.chunk >>> 32);
                SpotStat slowest = slowestByChunk.get(each.dimension, each.chunk);
                String name = slowest == null ? "" : names.type(slowest.kind, slowest.type);
                Stat stat = each.stat;
                kept.add(new Spot(Kind.CHUNK, name, namespace(name), each.dimension, chunkX, 0, chunkZ, -1, stat.calls,
                        stat.total, stat.max));
            }
            return kept;
        }

    }

    private record ListenerKey(ListenerInfo listener, Class<?> event, boolean worker) {

        @Override
        public boolean equals(Object other) {
            return other instanceof ListenerKey key
                    && key.listener == listener
                    && key.event == event
                    && key.worker == worker;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(listener) * 31 + event.hashCode() + (worker ? 1 : 0);
        }

    }

    private record ChunkStat(int dimension, long chunk, Stat stat) { }

}
