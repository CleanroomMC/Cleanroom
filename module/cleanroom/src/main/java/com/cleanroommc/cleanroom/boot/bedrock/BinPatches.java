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

import com.cleanroommc.cleanroom.cache.Cache;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.Digests;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;

import org.apache.commons.io.IOUtils;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.SoftReference;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Binary patches for one side, from the {@code binpatches.zip} a game source holds. Keyed by stored names.
 */
public final class BinPatches {

    static final String RESOURCE = "binpatches.zip";

    private static final int SHA256_LENGTH = 32;
    private static final String ADDED = ".class.add";
    private static final String PATCHED = ".class.binpatch";

    private final ZipFile zip;
    private final String prefix;
    private final long crc;
    private final SourceScan holder;
    private final Set<String> added;
    private final Set<String> removed;
    /**
     * Every class with a patch, so loading any other one takes no {@link ZipFile} lock
     */
    private final Set<String> changed;
    /**
     * Patched classes, since hierarchy walks read the same supertypes many times
     */
    private final Obj2ObjMap<String, SoftReference<byte[]>> patched = Obj2ObjMap.concurrent();

    private BinPatches(ZipFile zip, String prefix, long crc, SourceScan holder, Set<String> added, Set<String> removed,
            Set<String> changed) {
        this.zip = zip;
        this.prefix = prefix;
        this.crc = crc;
        this.holder = holder;
        this.added = added;
        this.removed = removed;
        this.changed = changed;
    }

    /**
     * @return null when no game source holds {@code binpatches.zip}
     */
    static @Nullable BinPatches open(List<SourceScan> scans, Cache cache, boolean client) throws IOException {
        for (SourceScan scan : scans) {
            if (scan.source().origin() != Source.Origin.GAME || !scan.has(RESOURCE)) {
                continue;
            }
            Path extracted;
            long crc;
            try (ZipFile parent = new ZipFile(scan.source().path().toFile())) {
                ZipEntry entry = parent.getEntry(RESOURCE);
                crc = entry.getCrc();
                // The archive's CRC-32 and size name it, so Cleanroom versions with the same patches share one copy
                extracted = cache.namespace("binpatches")
                        .store("%08x-%d".formatted(entry.getCrc(), entry.getSize()), RESOURCE, entry.getSize(),
                                entry.getCrc(), () -> parent.getInputStream(entry));
            }
            ZipFile zip = new ZipFile(extracted.toFile());
            try {
                String prefix = "binpatch/" + (client ? "client" : "server") + "/";
                Set<String> added = names(zip, prefix, ADDED);
                Set<String> removed = Set.of();
                ZipEntry list = zip.getEntry(prefix + "META-INF/binpatch-removed.txt");
                if (list != null) {
                    try (InputStream in = zip.getInputStream(list)) {
                        removed = new String(in.readAllBytes(), StandardCharsets.UTF_8)
                                .lines()
                                .map(String::strip)
                                .filter(line -> !line.isEmpty())
                                .map(line -> line.endsWith(".class")
                                        ? line.substring(0, line.length() - ".class".length())
                                        : line)
                                .collect(Collectors.toUnmodifiableSet());
                    }
                }
                return new BinPatches(zip, prefix, crc, scan, added, removed, names(zip, prefix, PATCHED));
            } catch (IOException | RuntimeException | Error e) {
                IOUtils.closeQuietlySuppress(zip, e);
                throw e;
            }
        }
        return null;
    }

    private static Set<String> names(ZipFile zip, String prefix, String suffix) {
        return zip.stream()
                .map(ZipEntry::getName)
                .filter(name -> name.startsWith(prefix) && name.endsWith(suffix))
                .map(name -> name.substring(prefix.length(), name.length() - suffix.length()))
                .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * A class as it loads, from the patches when they add it, else {@code files}' bytes with any patch applied.
     */
    public @Nullable byte[] read(String internal, SourceFiles files) throws IOException {
        if (adds(internal)) {
            return entry(internal + ADDED);
        }
        SoftReference<byte[]> cached = patched.get(internal);
        byte[] bytes = cached == null ? null : cached.get();
        if (bytes != null) {
            return bytes.clone();
        }
        byte[] stored = files.read(internal + ".class");
        bytes = patch(internal, stored);
        if (bytes != stored) {
            patched.put(internal, new SoftReference<>(bytes.clone()));
        }
        return bytes;
    }

    void close() throws IOException {
        zip.close();
    }

    /**
     * Which patches these are, for the pack signature, since the code index records patched classes.
     */
    String id() {
        return prefix + " " + Long.toHexString(crc);
    }

    /**
     * Every class the patches add, by internal name.
     */
    Obj2ObjMap<String, byte[]> addedClasses() throws IOException {
        Obj2ObjMap<String, byte[]> out = Obj2ObjMap.create(added.size());
        for (String internal : added) {
            out.put(internal, entry(internal + ADDED));
        }
        return out;
    }

    /**
     * The source added classes load from.
     */
    SourceScan holder() {
        return holder;
    }

    Set<String> removed() {
        return removed;
    }

    boolean adds(String internal) {
        return added.contains(internal);
    }

    /**
     * Whether {@code internal} has a binary patch, so its stored bytes aren't what loads.
     */
    boolean patches(String internal) {
        return changed.contains(internal);
    }

    /**
     * @throws IllegalStateException when {@code bytes} aren't what the patch was made against, unless {@code fml.ignorePatchDiscrepancies} is set
     */
    byte @Nullable [] patch(String internal, byte @Nullable [] bytes) throws IOException {
        byte[] data = changed.contains(internal) ? entry(internal + PATCHED) : null;
        if (data == null) {
            return bytes;
        }
        if (bytes == null) {
            throw new IOException(internal + " has a binary patch, but its source holds no class to apply it to");
        }
        byte[] expected = Arrays.copyOf(data, SHA256_LENGTH);
        byte[] actual = Digests.sha256().digest(bytes);
        if (!Arrays.equals(expected, actual)) {
            String message = internal + " is not the class its binary patch expects, hash "
                    + HexFormat.of().formatHex(actual) + " instead of " + HexFormat.of().formatHex(expected)
                    + ". Get clean game jars";
            if (!Boolean.getBoolean("fml.ignorePatchDiscrepancies")) {
                throw new IllegalStateException(message
                                + ", or set -Dfml.ignorePatchDiscrepancies=true to load it unpatched");
            }
            CleanroomLog.bedrock()
                    .error("{}. Loading it unpatched, because fml.ignorePatchDiscrepancies is set", message);
            return bytes;
        }
        return BinDelta.decode(bytes, Arrays.copyOfRange(data, SHA256_LENGTH, data.length));
    }

    private byte @Nullable [] entry(String name) throws IOException {
        ZipEntry entry = zip.getEntry(prefix + name);
        if (entry == null) {
            return null;
        }
        try (InputStream in = zip.getInputStream(entry)) {
            return in.readAllBytes();
        }
    }

}
