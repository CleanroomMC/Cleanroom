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

import com.cleanroommc.cleanroom.util.BytesReader;
import com.cleanroommc.cleanroom.util.BytesWriter;
import com.cleanroommc.vectra.api.queue.objs.ObjPriorityQueue;
import com.cleanroommc.vectra.internal.Hashing;

import org.jspecify.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.RandomAccess;
import java.util.Spliterator;
import java.util.Spliterators;

/**
 * Distinct strings in {@link String#compareTo} order, front-coded in blocks of 16. Each string after a block's first
 * stores only the bytes it shares with the one before and its new suffix, so shared package prefixes are stored once.
 * Each char is encoded on its own, as class files do, so a string literal keeps a surrogate that has no pair.
 * <p>
 * A string becomes a {@code String} only when it is asked for, decoded from its block's head.
 */
public final class NamePool extends AbstractList<String> implements RandomAccess {

    static final NamePool EMPTY = new Builder().build();

    private static final int BLOCK = 16;

    private final byte[] data;
    private final int[] blocks;
    private final int size;

    private volatile @Nullable Hashes hashes;
    // Lookups answered by search, so a pool asked a few times never pays for its table
    // Races only shift the count
    private int searches;

    private NamePool(byte[] data, int[] blocks, int size) {
        this.data = data;
        this.blocks = blocks;
        this.size = size;
    }

    /**
     * @param sorted in {@link String#compareTo} order, equal neighbours are stored once
     */
    public static NamePool of(Iterable<String> sorted) {
        Builder builder = new Builder();
        sorted.forEach(builder::add);
        return builder.build();
    }

    /**
     * A k-way merge of sorted pools.
     *
     * @param maps filled with each pool's index-to-merged-index map, one per pool
     */
    static NamePool merge(List<NamePool> pools, int[][] maps) {
        Builder builder = new Builder();
        ObjPriorityQueue<Cursor> queue = ObjPriorityQueue.create(Comparator.comparing(Cursor::string)
                        .thenComparingInt(cursor -> cursor.pool));
        for (int i = 0; i < pools.size(); i++) {
            NamePool pool = pools.get(i);
            maps[i] = new int[pool.size];
            if (pool.size > 0) {
                queue.add(pool.new Cursor(0, i));
            }
        }
        while (!queue.isEmpty()) {
            Cursor cursor = queue.removeFirst();
            builder.add(cursor.string());
            // The builder skips repeats, so a name in two pools gets one index
            maps[cursor.pool][cursor.index] = builder.size - 1;
            if (cursor.next()) {
                queue.add(cursor);
            }
        }
        return builder.build();
    }

    static NamePool read(BytesReader in) {
        int size = in.varUnsignedInt();
        int[] blocks = in.ints();
        return new NamePool(in.bytes(), blocks, size);
    }

    private static byte[] encode(String string) {
        if (ascii(string)) {
            return string.getBytes(StandardCharsets.ISO_8859_1);
        }
        byte[] out = new byte[string.length() * 3];
        int length = 0;
        for (int i = 0; i < string.length(); i++) {
            char c = string.charAt(i);
            if (c < 0x80) {
                out[length++] = (byte) c;
            } else if (c < 0x800) {
                out[length++] = (byte) (0xC0 | c >> 6);
                out[length++] = (byte) (0x80 | c & 0x3F);
            } else {
                out[length++] = (byte) (0xE0 | c >> 12);
                out[length++] = (byte) (0x80 | c >> 6 & 0x3F);
                out[length++] = (byte) (0x80 | c & 0x3F);
            }
        }
        return Arrays.copyOf(out, length);
    }

    private static boolean ascii(String string) {
        for (int i = 0; i < string.length(); i++) {
            if (string.charAt(i) >= 0x80) {
                return false;
            }
        }
        return true;
    }

    @Override
    public int size() {
        return size;
    }

    @Override
    public String get(int index) {
        if (index < 0 || index >= size) {
            throw new IndexOutOfBoundsException(index);
        }
        return new Cursor(index, 0).string();
    }

