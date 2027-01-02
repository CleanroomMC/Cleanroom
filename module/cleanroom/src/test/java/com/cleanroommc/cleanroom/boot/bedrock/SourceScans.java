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

import com.cleanroommc.cleanroom.boot.transform.ClassTarget;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;

import org.jspecify.annotations.Nullable;

import java.util.Map;

/**
 * Scans of a source no test has to read from disk.
 */
public final class SourceScans {

    private SourceScans() { }

    public static SourceScan of(Source source, Map<String, String> manifest) {
        return of(source, manifest, Map.of());
    }

    public static SourceScan of(Source source, Map<String, String> manifest, Map<FacetType<?>, Object> facets) {
        Obj2ObjMap<String, String> attributes = Obj2ObjMap.tree(String.CASE_INSENSITIVE_ORDER);
        attributes.putAll(manifest);
        return new SourceScan(source, null, NamePool.EMPTY, NamePool.EMPTY, attributes, SourceScan.encode(facets),
                CodeIndex.EMPTY, null, false, false);
    }

    /**
     * A class to ask a step about.
     */
    public record Target(String name, @Nullable SourceScan source, boolean mixinRead) implements ClassTarget {

        public Target(String name, @Nullable SourceScan source) {
            this(name, source, false);
        }

        @Override
        public SourceIndex index() {
            throw new UnsupportedOperationException();
        }

    }

}
