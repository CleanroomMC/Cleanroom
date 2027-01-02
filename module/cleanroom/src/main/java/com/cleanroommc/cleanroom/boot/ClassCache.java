/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot;

import com.cleanroommc.cleanroom.cache.Instance;
import com.cleanroommc.cleanroom.cache.Persist;
import com.cleanroommc.cleanroom.util.BytesReader;
import com.cleanroommc.cleanroom.util.BytesWriter;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.Named;
import com.cleanroommc.vectra.api.map.objs.Obj2IntMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.set.objs.ObjSet;
import com.cleanroommc.vectra.internal.Hashing;

import com.google.common.base.Suppliers;
import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.ObjIntConsumer;
import java.util.function.Supplier;
import java.util.zip.CRC32;
import java.util.zip.CRC32C;

/**
 * Output of runs of pure byte steps, by class name and run, kept across launches in a {@link Persist} store that
 * drops whole when {@code cleanroom}, {@code mods} or {@code classes} changes. An entry stands in for running the steps
 * when the input has the same length and both CRCs.
 * <p>
 * The store maps a base file and reads its changes on first use. Writes update the changes file until it grows large
 * enough to fold into the base. The exit write drops entries of runs no class went through.
 * <p>
 * A probe keeps its own store. It stores each step separately and runs every step, even on a cache hit. It counts, by
 * step, the classes whose output differs from the last launch's, to find legacy transformers whose output is stable.
 */
final class ClassCache {

    private static final String ENTRY = "classes";
    private static final String PROBE = "probe";
    private static final String CHANGES = "changes";
    private static final int MAGIC = 0x324C4343;
    private static final int FORMAT = 2;
    private static final Entry DELETED = new Entry(new Stamp(0, 0, 0), List.of(), null);

    final boolean probe;
    final boolean verify;

    private final String entry;
    private final Persist store;
    private final Obj2ObjMap<Key, Entry> changed = Obj2ObjMap.concurrent();
    private final AtomicInteger hits = new AtomicInteger();
    private final AtomicInteger changes = new AtomicInteger();
    private final Obj2ObjMap<String, Probed> probed = Obj2ObjMap.concurrent();
    private final ObjSet<String> segments = ObjSet.concurrent();

    // Replaced once a write lands, so the written entries leave the heap
    private volatile Supplier<State> stored = Suppliers.memoize(this::load);
    private int written;
    // The last write and what it updates once it lands, which the next write waits for
    private CompletableFuture<?> landing = CompletableFuture.completedFuture(null);

    private ClassCache(boolean probe) {
        this.probe = probe;
        this.verify = probe || Boolean.getBoolean("cleanroom.loader.cache.verify");
        this.entry = probe ? PROBE : ENTRY;
        this.store = Persist.store(entry, Instance.CLEANROOM, Instance.MODS, Instance.CLASSES).version(FORMAT);
    }

    /**
     * @return null when {@code cleanroom.loader.cache} is false
     */
    static @Nullable ClassCache open() {
        if (!Boolean.parseBoolean(System.getProperty("cleanroom.loader.cache", "true"))) {
            return null;
        }
        return new ClassCache(Boolean.getBoolean("cleanroom.loader.cache.probe"));
    }

    static Stamp stamp(byte[] input) {
        CRC32C crc32c = new CRC32C();
        crc32c.update(input);
        CRC32 crc32 = new CRC32();
        crc32.update(input);
        return new Stamp(input.length, (int) crc32c.getValue(), (int) crc32.getValue());
    }