    /**
     * Searches the blocks, then looks {@code value}'s {@link String#hashCode} up in a table built once the pool has
     * been asked often enough to repay it.
     */
    @Override
    public int indexOf(Object value) {
        if (!(value instanceof String string)) {
            return -1;
        }
        if (hashes == null && searches < size >>> 4 && ascii(string)) {
            searches++;
            return search(string);
        }
        int hash = string.hashCode();
        Hashes hashes = hashes();
        int mask = hashes.slots.length - 1;
        for (int slot = Hashing.mix(hash) & mask;; slot = slot + 1 & mask) {
            int index = hashes.slots[slot] - 1;
            if (index < 0) {
                return -1;
            }
            if (hashes.of[index] == hash && matches(index, string)) {
                return index;
            }
        }
    }

    @Override
    public int lastIndexOf(Object value) {
        return indexOf(value);
    }

    @Override
    public boolean contains(Object value) {
        return indexOf(value) >= 0;
    }

    /**
     * Decodes each string from the one before, where {@link #get} starts over at the block's head.
     */
    @Override
    public Iterator<String> iterator() {
        return size == 0 ? Collections.emptyIterator() : new Range(0, size).iterator();
    }

    @Override
    public Spliterator<String> spliterator() {
        return Spliterators.spliterator(iterator(), size,
                Spliterator.ORDERED | Spliterator.DISTINCT | Spliterator.NONNULL);
    }

    /**
     * Whether any name starts with {@code prefix}.
     */
    public boolean holdsUnder(String prefix) {
        int first = lowerBound(prefix);
        return first < size && get(first).startsWith(prefix);
    }

    /**
     * Every string starting with {@code prefix}, in order.
     */
    public List<String> under(String prefix) {
        int from = lowerBound(prefix);
        int to = Math.max(from, lowerBound(prefix + Character.MAX_VALUE));
        return from >= to ? List.of() : new Range(from, to);
    }

    /**
     * The directories directly under {@code dir} that hold a name, in order, the root's when it is empty.
     */
    public List<String> directories(String dir) {
        String prefix = dir.isEmpty() ? "" : dir + '/';
        List<String> out = new ArrayList<>();
        int i = lowerBound(prefix);
        while (i < size) {
            String name = get(i);
            if (!name.startsWith(prefix)) {
                break;
            }
            int end = name.indexOf('/', prefix.length());
            if (end < 0) {
                i++;
                continue;
            }
            String child = name.substring(prefix.length(), end);
            out.add(child);

            // '0' follows '/', so this skips every name under the child
            i = lowerBound(prefix + child + '0');
        }
        return out;
    }

    /**
     * @return whether the name at {@code index} is {@code key}, without decoding it
     */
    public boolean matches(int index, String key) {
        return matches(index, key, key.length());
    }

    /**
     * A byte only equals a char when both are ASCII, so a key that matches throughout is the name, without encoding it.
     *
     * @return whether the name at {@code index} is the first {@code end} chars of {@code key}
     */
    public boolean matches(int index, String key, int end) {
        if (unmatched(blocks[index / BLOCK], true, index % BLOCK, key, end) == 0) {
            return true;
        }
        for (int i = 0; i < end; i++) {
            if (key.charAt(i) >= 0x80) {
                String name = get(index);
                return name.length() == end && key.startsWith(name);
            }
        }
        return false;
    }

    /**
     * The index of the first string not below {@code value}, or {@link #size()} when there is none.
     */
    int lowerBound(String value) {
        // Each char is encoded on its own, so the encoded bytes sort as the chars do
        byte[] key = encode(value);
        int low = 0;
        int high = blocks.length - 1;
        int block = -1;
        while (low <= high) {
            int mid = low + high >>> 1;
            int at = blocks[mid];
            int length = varint(at);
            at = skip(at);
            if (Arrays.compareUnsigned(data, at, at + length, key, 0, key.length) <= 0) {
                block = mid;
                low = mid + 1;
            } else {
                high = mid - 1;
            }
        }
        if (block < 0) {
            return 0;
        }
        Cursor cursor = new Cursor(block * BLOCK, 0);
        do {
            if (Arrays.compareUnsigned(cursor.buffer, 0, cursor.length, key, 0, key.length) >= 0) {
                return cursor.index;
            }
        } while (cursor.index % BLOCK != BLOCK - 1 && cursor.next());
        return Math.min(size, (block + 1) * BLOCK);
    }

    void write(BytesWriter out) {
        out.varUnsignedInt(size).ints(blocks).bytes(data);
    }

