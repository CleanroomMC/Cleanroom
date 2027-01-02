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

import com.cleanroommc.cleanroom.boot.bedrock.SourceScan.Key;
import com.cleanroommc.cleanroom.cache.Cache;
import com.cleanroommc.cleanroom.util.BytesReader;
import com.cleanroommc.cleanroom.util.BytesWriter;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.vectra.api.map.objs.Obj2IntMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.CodeSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.CRC32;

/**
 * The persisted index, one file per instance. It holds every source's part under its {@link Key}, and the merged pools
 * of the last freeze.
 * <ul>
 *     <li>A source whose key matches loads from its part, without reading its archive.</li>
 *     <li>When the frozen sources match too, freeze binds them to the stored pools and merges nothing.</li>
 *     <li>A part's own pools are decoded only when freeze has to merge them again.</li>
 * </ul>
 * It is stored through {@link Cache}, which writes it atomically and verifies it. The whole file is dropped when its
 * format or Cleanroom's build changes. Facets and code indexes are dropped when the
 * readers or index parts change, see {@link #readers()}, or an instance input a reader names, see
 * {@link #instance()}.
 */
final class Pack {

    static final String FILE = "index.pack";

    private static final int MAGIC = 0x42445258;
    private static final int FORMAT = 5;
    private static final int TAIL = 22 + 0xFFFF;
    private static final int END_OF_DIRECTORY = 0x06054B50;
    private static final int ZIP64_END_OF_DIRECTORY = 0x06064B50;
    private static final int ZIP64_LOCATOR = 0x07064B50;
    private static final int CENTRAL_HEADER = 0x02014B50;
    private static final int CHUNK = 1 << 16;

    private final String readers;
    private final String instance;
    private final String provided;
    private final CodeIndex.@Nullable Pools pools;
    private final Obj2ObjMap<Key, Part> parts;
    private final List<Key> frozen;
    private final Obj2ObjMap<String, Key> keys = Obj2ObjMap.create();

    private byte @Nullable [] bytes;

    private Pack(byte[] bytes, String readers, String instance, String provided, CodeIndex.@Nullable Pools pools,
            Obj2ObjMap<Key, Part> parts, List<Key> frozen) {
        this.bytes = bytes;
        this.readers = readers;
        this.instance = instance;
        this.provided = provided;
        this.pools = pools;
        this.parts = parts;
        this.frozen = frozen;
        parts.keyStream().forEach(key -> keys.put(key.path(), key));
    }

