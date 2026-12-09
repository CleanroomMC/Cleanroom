/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.bedrock;

import com.cleanroommc.cleanroom.util.ZipEntries;
import com.cleanroommc.vectra.internal.Hashing;

import org.jspecify.annotations.Nullable;

import java.io.Closeable;
import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * A jar mapped whole, with its central directory hashed by entry name. Lookups and reads take no lock and open no
 * stream, where {@link java.util.zip.ZipFile} synchronizes both and registers a cleaner for every stream.
 * <p>
 * Entry names hash as {@link String#hashCode}, so a lookup encodes its name only to compare it with an entry of the
 * same hash. A later entry of a duplicated name wins, as in {@code ZipFile}. Multi-release versions are not looked
 * up, since only classes have them.
 */
final class ZipIndex implements Closeable {

    private static final int CENTRAL_HEADER = 0x02014B50;
    private static final int LOCAL_HEADER = 0x04034B50;
    private static final int CENTRAL_SIZE = 46;
    private static final int LOCAL_SIZE = 30;
    private static final int STORED = 0;
    private static final int DEFLATED = 8;
    private static final long MASK_32 = 0xFFFFFFFFL;
    private static final long MISMATCH = -1;
    private static final long NOT_ASCII = -2;
    private static final ValueLayout.OfShort SHORT = ValueLayout.JAVA_SHORT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfInt INT = ValueLayout.JAVA_INT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfLong LONG = ValueLayout.JAVA_LONG_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final int RETAINED_INPUT = 1 << 20;
    /**
     * Slots a cache line apart, so threads don't contend on neighbouring ones
     */
    private static final int STRIDE = 16;
    /**
     * Idle decompressors, at most one for each that can run at once, so a thread that dies leaves no inflater behind.
     * A lock would serialize every read.
     */
    private static final AtomicReferenceArray<Decompressor> DECOMPRESSORS = new AtomicReferenceArray<>(Integer.highestOneBit(Runtime.getRuntime()
                                                    .availableProcessors()
                                            * 2
                                    - 1)
                    * STRIDE);

    private final Path path;
    private final Arena arena;
    private final MemorySegment zip;
    private final long shift;
    private final long directory;
    /**
     * Each entry's name hash over its central header's offset into the directory plus one, open-addressed and at most
     * half full, so a miss reads one slot
     */
    private final long[] slots;
    private final boolean signed;
    /**
     * Read lock guards lookups/reads; write lock drains readers before close unmaps
     */
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();

    private boolean closed;

    private ZipIndex(Path path, Arena arena, MemorySegment zip, long shift, long directory, long[] entries,
            int[] hashes, boolean signed) {
        this.path = path;
        this.signed = signed;
        this.arena = arena;
        this.zip = zip;
        this.shift = shift;
        this.directory = directory;
        this.slots = new long[Integer.highestOneBit(Math.max(1, entries.length)) << 2];
        int mask = slots.length - 1;
        for (int i = 0; i < entries.length; i++) {
            long entry = (long) hashes[i] << 32 | entries[i] - directory + 1;
            int slot = Hashing.mix(hashes[i]) & mask;
            while (slots[slot] != 0 && !sameName(slots[slot], entry)) {
                slot = slot + 1 & mask;
            }
            slots[slot] = entry;
        }
    }

    /**
     * @return null when the archive's central directory doesn't check out, so {@code ZipFile} reads it instead
     */
    static @Nullable ZipIndex open(Path path) throws IOException {
        try (FileChannel channel = FileChannel.open(path)) {
            long size = channel.size();
            long[] directory = Pack.directory(channel, size);
            if (directory == null) {
                return null;
            }
            Arena arena = Arena.ofShared();
            try {
                MemorySegment zip = channel.map(FileChannel.MapMode.READ_ONLY, 0, size, arena);
                ZipIndex index = index(path, arena, zip, directory[0], directory[1], directory[0] - directory[2]);
                if (index == null) {
                    arena.close();
                }
                return index;
            } catch (IOException | RuntimeException | Error e) {
                arena.close();
                throw e;
            }
        }
    }

    private static @Nullable ZipIndex index(Path path, Arena arena, MemorySegment zip, long start, long length,
            long shift) {
        if (length >= MASK_32) {
            return null;
        }
        int count = 0;
        long end = start + length;
        for (long at = start; at < end; at = next(zip, at)) {
            if (at + CENTRAL_SIZE > end || zip.get(INT, at) != CENTRAL_HEADER || next(zip, at) > end) {
                return null;
            }
            count++;
        }
        long[] entries = new long[count];
        int[] hashes = new int[count];
        boolean signed = false;
        long at = start;
        for (int i = 0; i < count; i++,at = next(zip, at)) {
            entries[i] = at;
            int nameLength = u16(zip, at + 28);
            hashes[i] = hash(zip, at + CENTRAL_SIZE, nameLength);
            // JarFile matches META-INF/*.SF in any case, and the shortest is 12 bytes
            byte first = nameLength == 0 ? 0 : zip.get(ValueLayout.JAVA_BYTE, at + CENTRAL_SIZE);
            if (!signed && nameLength >= 12 && (first == 'M' || first == 'm')) {
                String name = new String(zip.asSlice(at + CENTRAL_SIZE, nameLength).toArray(ValueLayout.JAVA_BYTE),
                        StandardCharsets.UTF_8).toUpperCase(Locale.ROOT);
                signed = name.startsWith("META-INF/") && name.endsWith(".SF");
            }
        }
        return new ZipIndex(path, arena, zip, shift, start, entries, hashes, signed);
    }

    private static long next(MemorySegment zip, long at) {
        return at + CENTRAL_SIZE + u16(zip, at + 28) + u16(zip, at + 30) + u16(zip, at + 32);
    }

    /**
     * An ASCII name's bytes are its chars, so their hash is its {@code String} hash.
     */
    private static int hash(MemorySegment zip, long at, int length) {
        int hash = 0;
        for (int i = 0; i < length; i++) {
            byte b = zip.get(ValueLayout.JAVA_BYTE, at + i);
            if (b < 0) {
                return new String(zip.asSlice(at, length).toArray(ValueLayout.JAVA_BYTE),
                        StandardCharsets.UTF_8).hashCode();
            }
            hash = 31 * hash + b;
        }
        return hash;
    }

    private static int u16(MemorySegment zip, long at) {
        return Short.toUnsignedInt(zip.get(SHORT, at));
    }

    private static long u32(MemorySegment zip, long at) {
        return zip.get(INT, at) & MASK_32;
    }

    /**
     * Each thread starts at its own slot, so it gets back the decompressor it last used.
     */
    private static Decompressor borrow() {
        int length = DECOMPRESSORS.length();
        int slot = (int) Thread.currentThread().threadId() * STRIDE;
        for (int i = 0; i < length; i += STRIDE) {
            int at = slot + i & length - 1;
            if (DECOMPRESSORS.getPlain(at) != null) {
                Decompressor idle = DECOMPRESSORS.getAndSet(at, null);
                if (idle != null) {
                    return idle;
                }
            }
        }
        return new Decompressor();
    }

    private static void giveBack(Decompressor decompressor) {
        int length = DECOMPRESSORS.length();
        int slot = (int) Thread.currentThread().threadId() * STRIDE;
        for (int i = 0; i < length; i += STRIDE) {
            if (DECOMPRESSORS.compareAndSet(slot + i & length - 1, null, decompressor)) {
                return;
            }
        }
        decompressor.inflater.end();
    }

    /**
     * Waits out lookups and reads in flight, so only one started after this fails.
     */
    @Override
    public void close() {
        lock.writeLock().lock();
        try {
            if (closed) {
                return;
            }
            closed = true;
            arena.close();
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Whether the jar holds a signature file, as {@code JarFile} finds one.
     */
    boolean signed() {
        return signed;
    }

    boolean has(String name) {
        return find(name) >= 0;
    }

    /**
     * @return null when the archive has no such entry
     * @throws IOException if the entry is encrypted, compressed some way other than deflate, over
     *                     {@link ZipEntries#MAX_BYTES}, or doesn't inflate to its declared size
     */
    byte @Nullable [] read(String name) throws IOException {
        long at = find(name);
        return at < 0 ? null : read(at, name);
    }

    /**
     * Reads the entry {@link #find} found at {@code at}.
     *
     * @param name the entry's name for errors
     * @throws IllegalStateException once closed
     */
    byte[] read(long at, Object name) throws IOException {
        enter();
        try {
            return readEntry(at, name, null);
        } finally {
            lock.readLock().unlock();
        }
    }

    /**
     * {@link #read(long, Object)} into the scanner's reusable buffer.
     */
    void read(long at, Object name, ClassBytesScanner into) throws IOException {
        enter();
        try {
            readEntry(at, name, into);
        } finally {
            lock.readLock().unlock();
        }
    }

    /**
     * @return the entry's central header, or -1 when there is none
     * @throws IllegalStateException once closed, as {@code ZipFile} throws
     */
    long find(String name) {
        enter();
        try {
            return lookup(name);
        } finally {
            lock.readLock().unlock();
        }
    }

    /**
     * {@link #find(String)} for {@code name} without building it.
     */
    long find(AssetName name) {
        enter();
        try {
            return lookup(name);
        } finally {
            lock.readLock().unlock();
        }
    }

    /**
     * @param into takes the entry in its buffer, or null for an array of the entry's size
     */
    private byte[] readEntry(long at, Object name, @Nullable ClassBytesScanner into) throws IOException {
        // Header
        int flags = u16(zip, at + 8);
        int method = u16(zip, at + 10);
        long compressed = u32(zip, at + 20);
        long size = u32(zip, at + 24);
        long local = u32(zip, at + 42);
        if (compressed == MASK_32 || size == MASK_32 || local == MASK_32) {
            long extra = at + CENTRAL_SIZE + u16(zip, at + 28);
            long extraEnd = extra + u16(zip, at + 30);
            while (extra + 4 <= extraEnd) {
                int id = u16(zip, extra);
                int fieldSize = u16(zip, extra + 2);
                if (id == 1) {
                    // The zip64 field holds only the values its header left at their maximum, in this order
                    long value = extra + 4;
                    long fieldEnd = value + fieldSize;
                    if (fieldEnd > extraEnd) {
                        throw new IOException(path + "!/" + name + " has a Zip64 field past its extra data");
                    }
                    if (size == MASK_32) {
                        size = zip64(value, fieldEnd, name);
                        value += 8;
                    }
                    if (compressed == MASK_32) {
                        compressed = zip64(value, fieldEnd, name);
                        value += 8;
                    }
                    if (local == MASK_32) {
                        local = zip64(value, fieldEnd, name);
                    }
                    break;
                }
                extra += 4 + fieldSize;
            }
        }
        if ((flags & 1) != 0) {
            throw new IOException(path + "!/" + name + " is encrypted");
        }
        if (size < 0 || compressed < 0 || local < 0) {
            throw new IOException(path + "!/" + name + " declares a negative size or offset");
        }
        if (size > ZipEntries.MAX_BYTES || compressed > ZipEntries.MAX_BYTES) {
            throw new IOException(path + "!/" + name + " declares " + Math.max(size, compressed) + " bytes, over the "
                            + ZipEntries.MAX_BYTES + " byte limit");
        }
        // Bytes put in front of the archive move every offset it records
        local += shift;
        if (local < 0 || local + LOCAL_SIZE > zip.byteSize() || zip.get(INT, local) != LOCAL_HEADER) {
            throw new IOException(path + "!/" + name + " has no local header where its central header says");
        }
        // The local header has its own name and extra lengths, which can differ from the central ones
        long data = local + LOCAL_SIZE + u16(zip, local + 26) + u16(zip, local + 28);
        if (data + compressed > zip.byteSize()) {
            throw new IOException(path + "!/" + name + " runs past the end of the archive");
        }
        return switch (method) {
            case STORED -> {
                if (compressed != size) {
                    throw new IOException(path + "!/" + name + " is stored as " + compressed + " bytes, not its "
                                    + size);
                }
                byte[] bytes = into == null ? new byte[(int) size] : into.buffer((int) size);
                MemorySegment.copy(zip, ValueLayout.JAVA_BYTE, data, bytes, 0, (int) size);
                yield bytes;
            }
            case DEFLATED ->
                    inflate(name, data, (int) compressed, into == null ? new byte[(int) size] : into.buffer((int) size),
                            (int) size);
            default -> throw new IOException(path + "!/" + name + " is compressed by unknown method " + method);
        };
    }

    private long zip64(long at, long end, Object name) throws IOException {
        if (at + 8 > end) {
            throw new IOException(path + "!/" + name + " has a Zip64 field too short for the values it replaces");
        }
        return zip.get(LONG, at);
    }

    private long lookup(String name) {
        int hash = name.hashCode();
        int mask = slots.length - 1;
        byte[] key = null;
        for (int slot = Hashing.mix(hash) & mask;; slot = slot + 1 & mask) {
            long entry = slots[slot];
            if (entry == 0) {
                return -1;
            }
            if ((int) (entry >>> 32) == hash) {
                if (key == null) {
                    key = name.getBytes(StandardCharsets.UTF_8);
                }
                long at = header(entry);
                if (u16(zip, at + 28) == key.length
                        && MemorySegment.mismatch(zip, at + CENTRAL_SIZE, at + CENTRAL_SIZE + key.length,
                                        MemorySegment.ofArray(key), 0, key.length)
                                < 0) {
                    return at;
                }
            }
        }
    }

    private long lookup(AssetName name) {
        int hash = name.hashCode();
        int mask = slots.length - 1;
        for (int slot = Hashing.mix(hash) & mask;; slot = slot + 1 & mask) {
            long entry = slots[slot];
            if (entry == 0) {
                return -1;
            }
            if ((int) (entry >>> 32) == hash && sameName(header(entry), name)) {
                return header(entry);
            }
        }
    }

    /**
     * Inflates from a heap copy, so native code never reads the mapping while a reload unmaps it.
     */
    private byte[] inflate(Object name, long data, int compressed, byte[] bytes, int size) throws IOException {
        Decompressor decompressor = borrow();
        try {
            byte[] input = decompressor.input(compressed);
            MemorySegment.copy(zip, ValueLayout.JAVA_BYTE, data, input, 0, compressed);
            Inflater inflater = decompressor.inflater;
            inflater.reset();
            inflater.setInput(input, 0, compressed);
            int read = 0;
            while (read < size) {
                int inflated = inflater.inflate(bytes, read, size - read);
                if (inflated == 0 && (inflater.finished() || inflater.needsInput() || inflater.needsDictionary())) {
                    break;
                }
                read += inflated;
            }
            // One more read finds data past the declared size
            if (read != size || !inflater.finished() && inflater.inflate(decompressor.probe) != 0) {
                throw new IOException(path + "!/" + name + " does not inflate to its declared " + size + " bytes");
            }
        } catch (DataFormatException e) {
            throw new IOException(path + "!/" + name + " does not inflate", e);
        } finally {
            giveBack(decompressor);
        }
        return bytes;
    }

    private boolean sameName(long at, AssetName name) {
        long start = at + CENTRAL_SIZE;
        long end = start + u16(zip, at + 28);
        long next = match(start, end, AssetName.PREFIX);
        next = match(next, end, name.namespace);
        next = match(next, end, "/");
        next = match(next, end, name.path);
        if (next == NOT_ASCII) {
            byte[] key = name.toString().getBytes(StandardCharsets.UTF_8);
            return key.length == end - start
                    && MemorySegment.mismatch(zip, start, end, MemorySegment.ofArray(key), 0, key.length) < 0;
        }
        return next == end;
    }

    private boolean sameName(long a, long b) {
        if ((int) (a >>> 32) != (int) (b >>> 32)) {
            return false;
        }
        long first = header(a);
        long second = header(b);
        int length = u16(zip, first + 28);
        return length == u16(zip, second + 28)
                && MemorySegment.mismatch(zip, first + CENTRAL_SIZE, first + CENTRAL_SIZE + length, zip,
                                second + CENTRAL_SIZE, second + CENTRAL_SIZE + length)
                        < 0;
    }

    /**
     * @return where the name continues after {@code part}, {@link #MISMATCH}, or {@link #NOT_ASCII} when {@code part}
     *     needs encoding to compare
     */
    private long match(long at, long end, String part) {
        if (at < 0) {
            return at;
        }
        for (int i = 0; i < part.length(); i++) {
            char c = part.charAt(i);
            if (c >= 0x80) {
                return NOT_ASCII;
            }
            if (at == end || zip.get(ValueLayout.JAVA_BYTE, at++) != c) {
                return MISMATCH;
            }
        }
        return at;
    }

    private void enter() {
        lock.readLock().lock();
        if (closed) {
            lock.readLock().unlock();
            throw new IllegalStateException(path + " is closed");
        }
    }

    private long header(long entry) {
        return directory + (entry & MASK_32) - 1;
    }

    private static final class Decompressor {

        final Inflater inflater = new Inflater(true);
        final byte[] probe = new byte[1];

        private byte[] input = new byte[1 << 14];

        byte[] input(int size) {
            if (size <= input.length) {
                return input;
            }
            byte[] larger = new byte[Math.max(size, input.length * 2)];
            if (larger.length <= RETAINED_INPUT) {
                input = larger;
            }
            return larger;
        }

    }

}
