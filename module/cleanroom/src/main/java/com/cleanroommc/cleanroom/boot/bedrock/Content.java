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

import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.ZipEntries;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import org.jspecify.annotations.Nullable;

import java.io.Closeable;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * One source as the readers see it, with the facets attached so far.
 */
public sealed class Content permits Content.Opened {

    private final SourceScan scan;
    /**
     * By facet id
     */
    private final Obj2ObjOrderedMap<String, Attached> attached = Obj2ObjMap.linked();
    /**
     * The readers that failed here, which don't run again on this source
     */
    private final ObjSet<SourceDigestService> failed = ObjSet.identity();
    private final @Nullable BinPatches patches;

    /**
     * What each class names, for {@link HiddenApi#outside}
     */
    final List<HiddenApi.Refs> outside = new ArrayList<>();

    @Nullable IllegalArgumentException outsideFailure;

    private CodeIndex code = CodeIndex.EMPTY;
    private SourceFiles.@Nullable Opened files;
    private @Nullable SourceDigestService running;

    /**
     * @param patches applied to the classes of a game source, so the index records what loads
     */
    private Content(SourceScan scan, @Nullable BinPatches patches) {
        this.scan = scan;
        this.patches = scan.source().origin() == Source.Origin.GAME ? patches : null;
    }

    /**
     * The entries, manifest and classes read so far.
     */
    public SourceScan scan() {
        return scan;
    }

    /**
     * The source's classes. Empty until every class is read, so only {@link SourceDigestService#read} sees them.
     */
    public CodeIndex code() {
        return code;
    }

    void code(CodeIndex code) {
        this.code = code;
    }

    public boolean has(String entry) {
        return scan.has(entry);
    }

    /**
     * A multi-release jar answers as the game loader does, with the entry for the running Java version.
     *
     * @return null when the source has no such entry
     * @throws IOException when an archive's entry is over {@link ZipEntries}' ceiling, or doesn't inflate to its declared size
     */
    public byte @Nullable [] read(String entry) throws IOException {
        if (!has(entry)) {
            return null;
        }
        SourceFiles files = files();
        return files.has(entry) ? files.read(entry) : null;
    }

    private SourceFiles files() throws IOException {
        if (files == null) {
            files = SourceFiles.open(scan.source().paths());
        }
        return files;
    }

    /**
     * A facet a reader attached here, else one the scan already holds, such as a built-in's during the digest pass.
     */
    @SuppressWarnings("unchecked")
    public <T> @Nullable T facet(FacetType<T> type) {
        Attached facet = attached.get(type.id());
        return facet != null ? (T) facet.value : scan.facet(type);
    }

    /**
     * @throws IllegalStateException when the source already has a facet of this id
     */
    public <T> void attach(FacetType<T> type, T value) {
        if (scan.facets().containsKey(type.id())
                || attached.putIfAbsent(type.id(), new Attached(running, type, value, null)) != null) {
            throw new IllegalStateException("A " + type.id() + " facet is already attached to " + scan.source());
        }
    }

    void run(List<SourceDigestService> readers) throws IOException {
        for (SourceDigestService reader : readers) {
            run(reader, scan.source(), () -> {
                reader.read(this);
                for (Attached facet : attached.valueStream().filter(each -> each.reader == reader).toList()) {
                    attached.put(facet.type.id(), facet.encode());
                }
            });
        }
    }

    /**
     * Runs one step of a reader. A built-in's failure leaves the source out of the scan. A reader a mod provides only
     * loses its own facets on this source, since the mod it fails on did nothing wrong.
     */
    void run(SourceDigestService reader, Object on, Step step) throws IOException {
        if (failed.contains(reader)) {
            return;
        }
        running = reader;
        try {
            step.run();
        } catch (Exception | LinkageError | StackOverflowError e) {
            if (reader instanceof BuiltinReader) {
                if (e instanceof Error error) {
                    throw error;
                }
                throw new IOException("Source digest service '" + reader.id() + "' failed on " + on, e);
            }
            failed.add(reader);
            attached.removeIf((_, facet) -> facet.reader == reader);
            CleanroomLog.bedrock()
                    .error("Source digest service '{}' failed on {}, so {} keeps none of its facets", reader.id(), on,
                            scan.source(), e);
        } finally {
            running = null;
        }
    }

    /**
     * Whether every reader that ran finished, so what they attached can be persisted.
     */
    boolean complete() {
        return failed.isEmpty();
    }

    /**
     * A class by internal name, with any binary patch applied.
     */
    byte @Nullable [] readClass(String internal) throws IOException {
        byte[] bytes = read(internal + ".class");
        return patches == null || bytes == null ? bytes : patches.patch(internal, bytes);
    }

    /**
     * {@link #readClass(String)} into the scanner's buffer where the source allows it.
     *
     * @return false when the source has no such class
     */
    boolean readClass(String internal, ClassBytesScanner into) throws IOException {
        if (patches != null) {
            byte[] bytes = readClass(internal);
            if (bytes == null) {
                return false;
            }
            into.load(bytes);
            return true;
        }
        String entry = internal + ".class";
        if (!has(entry) || !files().has(entry)) {
            return false;
        }
        files().read(entry, into);
        return true;
    }

    /**
     * @return false once a class can't be walked, which {@link HiddenApi#outside} then reports
     */
    boolean collectOutside(int index, ClassBytesScanner in) {
        try {
            outside.add(HiddenApi.refs(index, in));
            return true;
        } catch (IllegalArgumentException e) {
            outsideFailure = e;
            return false;
        }
    }

    Map<String, SourceScan.Facet> facets() {
        Obj2ObjOrderedMap<String, SourceScan.Facet> out = Obj2ObjMap.linked();
        attached.forEach((id, facet) -> out.put(id, Objects.requireNonNull(facet.encoded)));
        return out.asMap();
    }

    @FunctionalInterface
    interface Step {

        void run() throws Exception;

    }

    /**
     * @param encoded null until its reader has finished, since a reader adds to what it attached while it reads classes
     */
    private record Attached(@Nullable SourceDigestService reader,
            FacetType<?> type,
            Object value,
            SourceScan.@Nullable Facet encoded) {

        Attached encode() {
            return new Attached(reader, type, value, SourceScan.Facet.of(type, value));
        }

    }

    /**
     * The launch's own hold on a source's content, which closes the files the readers opened.
     */
    static final class Opened extends Content implements Closeable {

        Opened(SourceScan scan, @Nullable BinPatches patches) {
            super(scan, patches);
        }

        @Override
        public void close() throws IOException {
            SourceFiles.Opened files = ((Content) this).files;
            if (files != null) {
                files.close();
            }
        }

    }

}
