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

import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;
import com.cleanroommc.vectra.api.multimap.objs.Obj2ObjMultimap;
import com.cleanroommc.vectra.api.set.objs.ObjOrderedSet;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * Who asked for each nested jar. A sidecar's {@code Required-By} names another nested jar by its key, or the outer
 * project by a {@code group:name} no runtime identity matches, which is the parent.
 */
final class Requesters {

    private final Obj2ObjOrderedMap<Source, SourceScan> bySource = Obj2ObjMap.linked();
    private final Obj2ObjMultimap<Source, String> keysByParent = Obj2ObjMultimap.set();

    Requesters(List<SourceScan> scans) {
        for (SourceScan scan : scans) {
            bySource.put(scan.source(), scan);
            MavenArtifact artifact = scan.artifact();
            if (scan.source().parent() != null && artifact != null) {
                keysByParent.put(scan.source().parent(), artifact.key());
            }
        }
    }

    /**
     * A source's mod id, else its key, else its file name.
     */
    static String label(@Nullable SourceScan scan) {
        if (scan == null) {
            return "?";
        }
        if (!scan.mods().isEmpty()) {
            return scan.mods().getFirst().id();
        }
        MavenArtifact artifact = scan.artifact();
        return artifact != null ? artifact.key() : String.valueOf(scan.source().path().getFileName());
    }

    String label(Source source) {
        return label(bySource.get(source));
    }

    /**
     * Empty for a top-level source.
     */
    List<String> of(SourceScan scan) {
        Source.Nest nest = scan.source().nest();
        Source parent = scan.source().parent();
        if (nest == null || parent == null) {
            return List.of();
        }
        String outer = label(parent);
        ObjOrderedSet<String> out = ObjSet.linked();
        nest.requiredBy()
                .forEach(requester -> out.add(keysByParent.containsEntry(parent, requester) ? requester : outer));
        if (out.isEmpty()) {
            out.add(outer);
        }
        return out.stream().toList();
    }

    /**
     * Every nested copy's requesters by its key, so a mod whose copy lost Select is still named.
     */
    Obj2ObjMap<String, List<String>> byKey() {
        Obj2ObjMap<String, ObjOrderedSet<String>> out = Obj2ObjMap.create();
        for (SourceScan scan : bySource.asMap().values()) {
            MavenArtifact artifact = scan.artifact();
            if (artifact != null && scan.source().origin() == Source.Origin.NESTED) {
                of(scan).forEach(out.computeIfAbsent(artifact.key(), _ -> ObjSet.linked())::add);
            }
        }
        Obj2ObjMap<String, List<String>> lists = Obj2ObjMap.create(out.size());
        out.forEach((key, requesters) -> lists.put(key, requesters.stream().toList()));
        return lists;
    }

}
