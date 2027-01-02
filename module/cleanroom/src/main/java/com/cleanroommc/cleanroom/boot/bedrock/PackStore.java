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
import com.cleanroommc.cleanroom.cache.Instance;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * One launch's use of the {@link Pack}, from serving each source to writing what changed.
 */
final class PackStore {

    private final Cache cache;
    private final boolean persist;
    private final String build = Pack.build();
    private final @Nullable Pack pack;
    private final Obj2ObjMap<SourceScan.Key, Map<String, SourceScan.Facet>> digested = Obj2ObjMap.concurrent();

    private String readers = "";
    private String instance = "";
    private String provided = "";
    private boolean stale;
    private boolean changed;
    private boolean merged;

    PackStore(Cache cache, boolean persist) {
        this.cache = cache;
        this.persist = persist;
        this.pack = persist ? Pack.read(cache, build) : null;
    }

    /**
     * The source's persisted scan when its key matches, else a fresh read. Called from many threads.
     */
    SourceScan scan(Source source) throws IOException {
        SourceScan.Key key = persist ? Pack.key(source, pack) : null;
        SourceScan stored = key == null || pack == null ? null : pack.scan(source, key);
        return stored != null ? stored : SourceScan.read(source, key);
    }

    /**
     * Facets and code indexes are only valid under the readers, index parts and binary patches that wrote them.
     *
     * @param patches {@link BinPatches#id}, or null when Minecraft runs unpatched
     * @return the scans to collect, stripped of what they persisted when the readers or parts changed
     */
    List<SourceScan> check(List<SourceScan> scans, List<SourceDigestService> readers, Set<IndexPart> parts,
            @Nullable String patches) {
        this.readers = Pack.readers(readers, parts) + (patches == null ? "" : "patches " + patches);
        List<SourceScan> out = scans;
        if (pack != null && !pack.readers().equals(this.readers)) {
            CleanroomLog.bedrock()
                    .info("Collecting every source again, because the source digest services, the code index's "
                                    + "parts or the binary patches changed");
            out = scans.stream().map(SourceScan::uncollected).toList();
            stale = true;
        }
        changed |= out.stream().anyMatch(scan -> !scan.collected());
        return out;
    }

    /**
     * Facets also depend on the instance inputs the readers name. A mod's own input is only known once its
     * descriptor is collected, so this runs after {@link #check}.
     *
     * @return whether the stored facets were read under other digests, so every source has to be collected again
     */
    boolean instanceChanged(Instance instance, List<SourceDigestService> readers) {
        this.instance = instance.signature(readers.stream().flatMap(reader -> reader.instance().stream()).toList());
        if (pack == null || stale || pack.instance().equals(this.instance)) {
            return false;
        }
        CleanroomLog.bedrock().info("Collecting every source again, because an instance input a reader names changed");
        stale = true;
        changed = true;
        return true;
    }

    /**
     * Facets the provided readers attached are valid under their own ids, versions and index parts and the instance
     * inputs they name, on top of the built-ins' signature. Their jars count too, for a reader that changed without
     * raising its version.
     *
     * @param jars the sources that provide the readers
     */
    void provided(Instance instance, List<SourceDigestService> readers, Set<IndexPart> parts, List<SourceScan> jars) {
        provided = Pack.readers(readers, parts) + " " + jars.stream().map(SourceScan::key).toList() + " "
                + instance.signature(readers.stream().flatMap(reader -> reader.instance().stream()).toList());
        if (pack != null && !stale && !pack.provided().equals(provided)) {
            CleanroomLog.bedrock()
                    .info("Running the provided source digest services over every selected source again, "
                                    + "because they, their jars or an instance input they name changed");
        }
    }

    /**
     * What the provided readers attached to the scan's source on an earlier launch. Called from many threads.
     *
     * @return null when they have to read it again
     */
    @Nullable
    Map<String, SourceScan.Facet> digested(SourceScan scan) {
        if (scan.key() == null || pack == null || stale || !pack.provided().equals(provided)) {
            return null;
        }
        return pack.digested(scan.key());
    }

    /**
     * Keeps what the provided readers attached to the scan's source, to persist. Called from many threads.
     */
    void digested(SourceScan scan, Map<String, SourceScan.Facet> facets) {
        if (persist && scan.key() != null) {
            digested.put(scan.key(), facets);
            changed = true;
        }
    }

    /**
     * Writes the pack even when nothing else changed, as after sources were indexed again.
     */
    void changed() {
        changed = true;
    }

    String build() {
        return build;
    }

    /**
     * The pools each scan resolves through, stored when the scans are what the pack froze, else merged.
     */
    CodeIndex.Frozen frozen(List<SourceScan> ordered) {
        CodeIndex.Frozen stored = pack == null || stale ? null : pack.frozen(ordered);
        merged = stored == null;
        return merged ? CodeIndex.freeze(ordered.stream().map(SourceScan::code).toList()) : stored;
    }

    /**
     * Writes the pack off the launch path when anything changed, and lets go of the stored bytes once nothing will decode them.
     *
     * @param collected every source that was read, including those Select dropped
     * @param frozen    the pools to store, null when they don't fit the collected code indexes
     * @return completes once the pack is written, at once when it needed no writing
     */
    CompletableFuture<?> finish(SourceIndex index, List<SourceScan> collected, CodeIndex.@Nullable Frozen frozen) {
        if (persist && (changed || merged)) {
            return CompletableFuture.runAsync(() -> {
                        try {
                            // Sources Select dropped this launch keep what the same readers attached before
                            Obj2ObjMap<SourceScan.Key, Map<String, SourceScan.Facet>> facets = Obj2ObjMap.create();
                            if (pack != null && !stale && pack.provided().equals(provided)) {
                                for (SourceScan scan : collected) {
                                    Map<String, SourceScan.Facet> stored = scan.key() == null
                                            ? null
                                            : pack.digested(scan.key());
                                    if (stored != null) {
                                        facets.put(scan.key(), stored);
                                    }
                                }
                            }
                            facets.putAll(digested);
                            Pack.write(cache, build, readers, instance, provided, collected, facets,
                                    frozen == null ? List.of() : index.sources(), frozen);
                        } catch (IOException e) {
                            CleanroomLog.bedrock().warn("Bedrock could not persist its index", e);
                        } finally {
                            release();
                        }
                    },
                    task -> Thread.ofVirtual().name("cleanroom-bedrock-persist-0").start(task));
        }
        release();
        return CompletableFuture.completedFuture(null);
    }

    private void release() {
        if (pack != null) {
            pack.release();
        }
    }

}