    /**
     * Lays out, little-endian, a 40-byte header, the runs' names, an open-addressed table of class name ids, each
     * name's {@link String#hashCode}, the offset of each block of 16 names, each name's first row, fixed-width rows
     * grouped by name, the names front-coded in blocks as {@code NamePool} holds them, the mixin lists and the
     * outputs. A lookup reads only its slot, its name's block and its name's rows.
     */
    static byte[] serialize(String file, long generation, Map<Key, Entry> entries) {
        long start = System.nanoTime();
        Map<String, List<Map.Entry<Key, Entry>>> byName = new HashMap<>();
        for (Map.Entry<Key, Entry> each : entries.entrySet()) {
            byName.computeIfAbsent(each.getKey().name, _ -> new ArrayList<>(4)).add(each);
        }
        String[] sorted = byName.keySet().toArray(String[]::new);
        Arrays.parallelSort(sorted);
        int count = sorted.length;
        int rowCount = entries.size();
        int blockCount = count + Pack.BLOCK - 1 >>> Pack.BLOCK_SHIFT;
        int[] blocks = new int[blockCount];
        BytesWriter names = new BytesWriter();
        Obj2IntMap<String> segments = Obj2IntMap.linked();
        BytesWriter mixins = new BytesWriter();
        List<Entry> ordered = new ArrayList<>(rowCount);
        int[] rowStarts = new int[count + 1];
        int[] rowSegments = new int[rowCount];
        int[] rowDataOffsets = new int[rowCount];
        int[] rowLengths = new int[rowCount];
        int[] rowMixins = new int[rowCount];
        byte[] previous = new byte[0];
        int data = 0;
        for (int id = 0; id < count; id++) {
            byte[] name = sorted[id].getBytes(StandardCharsets.UTF_8);
            int shared = 0;
            if ((id & Pack.BLOCK - 1) == 0) {
                blocks[id >>> Pack.BLOCK_SHIFT] = names.size();
            } else {
                shared = Arrays.mismatch(previous, name);
                shared = shared < 0 ? name.length : shared;
                names.varUnsignedInt(shared);
            }
            names.varUnsignedInt(name.length - shared).raw(name, shared, name.length - shared);
            previous = name;
            rowStarts[id] = ordered.size();
            for (Map.Entry<Key, Entry> each : byName.get(sorted[id])) {
                Entry entry = each.getValue();
                int segment = segments.getOrDefault(each.getKey().segment, -1);
                if (segment < 0) {
                    segment = segments.size();
                    segments.put(each.getKey().segment, segment);
                }
                boolean output = entry.file != null;
                int mixinsAt = entry.mixins.isEmpty() ? -1 : mixins.size();
                if (mixinsAt >= 0) {
                    mixins.list(entry.mixins, BytesWriter::text);
                }
                int row = ordered.size();
                rowSegments[row] = segment;
                rowDataOffsets[row] = output ? data : 0;
                rowLengths[row] = entry == DELETED ? Pack.GONE : output ? entry.length : Pack.NO_OUTPUT;
                rowMixins[row] = mixinsAt;
                data = Math.addExact(data, entry.length);
                ordered.add(entry);
            }
        }
        rowStarts[count] = ordered.size();
        BytesWriter runs = new BytesWriter().list(segments.keyStream().toList(), BytesWriter::text);
        // A power of two that leaves the table at most half full
        int slotCount = Integer.highestOneBit(Math.max(count, 1)) << 2;
        long size = (long) Pack.HEADER_BYTES + runs.size() + slotCount * 4L + count * 4L + blockCount * 4L
                + (count + 1L) * 4L + (long) ordered.size() * Pack.ROW + names.size() + mixins.size() + data;
        ByteBuffer out = buffer(Math.toIntExact(size));
        out.putInt(MAGIC)
                .putInt(count)
                .putLong(generation)
                .putInt(ordered.size())
                .putInt(slotCount)
                .putInt(runs.size())
                .putInt(names.size())
                .putInt(mixins.size())
                .putInt(data)
                .put(runs.view());
        // Slots and hashes are written by offset, then the other sections in order
        int slotsPos = out.position();
        int hashesPos = slotsPos + slotCount * 4;
        int mask = slotCount - 1;
        for (int id = 0; id < count; id++) {
            int hash = sorted[id].hashCode();
            out.putInt(hashesPos + id * 4, hash);
            int slot = Hashing.mix(hash) & mask;
            while (out.getInt(slotsPos + slot * 4) != 0) {
                slot = slot + 1 & mask;
            }
            out.putInt(slotsPos + slot * 4, id + 1);
        }
        out.position(hashesPos + count * 4);
        for (int block : blocks) {
            out.putInt(block);
        }
        for (int startRow : rowStarts) {
            out.putInt(startRow);
        }
        for (int row = 0; row < ordered.size(); row++) {
            Entry entry = ordered.get(row);
            out.putInt(rowSegments[row])
                    .putInt(entry.input.length)
                    .putInt(entry.input.crc32c)
                    .putInt(entry.input.crc32)
                    .putInt(rowDataOffsets[row])
                    .putInt(rowLengths[row])
                    .putInt(rowMixins[row]);
        }
        out.put(names.view()).put(mixins.view());
        for (Entry entry : ordered) {
            if (entry.file != null) {
                entry.file.get(entry.offset, out.array(), out.position(), entry.length);
                out.position(out.position() + entry.length);
            }
        }
        CleanroomLog.boot()
                .info("Class cache wrote {} entries to {}, {} KiB, in {} ms", entries.size(), file, size / 1024,
                        (System.nanoTime() - start) / 1_000_000L);
        return out.array();
    }