    /**
     * Finds an ASCII {@code key}, by bytes. A byte past ASCII stands for a char past every char of the key, so it
     * sorts after the key as its char does.
     */
    private int search(String key) {
        int low = 0;
        int high = blocks.length - 1;
        int block = -1;
        while (low <= high) {
            int mid = low + high >>> 1;
            int at = blocks[mid];
            int length = varint(at);
            at = skip(at);
            int common = common(at, length, key, 0);
            // Whether the block's first name sorts after the key
            boolean after = common == key.length()
                    ? length > common
                    : common < length && (data[at + common] < 0 || data[at + common] > key.charAt(common));
            if (after) {
                high = mid - 1;
            } else {
                block = mid;
                low = mid + 1;
            }
        }
        if (block < 0) {
            return -1;
        }
        int at = blocks[block];
        int length = varint(at);
        at = skip(at);
        int matched = common(at, length, key, 0);
        if (matched == key.length() && length == matched) {
            return block * BLOCK;
        }
        at += length;
        for (int index = block * BLOCK + 1, end = Math.min(size, (block + 1) * BLOCK); index < end; index++) {
            int shared = varint(at);
            at = skip(at);
            int suffix = varint(at);
            at = skip(at);
            // Sharing less than the key matched means sorting past the key, sharing more means still before it
            if (shared < matched) {
                return -1;
            }
            if (shared == matched) {
                matched += common(at, suffix, key, shared);
                if (matched == key.length() && shared + suffix == matched) {
                    return index;
                }
            }
            at += suffix;
        }
        return -1;
    }

    private Hashes hashes() {
        Hashes hashes = this.hashes;
        if (hashes == null) {
            this.hashes = hashes = new Hashes();
        }
        return hashes;
    }

    /**
     * Compares the name {@code ahead} entries after the one at {@code at} backwards through its shared prefixes. Each
     * character is checked once.
     *
     * @return how many leading chars the entries before this one still have to check, or -1 on a mismatch
     */
    private int unmatched(int at, boolean head, int ahead, String key, int end) {
        int shared = 0;
        if (!head) {
            shared = varint(at);
            at = skip(at);
        }
        int suffix = varint(at);
        at = skip(at);
        int unchecked;
        if (ahead == 0) {
            unchecked = shared + suffix == end ? end : -1;
        } else {
            unchecked = unmatched(at + suffix, false, ahead - 1, key, end);
        }
        if (unchecked <= shared) {
            return unchecked;
        }
        for (int i = shared; i < unchecked; i++) {
            if (data[at + i - shared] != key.charAt(i)) {
                return -1;
            }
        }
        return shared;
    }

    /**
     * How many of the {@code length} bytes at {@code at} equal {@code key}'s chars from {@code from}.
     */
    private int common(int at, int length, String key, int from) {
        int limit = Math.min(length, key.length() - from);
        int common = 0;
        while (common < limit && data[at + common] == key.charAt(from + common)) {
            common++;
        }
        return common;
    }

    // 7 bits per byte, lowest first, where a set top bit means another byte follows
    private int varint(int at) {
        int value = 0;
        for (int shift = 0;; shift += 7) {
            byte b = data[at++];
            value |= (b & 0x7F) << shift;
            if (b >= 0) {
                return value;
            }
        }
    }

    private int skip(int at) {
        while (data[at++] < 0) {
            // Continuation bytes
        }
        return at;
    }

    static final class Builder {

        private final BytesWriter data = new BytesWriter();

        private int[] blocks = new int[16];
        private byte[] previous = new byte[0];
        private String last;
        private int size;

        /**
         * @throws IllegalArgumentException when {@code value} sorts before the last string added
         */
        void add(String value) {
            if (last != null) {
                int order = last.compareTo(value);
                if (order == 0) {
                    return;
                }
                if (order > 0) {
                    throw new IllegalArgumentException("'" + value + "' sorts before '" + last + "'");
                }
            }
            byte[] bytes = encode(value);
            if (size % BLOCK == 0) {
                if (size / BLOCK == blocks.length) {
                    blocks = Arrays.copyOf(blocks, blocks.length * 2);
                }
                blocks[size / BLOCK] = data.size();
                data.varUnsignedInt(bytes.length);
                data.raw(bytes, 0, bytes.length);
            } else {
                int shared = Arrays.mismatch(previous, bytes);
                shared = shared < 0 ? bytes.length : shared;
                data.varUnsignedInt(shared);
                data.varUnsignedInt(bytes.length - shared);
                data.raw(bytes, shared, bytes.length - shared);
            }
            previous = bytes;
            last = value;
            size++;
        }