    /**
     * A file whose size and modification time still match a stored key keeps that key, without reading its central
     * directory again.
     *
     * @param known the pack read this launch, or null to read every archive
     * @return null for directories, which always rescan, or when the archive can't be read
     */
    static @Nullable Key key(Source source, @Nullable Pack known) {
        Path path = source.path();
        if (!source.rest().isEmpty() || Files.isDirectory(path)) {
            return null;
        }
        try {
            BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class);
            Key stored = known == null ? null : known.keys.get(path.toString());
            if (stored != null
                    && stored.size() == attributes.size()
                    && stored.modified() == attributes.lastModifiedTime().toMillis()) {
                return stored;
            }
            return key(path, attributes.lastModifiedTime().toMillis());
        } catch (IOException e) {
            CleanroomLog.bedrock().debug("Not persisting {}, because it couldn't be keyed", path, e);
            return null;
        }
    }

    static Key key(Path path, long modified) throws IOException {
        try (FileChannel channel = FileChannel.open(path)) {
            long size = channel.size();
            CRC32 crc = new CRC32();
            long[] directory = directory(channel, size);

            // An archive without a central directory to find keys by all of its bytes
            long from = directory == null ? 0 : directory[0];
            long length = directory == null ? size : directory[1];
            for (long at = from; at < from + length; at += CHUNK) {
                crc.update(read(channel, at, (int) Math.min(CHUNK, from + length - at)));
            }
            return new Key(path.toString(), size, modified, crc.getValue());
        }
    }

    /**
     * The file format and Cleanroom's build, keyed like a source. A dev workspace's build can't be keyed this way, and
     * persists only when asked to.
     */
    static String build() {
        CodeSource source = Pack.class.getProtectionDomain().getCodeSource();
        if (source == null) {
            return FORMAT + " unknown";
        }
        try {
            Key key = key(new Source(Path.of(source.getLocation().toURI()), Source.Origin.GAME), null);
            // Multi-release jars index the classes of every release up to the running one
            return FORMAT + " java " + Runtime.version().feature() + " "
                    + (key == null ? "development" : key.size() + " " + key.modified() + " " + key.crc());
        } catch (URISyntaxException | IllegalArgumentException e) {
            return FORMAT + " unknown";
        }
    }

    /**
     * Every reader's id and version, and the parts the code index records.
     */
    static String readers(List<SourceDigestService> readers, Set<IndexPart> parts) {
        StringBuilder out = new StringBuilder();
        readers.forEach(reader -> out.append(reader.id()).append('@').append(reader.version()).append(' '));
        return out.append(parts.stream().sorted().toList()).toString();
    }

    /**
     * @return null when there is none, or it was written by another format or build, or can't be read
     */
    static @Nullable Pack read(Cache cache, String build) {
        Path file;
        try {
            file = cache.existing(FILE);
        } catch (IOException e) {
            CleanroomLog.bedrock().debug("No persisted index to load", e);
            return null;
        }
        if (file == null) {
            return null;
        }
        try {
            byte[] bytes = Files.readAllBytes(file);
            BytesReader in = new BytesReader(bytes);
            if (in.int32() != MAGIC || !in.text().equals(build)) {
                CleanroomLog.bedrock()
                        .info("Dropping the persisted index, because another build of Cleanroom wrote it");
                return null;
            }
            String readers = in.text();
            String instance = in.text();
            String provided = in.text();
            CodeIndex.Pools pools = in.nullable(CodeIndex.Pools::read);
            List<Key> keys = new ArrayList<>();
            Obj2ObjMap<Key, Part> parts = Obj2ObjMap.create();
            for (int i = in.varUnsignedInt(); i > 0; i--) {
                Key key = new Key(in.text(), in.varUnsignedLong(), in.varSignedLong(), in.varUnsignedLong());
                int warm = in.position();
                in.section();
                int local = in.position();
                in.section();
                CodeIndex.Ids ids = in.nullable(CodeIndex.Ids::read);
                int digested = -1;
                if (in.booleanValue()) {
                    digested = in.position();
                    in.section();
                }
                parts.put(key, new Part(warm, local, ids, digested));
                keys.add(key);
            }
            List<Key> frozen = in.list(from -> keys.get(from.varUnsignedInt()));
            in.expectEnd();
            return new Pack(bytes, readers, instance, provided, pools, parts, frozen);
        } catch (IOException | RuntimeException e) {
            CleanroomLog.bedrock().warn("Dropping the persisted index {}, because it can't be read", file, e);
            return null;
        }
    }

    private static ByteBuffer read(FileChannel channel, long position, int length) throws IOException {
        ByteBuffer buffer = ByteBuffer.allocate(length);
        while (buffer.hasRemaining()) {
            if (channel.read(buffer, position + buffer.position()) < 0) {
                throw new IOException("Unexpected end of file");
            }
        }
        return buffer.flip();
    }

    /**
     * A launch that dies part way leaves the previous pack, because {@link Cache} writes atomically.
     *
     * @param provided the provided readers' signature, see {@link #provided()}
     * @param scans    every source with a key that was read, including those Select dropped
     * @param digested what the provided readers attached to each source, by its key
     * @param sources  the frozen sources in freeze order
     * @param frozen  the pools and ids {@code sources} resolve through, null with no {@code sources}
     */
    static void write(Cache cache, String build, String readers, String instance, String provided,
            List<SourceScan> scans, Obj2ObjMap<Key, Map<String, SourceScan.Facet>> digested, List<SourceScan> sources,
            CodeIndex.@Nullable Frozen frozen) throws IOException {
        // Parents that nest the same jar each hold a scan of it under one key
        ObjSet<Key> keys = ObjSet.create();
        List<SourceScan> stored = scans.stream().filter(scan -> scan.key() != null && keys.add(scan.key())).toList();
        boolean merged = !sources.isEmpty() && sources.stream().allMatch(scan -> scan.key() != null);
        Obj2IntMap<Key> frozenAt = Obj2IntMap.create(sources.size());
        if (merged) {
            for (int i = 0; i < sources.size(); i++) {
                frozenAt.put(sources.get(i).key(), i);
            }
        }
        BytesWriter out = new BytesWriter(1 << 20)
                .int32(MAGIC)
                .text(build)
                .text(readers)
                .text(instance)
                .text(provided)
                .nullable(merged ? frozen.pools() : null, (to, pools) -> pools.write(to));
        Obj2IntMap<Key> indexes = Obj2IntMap.create(stored.size());
        out.varUnsignedInt(stored.size());
        for (SourceScan scan : stored) {
            Key key = scan.key();
            indexes.put(key, indexes.size());
            int at = merged ? frozenAt.getOrDefault(key, -1) : -1;
            out.text(key.path())
                    .varUnsignedLong(key.size())
                    .varSignedLong(key.modified())
                    .varUnsignedLong(key.crc())
                    .section(scan::write)
                    .section(scan.code().local()::write)
                    .nullable(at < 0 ? null : frozen.ids().get(at), (to, ids) -> ids.write(to));
            Map<String, SourceScan.Facet> facets = digested.get(key);
            out.booleanValue(facets != null);
            if (facets != null) {
                out.section(to -> SourceScan.facets(to, facets));
            }
        }
        out.list(merged ? sources : List.of(), (to, scan) -> to.varUnsignedInt(indexes.get(scan.key())));
        cache.fromBytes(out.toArray()).put(FILE);
    }

    /**
     * Finds the central directory from the end record as {@link java.util.zip.ZipFile} does, Zip64 included. Its start is
     * counted back from the end record, so data prepended to the archive, as in a self-extracting jar, shifts nothing.
     *
     * @return the central directory's position, its length, and the position the archive declares for it, which
     * prepended data shifts. Null when none checks out
     */
    static long @Nullable [] directory(FileChannel channel, long size) throws IOException {
        int tail = (int) Math.min(size, TAIL);
        ByteBuffer end = read(channel, size - tail, tail).order(ByteOrder.LITTLE_ENDIAN);
        for (int at = tail - 22; at >= 0; at--) {
            if (end.getInt(at) != END_OF_DIRECTORY) {
                continue;
            }
            long record = size - tail + at;
            boolean ends = record + 22 + (end.getShort(at + 20) & 0xFFFF) == size;
            long length = end.getInt(at + 12) & 0xFFFFFFFFL;
            long declared = end.getInt(at + 16) & 0xFFFFFFFFL;
            if (record >= 20 + 56) {
                ByteBuffer locator = read(channel, record - 20, 20).order(ByteOrder.LITTLE_ENDIAN);
                if (locator.getInt(0) == ZIP64_LOCATOR) {
                    // The Zip64 record ends at the locator
                    // Where the locator says it starts holds a record with extensible data
                    // and right before the locator holds one without, past any prepended data
                    long locatorAt = record - 20;
                    long zip64At = -1;
                    for (long candidate : new long[] { locator.getLong(8), locatorAt - 56 }) {
                        if (candidate < 0 || candidate + 56 > locatorAt) {
                            continue;
                        }
                        ByteBuffer zip64 = read(channel, candidate, 56).order(ByteOrder.LITTLE_ENDIAN);
                        if (zip64.getInt(0) == ZIP64_END_OF_DIRECTORY
                                && candidate + 12 + zip64.getLong(4) == locatorAt) {
                            zip64At = candidate;
                            length = zip64.getLong(40);
                            declared = zip64.getLong(48);
                            break;
                        }
                    }
                    if (zip64At < 0) {
                        return null;
                    }
                    record = zip64At;
                }
            }
            long start = record - length;
            // A signature that turns up inside the comment or the last entry leads to no central directory
            // and an empty one is only trusted from a record whose comment ends the archive
            if (length >= 0
                    && start >= 0
                    && (length == 0
                            ? ends
                            : read(channel, start, 4).order(ByteOrder.LITTLE_ENDIAN).getInt(0) == CENTRAL_HEADER)) {
                return new long[] { start, length, declared };
            }
        }
        return null;
    }

    /**
     * What {@link #readers} gave when this pack was written. Facets and code indexes are only valid under the same.
     */
    String readers() {
        return readers;
    }

    /**
     * The digests of the instance inputs the readers named when this pack was written.
     */
    String instance() {
        return instance;
    }

    /**
     * The provided readers' ids, versions, index parts and jars, with the digests of the instance inputs they name. What
     * they attached is only valid under the same, and under the same {@link #readers()} and {@link #instance()}.
     */
    String provided() {
        return provided;
    }

    /**
     * What the provided readers attached to the source with this key.
     *
     * @return null when they never read it
     */
    @Nullable
    Map<String, SourceScan.Facet> digested(Key key) {
        Part part = parts.get(key);
        return part == null || part.digested < 0 ? null : SourceScan.facets(section(part.digested));
    }

    /**
     * The persisted part of a source with this key, with its facets and code index, which is unresolved until freeze.
     *
     * @return null when the pack has no part for the key
     */
    @Nullable
    SourceScan scan(Source source, Key key) {
        Part part = parts.get(key);
        if (part == null) {
            return null;
        }
        return SourceScan.read(section(part.warm), source, key, () -> CodeIndex.Local.read(section(part.local)));
    }

    /**
     * The stored merged pools with each scan's ids, when the scans are what was frozen, in the same order.
     *
     * @return null when anything differs, so freeze has to merge
     */
    CodeIndex.@Nullable Frozen frozen(List<SourceScan> ordered) {
        if (pools == null || ordered.size() != frozen.size()) {
            return null;
        }
        List<CodeIndex.Ids> ids = new ArrayList<>(ordered.size());
        for (int i = 0; i < ordered.size(); i++) {
            Key key = ordered.get(i).key();
            if (!frozen.get(i).equals(key)) {
                return null;
            }
            ids.add(parts.get(key).ids);
        }
        return new CodeIndex.Frozen(pools, ids);
    }

    /**
     * Lets go of the file's bytes once nothing will decode a part's own pools.
     */
    void release() {
        bytes = null;
    }

    private BytesReader section(int at) {
        byte[] bytes = this.bytes;
        if (bytes == null) {
            throw new IllegalStateException("The persisted index was already released");
        }
        return new BytesReader(bytes, at).section();
    }

    /**
     * @param warm     where the source's scan starts, at its length
     * @param local    where the source's own pools start, at their length
     * @param digested where the provided readers' facets start, at their length, or -1
     */
    private record Part(int warm, int local, CodeIndex.@Nullable Ids ids, int digested) { }

}