    private static ByteBuffer buffer(int size) {
        return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
    }

    /**
     * @return null on a miss
     */
    @Nullable
    Entry find(String name, String segment, Stamp input) {
        segments.add(segment);
        if (!changed.isEmpty()) {
            Entry entry = changed.get(new Key(name, segment));
            if (entry != null) {
                return entry != DELETED && entry.input.equals(input) ? entry : null;
            }
        }
        State state = stored.get();
        try {
            int row = state.changes.row(name, segment);
            if (row >= 0) {
                return state.changes.entry(row, input);
            }
            row = state.base.row(name, segment);
            return row >= 0 ? state.base.entry(row, input) : null;
        } catch (RuntimeException e) {
            discard(e);
            return null;
        }
    }

    void hit() {
        hits.incrementAndGet();
    }

    /**
     * Counts a probed run whose stored output was there to compare.
     *
     * @param same whether the output equals the stored one
     */
    void probed(String segment, String name, boolean same) {
        Probed counts = probed.computeIfAbsent(segment, _ -> new Probed());
        counts.compared.incrementAndGet();
        if (!same) {
            counts.differed.add(name);
        }
    }

    /**
     * @param mixins what Mixin applied, empty when the run holds no Mixin step
     */
    void put(String name, String segment, Stamp input, byte[] out, List<String> mixins) {
        // Compare against the original stamp because a step may have modified the input array
        boolean unchanged = stamp(out).equals(input);
        ByteBuffer output = unchanged ? null : ByteBuffer.wrap(out.clone());
        changed.put(new Key(name, segment), new Entry(input, List.copyOf(mixins), output));
        changes.incrementAndGet();
    }

    void drop(String name, String segment) {
        changed.put(new Key(name, segment), DELETED);
        changes.incrementAndGet();
    }

    /**
     * Writes behind when the store changed since the last write, or at exit when it holds runs no class went
     * through.
     *
     * @param exit whether the game is exiting, so the write is waited for and stale runs are dropped
     */
    synchronized void write(boolean exit) {
        // An earlier write swaps in what it wrote when it lands, so the comparisons below see the store
        landing.join();
        State state = stored.get();
        int now = changes.get();
        CleanroomLog.boot().debug("Class cache hit {} runs, and {} changed", hits.get(), now);
        if (!probed.isEmpty()) {
            report();
        }
        if (now == written && !exit) {
            return;
        }
        try {
            commit(state, now, exit);
        } catch (RuntimeException e) {
            discard(e);
            commit(stored.get(), changes.get(), exit);
        }
        if (exit) {
            landing.join();
        }
    }