        NamePool build() {
            return new NamePool(data.toArray(), Arrays.copyOf(blocks, (size + BLOCK - 1) / BLOCK), size);
        }

    }

    /**
     * Every string's {@link String#hashCode}, and an open-addressed table of indices plus one, at most two thirds full.
     */
    private final class Hashes {

        final int[] of = new int[size];
        final int[] slots = new int[Integer.highestOneBit(Math.max(1, size + (size >> 1))) << 1];

        Hashes() {
            int mask = slots.length - 1;
            // Hashes of the current name's first n bytes, so a shared prefix is hashed once
            int[] prefix = new int[65];
            // How many leading bytes of the name before are ASCII
            int asciiUpTo = 0;
            int at = 0;
            for (int index = 0; index < size; index++) {
                int shared = 0;
                if (index % BLOCK == 0) {
                    at = blocks[index / BLOCK];
                } else {
                    shared = varint(at);
                    at = skip(at);
                }
                int suffix = varint(at);
                at = skip(at);
                if (shared + suffix >= prefix.length) {
                    prefix = Arrays.copyOf(prefix, Math.max(prefix.length * 2, shared + suffix + 1));
                }
                // An ASCII string's bytes are its chars, so their hash is its String hash
                int hash = prefix[shared];
                int ascii = Math.min(shared, asciiUpTo);
                for (int i = 0; i < suffix; i++) {
                    byte b = data[at + i];
                    hash = 31 * hash + b;
                    prefix[shared + i + 1] = hash;
                    if (b >= 0 && ascii == shared + i) {
                        ascii++;
                    }
                }
                asciiUpTo = ascii;
                if (ascii < shared + suffix) {
                    hash = new Cursor(index, 0).string().hashCode();
                }
                at += suffix;
                of[index] = hash;
                int slot = Hashing.mix(hash) & mask;
                while (slots[slot] != 0) {
                    slot = slot + 1 & mask;
                }
                slots[slot] = index + 1;
            }
        }

    }

    /**
     * Walks forward from a string, decoding each one from the one before.
     */
    private final class Cursor {

        private final int pool;

        private byte[] buffer = new byte[64];
        private int at;
        private int length;
        private int index;
        private String string;

        Cursor(int index, int pool) {
            this.pool = pool;
            this.index = index - index % BLOCK;
            this.at = blocks[index / BLOCK];
            decode();
            while (this.index < index) {
                this.index++;
                decode();
            }
        }

        String string() {
            if (string == null) {
                string = ClassBytesScanner.decode(buffer, 0, length);
            }
            return string;
        }

        boolean next() {
            if (++index >= size) {
                return false;
            }
            decode();
            return true;
        }

        private void decode() {
            int shared = 0;
            if (index % BLOCK != 0) {
                shared = varint(at);
                at = skip(at);
            }
            int suffix = varint(at);
            at = skip(at);
            length = shared + suffix;
            if (length > buffer.length) {
                buffer = Arrays.copyOf(buffer, Math.max(buffer.length * 2, length));
            }
            // The buffer still holds the shared bytes of the name before
            System.arraycopy(data, at, buffer, shared, suffix);
            at += suffix;
            string = null;
        }

    }

    private final class Range extends AbstractList<String> implements RandomAccess {

        private final int from;
        private final int to;

        Range(int from, int to) {
            this.from = from;
            this.to = to;
        }

        @Override
        public int size() {
            return to - from;
        }

        @Override
        public String get(int index) {
            Objects.checkIndex(index, to - from);
            return NamePool.this.get(from + index);
        }

        @Override
        public Iterator<String> iterator() {
            return new Iterator<>() {

                private final Cursor cursor = new Cursor(from, 0);

                private int remaining = to - from;
                private boolean first = true;

                @Override
                public boolean hasNext() {
                    return remaining > 0;
                }

                @Override
                public String next() {
                    if (remaining <= 0) {
                        throw new NoSuchElementException();
                    }
                    remaining--;
                    if (first) {
                        first = false;
                        return cursor.string();
                    }
                    cursor.next();
                    return cursor.string();
                }

            };
        }

    }

}