    private void commit(State state, int now, boolean exit) {
        Pack before = state.base;
        Map<Key, Entry> committing = Map.copyOf(changed.asMap());
        Map<Key, Entry> delta = state.changes.entries();
        delta.putAll(committing);
        boolean pruned = false;
        if (exit) {
            pruned = delta.keySet().removeIf(key -> !segments.contains(key.segment) && !before.contains(key));
            for (Key key : before.keysOutside(segments)) {
                if (delta.put(key, DELETED) != DELETED) {
                    pruned = true;
                }
            }
        }
        delta.entrySet().removeIf(each -> each.getValue() == DELETED && !before.contains(each.getKey()));
        boolean compact = exit
                && before.size > 0
                && (delta.size() > Math.max(1024, before.count() / 8)
                        || delta.values().stream().mapToLong(each -> each.length).sum() > Math.max(1 << 20,
                                        before.size / 8));
        if (now == written && !pruned && !compact) {
            return;
        }

        // A failed write or read back keeps its changes in memory, so the next write retries them
        if (before.size == 0 || compact) {
            Map<Key, Entry> all = before.entries();
            all.putAll(delta);
            all.values().removeIf(each -> each == DELETED);
            long generation = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);
            landing = store.put(entry, () -> serialize(entry, generation, all)).thenAccept(landed -> {
                if (landed) {
                    Pack pack = read(entry, null);
                    if (pack != Pack.EMPTY) {
                        stored = Suppliers.ofInstance(new State(pack, Pack.EMPTY));
                        committing.forEach(changed.asMap()::remove);
                        written = now;
                        store.delete(CHANGES);
                    }
                }
            });
        } else {
            long generation = before.generation();
            landing = store.put(CHANGES, () -> serialize(CHANGES, generation, delta)).thenAccept(landed -> {
                if (landed) {
                    Pack pack = read(CHANGES, generation);
                    if (pack != Pack.EMPTY) {
                        stored = Suppliers.ofInstance(new State(before, pack));
                        committing.forEach(changed.asMap()::remove);
                        written = now;
                    }
                }
            });
        }
    }

    private State load() {
        Pack base = read(entry, null);
        return new State(base, base.size == 0 ? Pack.EMPTY : read(CHANGES, base.generation()));
    }

    /**
     * Drops a store whose content doesn't hold together, so the next write replaces it.
     */
    private void discard(RuntimeException e) {
        CleanroomLog.boot().warn("The class cache starts empty, because it is corrupt", e);
        stored = Suppliers.ofInstance(new State(Pack.EMPTY, Pack.EMPTY));
        changes.incrementAndGet();
    }

    /**
     * An unreadable store reads as empty, so the next write replaces it.
     */
    private Pack read(String key, @Nullable Long expectedGeneration) {
        try {
            long start = System.nanoTime();
            ByteBuffer file;
            if (key.equals(CHANGES)) {
                // Rewritten often, and Windows can't drop a mapped file until it is collected
                byte[] bytes = store.get(key);
                file = bytes == null ? null : ByteBuffer.wrap(bytes);
            } else {
                file = store.map(key);
            }
            if (file == null) {
                return Pack.EMPTY;
            }
            Pack pack = Pack.of(file, expectedGeneration);
            if (pack == null) {
                changes.incrementAndGet();
                return Pack.EMPTY;
            }
            CleanroomLog.boot()
                    .debug("Class cache read {} entries in {} ms", pack.count(),
                            (System.nanoTime() - start) / 1_000_000L);
            return pack;
        } catch (RuntimeException e) {
            CleanroomLog.boot().warn("The class cache starts empty, because it couldn't be read", e);
            changes.incrementAndGet();
            return Pack.EMPTY;
        }
    }

    private void report() {
        StringBuilder out = new StringBuilder("Probe compared each step's output with the last launch's:");
        probed.asMap().entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(each -> {
            Probed counts = each.getValue();
            List<String> differed = counts.differed.stream().sorted().toList();
            out.append("\n\t")
                    .append(differed.isEmpty() ? "stable  " : "UNSTABLE")
                    .append(' ')
                    .append(each.getKey())
                    .append(", ")
                    .append(differed.size())
                    .append(" of ")
                    .append(counts.compared.get())
                    .append(" differ");
            if (!differed.isEmpty()) {
                out.append(": ").append(differed.subList(0, Math.min(8, differed.size())));
            }
        });
        CleanroomLog.boot().info(out.toString());
    }

    record Stamp(int length, int crc32c, int crc32) { }

    private record Probed(AtomicInteger compared, ObjSet<String> differed) {

        Probed() {
            this(new AtomicInteger(), ObjSet.concurrent());
        }

    }

    record Key(String name, String segment) implements Named { }

    private record State(Pack base, Pack changes) { }

    /**
     * A stored file, looked up in place, so a warm launch keeps no object per class. A corrupt one throws a
     * {@link RuntimeException} from the read that runs into it.
     */
    static final class Pack {

        static final Pack EMPTY = new Pack();
        static final int HEADER_BYTES = 40;
        // Run, input length, CRC32C, CRC32, output offset, output length and mixin list, 4 bytes each
        static final int ROW = 28;
        static final int BLOCK_SHIFT = 4;
        static final int BLOCK = 1 << BLOCK_SHIFT;
        // Stand in for an output length when the steps changed nothing or the row is deleted
        static final int NO_OUTPUT = -1;
        static final int GONE = -2;

        final int size;

        private final ByteBuffer file;
        private final long generation;
        private final int names;
        private final int rowCount;
        private final String[] runs;
        private final Obj2IntMap<String> runIds = Obj2IntMap.create();
        private final int slots;
        private final int slotCount;
        private final int hashes;
        private final int blocks;
        private final int rowStarts;
        private final int rows;
        private final int pool;
        private final int mixins;
        private final int data;

        private Pack() {
            this.size = 0;
            this.file = ByteBuffer.allocate(0);
            this.generation = 0;
            this.names = 0;
            this.rowCount = 0;
            this.runs = new String[0];
            this.slots = this.slotCount = this.hashes = this.blocks = this.rowStarts = this.rows = 0;
            this.pool = this.mixins = this.data = 0;
        }

        private Pack(ByteBuffer file) {
            this.file = file;
            this.size = file.limit();
            this.names = file.getInt(4);
            this.generation = file.getLong(8);
            this.rowCount = file.getInt(16);
            this.slotCount = file.getInt(20);
            int runBytes = file.getInt(24);
            int poolBytes = file.getInt(28);
            int mixinBytes = file.getInt(32);
            int dataBytes = file.getInt(36);
            long blockCount = names + (long) BLOCK - 1 >>> BLOCK_SHIFT;
            // The header gives every section's size, so they must add up to the file's
            long expected = HEADER_BYTES + (long) runBytes + slotCount * 4L + names * 4L + blockCount * 4
                    + (names + 1L) * 4 + (long) rowCount * ROW + poolBytes + mixinBytes + dataBytes;
            if (names < 0
                    || rowCount < 0
                    || Integer.bitCount(slotCount) != 1
                    || slotCount <= names
                    || runBytes < 0
                    || poolBytes < 0
                    || mixinBytes < 0
                    || dataBytes < 0
                    || expected != size) {
                throw new IllegalStateException("The class cache holds " + size + " bytes, not " + expected);
            }
            // Sections sit in the order serialize writes them
            this.slots = HEADER_BYTES + runBytes;
            this.hashes = slots + slotCount * 4;
            this.blocks = hashes + names * 4;
            this.rowStarts = blocks + (int) blockCount * 4;
            this.rows = rowStarts + (names + 1) * 4;
            this.pool = rows + rowCount * ROW;
            this.mixins = pool + poolBytes;
            this.data = mixins + mixinBytes;
            byte[] header = new byte[runBytes];
            file.get(HEADER_BYTES, header);
            BytesReader in = new BytesReader(header);
            this.runs = in.list(BytesReader::text).toArray(String[]::new);
            in.expectEnd();
            for (int i = 0; i < runs.length; i++) {
                runIds.put(runs[i], i);
            }
        }

        /**
         * @return null when the file belongs to another base
         */
        static @Nullable Pack of(ByteBuffer file, @Nullable Long expectedGeneration) {
            file.order(ByteOrder.LITTLE_ENDIAN);
            if (file.limit() < HEADER_BYTES || file.getInt(0) != MAGIC) {
                throw new IllegalStateException("Not a class cache");
            }
            if (expectedGeneration != null && file.getLong(8) != expectedGeneration) {
                return null;
            }
            return new Pack(file);
        }

        /**
         * @return {@code name}'s UTF-8 bytes as one char each, which for ASCII is {@code name} itself
         */
        private static String bytes(String name) {
            for (int i = 0; i < name.length(); i++) {
                if (name.charAt(i) >= 0x80) {
                    return new String(name.getBytes(StandardCharsets.UTF_8), StandardCharsets.ISO_8859_1);
                }
            }
            return name;
        }

        long generation() {
            return generation;
        }

        int count() {
            return rowCount;
        }

        boolean contains(Key key) {
            return row(key) >= 0;
        }

        /**
         * Every row, decoded. Only writes need them all.
         */
        Map<Key, Entry> entries() {
            Map<Key, Entry> entries = HashMap.newHashMap(Math.max(16, rowCount));
            forEach((key, row) -> entries.put(key, entry(row)));
            return entries;
        }

        List<Key> keysOutside(ObjSet<String> used) {
            boolean[] outside = new boolean[runs.length];
            boolean any = false;
            for (int i = 0; i < runs.length; i++) {
                outside[i] = !used.contains(runs[i]);
                any |= outside[i];
            }
            if (!any) {
                return List.of();
            }
            List<Key> keys = new ArrayList<>();
            forEach((key, row) -> {
                if (outside[file.getInt(rows + row * ROW)]) {
                    keys.add(key);
                }
            });
            return keys;
        }

        int row(Key key) {
            return row(key.name, key.segment);
        }

        /**
         * @return -1 when the file has no row for the class and run
         */
        int row(String name, String segment) {
            int run = runIds.getOrDefault(segment, -1);
            int id = run < 0 ? -1 : id(name);
            if (id < 0) {
                return -1;
            }
            for (int row = file.getInt(rowStarts + id * 4), end = file.getInt(rowStarts + id * 4 + 4);
                    row < end;
                    row++) {
                if (file.getInt(rows + row * ROW) == run) {
                    return row;
                }
            }
            return -1;
        }

        /**
         * @return null when the row is deleted or stored for other input
         */
        @Nullable
        Entry entry(int row, Stamp input) {
            int at = rows + row * ROW;
            if (file.getInt(at + 20) == GONE
                    || file.getInt(at + 4) != input.length()
                    || file.getInt(at + 8) != input.crc32c()
                    || file.getInt(at + 12) != input.crc32()) {
                return null;
            }
            return decode(at, input);
        }

        private Entry entry(int row) {
            int at = rows + row * ROW;
            return file.getInt(at + 20) == GONE
                    ? DELETED
                    : decode(at, new Stamp(file.getInt(at + 4), file.getInt(at + 8), file.getInt(at + 12)));
        }

        private Entry decode(int at, Stamp input) {
            int offset = file.getInt(at + 16);
            int length = file.getInt(at + 20);
            int list = file.getInt(at + 24);
            List<String> applied = list < 0 ? List.of() : mixins(mixins + list);
            if (length == NO_OUTPUT) {
                return new Entry(input, applied, null, 0, 0);
            }
            Objects.checkFromIndexSize(offset, length, size - data);
            return new Entry(input, applied, file, data + offset, length);
        }

        private List<String> mixins(int at) {
            int count = varint(at);
            at = skip(at);
            Objects.checkIndex(count, data - at + 1);
            String[] list = new String[count];
            for (int i = 0; i < count; i++) {
                byte[] bytes = new byte[Objects.checkIndex(varint(at), data - at)];
                at = skip(at);
                file.get(at, bytes);
                at += bytes.length;
                list[i] = new String(bytes, StandardCharsets.UTF_8);
            }
            return List.of(list);
        }

        /**
         * A probe of the slot table, comparing names only where the hash matches.
         */
        private int id(String name) {
            if (names == 0) {
                return -1;
            }
            int hash = name.hashCode();
            String key = null;
            int mask = slotCount - 1;
            for (int slot = Hashing.mix(hash) & mask, probes = 0; probes <= mask; slot = slot + 1 & mask,probes++) {
                int id = file.getInt(slots + slot * 4) - 1;
                if (id < 0) {
                    break;
                }
                if (file.getInt(hashes + id * 4) == hash) {
                    if (key == null) {
                        key = bytes(name);
                    }
                    if (matches(id, key)) {
                        return id;
                    }
                }
            }
            return -1;
        }

        /**
         * Walks {@code id}'s block from its head. Each name keeps the bytes it matched of {@code key} while it shares
         * more than that with the one before, and compares its suffix from where it shares no more.
         */
        private boolean matches(int id, String key) {
            int at = pool + file.getInt(blocks + (id >>> BLOCK_SHIFT) * 4);
            int length = varint(at);
            at = skip(at);
            int matched = common(at, length, key, 0);
            at += length;
            for (int i = id & BLOCK - 1; i > 0; i--) {
                int shared = varint(at);
                at = skip(at);
                int suffix = varint(at);
                at = skip(at);
                if (shared <= matched) {
                    matched = shared + common(at, suffix, key, shared);
                }
                length = shared + suffix;
                at += suffix;
            }
            return matched == key.length() && length == key.length();
        }

        private int common(int at, int length, String key, int from) {
            int most = Math.min(length, key.length() - from);
            int same = 0;
            while (same < most && (file.get(at + same) & 0xFF) == key.charAt(from + same)) {
                same++;
            }
            return same;
        }

        /**
         * Decodes the names in order, and hands out each row with its key.
         */
        private void forEach(ObjIntConsumer<Key> consumer) {
            byte[] name = new byte[256];
            int at = pool;
            for (int id = 0; id < names; id++) {
                int shared = 0;
                if ((id & BLOCK - 1) != 0) {
                    shared = varint(at);
                    at = skip(at);
                }
                int suffix = Objects.checkIndex(varint(at), mixins - at);
                at = skip(at);
                if (shared + suffix > name.length) {
                    name = Arrays.copyOf(name, Math.max(name.length * 2, shared + suffix));
                }
                file.get(at, name, shared, suffix);
                at += suffix;
                String decoded = new String(name, 0, shared + suffix, StandardCharsets.UTF_8);
                for (int row = file.getInt(rowStarts + id * 4), end = file.getInt(rowStarts + id * 4 + 4);
                        row < end;
                        row++) {
                    consumer.accept(new Key(decoded, runs[file.getInt(rows + row * ROW)]), row);
                }
            }
        }

        private int varint(int at) {
            int value = 0;
            for (int shift = 0; shift < 35; shift += 7) {
                byte each = file.get(at++);
                value |= (each & 0x7F) << shift;
                if (each >= 0) {
                    return value;
                }
            }
            throw new IllegalStateException("A varint runs past 5 bytes at " + at);
        }

        private int skip(int at) {
            while (file.get(at++) < 0) {
                // Continuation bytes
            }
            return at;
        }

    }

    /**
     * @param file null when the steps left the input as it was, else the output is {@code length} bytes at
     *             {@code offset}
     */
    record Entry(Stamp input, List<String> mixins, @Nullable ByteBuffer file, int offset, int length) {

        Entry(Stamp input, List<String> mixins, @Nullable ByteBuffer output) {
            this(input, mixins, output, output == null ? 0 : output.position(),
                    output == null ? 0 : output.remaining());
        }

        byte[] output(byte[] input) {
            if (file == null) {
                return input;
            }
            byte[] bytes = new byte[length];
            file.get(offset, bytes);
            return bytes;
        }

    }

}
