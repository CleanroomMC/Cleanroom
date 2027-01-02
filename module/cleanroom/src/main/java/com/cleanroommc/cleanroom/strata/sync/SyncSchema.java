/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata.sync;

import com.cleanroommc.cleanroom.marshal.Marshal;
import com.cleanroommc.cleanroom.strata.merge.Accumulated;
import com.cleanroommc.cleanroom.strata.merge.Merged;
import com.cleanroommc.cleanroom.strata.merge.Overrides;
import com.cleanroommc.cleanroom.strata.source.Stratum;
import com.cleanroommc.cleanroom.util.BytesReader;
import com.cleanroommc.cleanroom.util.BytesWriter;
import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.cleanroom.util.Namespaced;
import com.cleanroommc.vectra.api.map.objs.Obj2IntMap;
import com.cleanroommc.vectra.api.map.objs.Obj2IntOrderedMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * How a server category reaches clients, with every wire version it has had.
 */
public final class SyncSchema<B> {

    private final List<Version> versions;
    private final @Nullable Function<B, ? extends Obj2ObjOrderedMap<Namespaced, ?>> entries;
    private final @Nullable Function<Obj2ObjOrderedMap<Namespaced, Object>, B> rebuild;

    private SyncSchema(List<Version> versions,
            @Nullable Function<B, ? extends Obj2ObjOrderedMap<Namespaced, ?>> entries,
            @Nullable Function<Obj2ObjOrderedMap<Namespaced, Object>, B> rebuild) {
        this.versions = List.copyOf(versions);
        this.entries = entries;
        this.rebuild = rebuild;
    }

    public static <T> Builder<T> version(int version, Marshal<T> marshal) {
        if (version < 1) {
            throw new IllegalArgumentException("Sync schema versions start at 1, got " + version);
        }
        return new Builder<>(new ArrayList<>(), version, marshal);
    }

    public static <T> SyncSchema<Overrides<T>> overrides(int version, Marshal<T> marshal) {
        return version(version, marshal).keyed(Overrides::values, values -> {
            Obj2ObjOrderedMap<Namespaced, Merged<T>> merged = Obj2ObjMap.linked();
            values.forEach((id, value) -> merged.put(id, new Merged<>(value, Stratum.SYNCED, List.of())));
            return new Overrides<>(Collections.unmodifiableMap(merged.asMap()));
        });
    }

    public static <V> SyncSchema<Overrides<Accumulated<V>>> accumulation(int version, Marshal<V> marshal) {
        return overrides(version, Marshal.of((out, value) -> out.list(value.values(), marshal)
                                .list(value.excluded(), marshal),
                        in -> new Accumulated<>(in.list(marshal), in.list(marshal))));
    }

    @SuppressWarnings("unchecked")
    private static Object read(List<Version> path, BytesReader in) {
        Object value = in.read(path.getFirst().marshal());
        for (int i = 0; i < path.size() - 1; i++) {
            value = ((Function<Object, Object>) path.get(i).upgrade()).apply(value);
        }
        return value;
    }

    public int oldest() {
        return versions.getFirst().version();
    }

    public int version() {
        return versions.getLast().version();
    }

    @SuppressWarnings("unchecked")
    byte[] encode(Object baked) {
        Marshal<Object> marshal = (Marshal<Object>) versions.getLast().marshal();
        if (entries == null) {
            return new BytesWriter(256).intValue(version()).write(baked, marshal).toArray();
        }
        Obj2ObjOrderedMap<Namespaced, ?> map = entries.apply((B) baked);
        int count = map.size();
        BytesWriter out = new BytesWriter(Math.max(64, 16 + count * 48));
        out.intValue(version()).varUnsignedInt(count);
        if (count == 0) {
            return out.toArray();
        }
        Obj2IntOrderedMap<String> nsDict = Obj2IntMap.linked();
        int[] nsIdx = new int[count];
        String[] paths = new String[count];
        int[] lengths = new int[count];
        BytesWriter blob = new BytesWriter(Math.max(64, count * 32));
        int i = 0;
        for (Map.Entry<Namespaced, ?> entry : map.asMap().entrySet()) {
            Namespaced id = entry.getKey();
            nsIdx[i] = nsDict.computeIfAbsent(id.namespace(), _ -> nsDict.size());
            paths[i] = id.path();
            int start = blob.size();
            blob.write(entry.getValue(), marshal);
            lengths[i] = blob.size() - start;
            i++;
        }
        out.varUnsignedInt(nsDict.size());
        nsDict.forEach((ns, _) -> out.text(ns));
        for (int j = 0; j < count; j++) {
            out.varUnsignedInt(nsIdx[j]);
        }
        for (int j = 0; j < count; j++) {
            out.text(paths[j]);
        }
        for (int j = 0; j < count; j++) {
            out.varUnsignedInt(lengths[j]);
        }
        return out.varUnsignedInt(blob.size()).toArray(blob);
    }

    @SuppressWarnings("unchecked")
    B decode(byte[] encoded) {
        BytesReader in = new BytesReader(encoded);
        int written = in.intValue();
        if (written < oldest() || written > version()) {
            throw new IllegalArgumentException("Received schema version " + written + ", this build reads " + oldest()
                            + " to " + version());
        }
        List<Version> path = versions.subList(written - oldest(), versions.size());
        B baked;
        if (rebuild == null) {
            baked = (B) read(path, in);
        } else {
            int count = in.varUnsignedInt();
            if (count == 0) {
                baked = rebuild.apply(Obj2ObjMap.linked());
            } else {
                if (count < 0 || count > in.remaining()) {
                    throw new IllegalArgumentException("Invalid keyed entry count " + count);
                }
                int nsCount = in.varUnsignedInt();
                if (nsCount < 0 || nsCount > in.remaining()) {
                    throw new IllegalArgumentException("Invalid keyed namespace count " + nsCount);
                }
                String[] namespaces = new String[nsCount];
                for (int i = 0; i < nsCount; i++) {
                    namespaces[i] = in.text();
                }
                int[] nsIdx = new int[count];
                for (int i = 0; i < count; i++) {
                    int idx = in.varUnsignedInt();
                    if (idx < 0 || idx >= nsCount) {
                        throw new IllegalArgumentException("Keyed namespace index out of bounds: " + idx);
                    }
                    nsIdx[i] = idx;
                }
                Namespaced[] ids = new Namespaced[count];
                for (int i = 0; i < count; i++) {
                    ids[i] = new Identifier(namespaces[nsIdx[i]], in.text());
                }
                int[] lengths = new int[count];
                int expectedBlob = 0;
                for (int i = 0; i < count; i++) {
                    int len = in.varUnsignedInt();
                    if (len < 0) {
                        throw new IllegalArgumentException("Invalid keyed entry length " + len);
                    }
                    lengths[i] = len;
                    expectedBlob += len;
                    if (expectedBlob < 0) {
                        throw new IllegalArgumentException("Keyed blob overflow");
                    }
                }
                int blobLen = in.varUnsignedInt();
                if (blobLen != expectedBlob || blobLen > in.remaining()) {
                    throw new IllegalArgumentException("Keyed blob length mismatch: declared " + blobLen + ", expected "
                                    + expectedBlob);
                }
                byte[] blob = new byte[blobLen];
                in.read(blob, 0, blobLen);
                Obj2ObjOrderedMap<Namespaced, Object> map = Obj2ObjMap.linked(count);
                int offset = 0;
                for (int i = 0; i < count; i++) {
                    int len = lengths[i];
                    BytesReader entryReader = new BytesReader(blob, offset, len);
                    Object value = read(path, entryReader);
                    entryReader.expectEnd();
                    offset += len;
                    Namespaced id = ids[i];
                    if (map.put(id, value) != null) {
                        throw new IllegalArgumentException("Duplicate keyed entry id: " + id);
                    }
                }
                baked = rebuild.apply(map);
            }
        }
        in.expectEnd();
        return baked;
    }

    private record Version(int version, Marshal<?> marshal, @Nullable Function<?, ?> upgrade) { }

    public static final class Builder<T> {

        private final List<Version> earlier;
        private final int version;
        private final Marshal<T> marshal;

        private Builder(List<Version> earlier, int version, Marshal<T> marshal) {
            this.earlier = earlier;
            this.version = version;
            this.marshal = marshal;
        }

        public <N> Builder<N> then(int version, Marshal<N> marshal, Function<T, N> upgrade) {
            if (version != this.version + 1) {
                throw new IllegalArgumentException("Sync schema versions must be contiguous, expected "
                                + (this.version + 1) + " after " + this.version + ", got " + version);
            }
            List<Version> carried = new ArrayList<>(earlier);
            carried.add(new Version(this.version, this.marshal, upgrade));
            return new Builder<>(carried, version, marshal);
        }

        public SyncSchema<T> whole() {
            return new SyncSchema<>(all(), null, null);
        }

        public <B> SyncSchema<B> keyed(Function<B, ? extends Obj2ObjOrderedMap<Namespaced, T>> entries,
                Function<Obj2ObjOrderedMap<Namespaced, T>, B> rebuild) {
            @SuppressWarnings("unchecked")
            Function<Obj2ObjOrderedMap<Namespaced, Object>, B> untyped = map -> rebuild.apply((Obj2ObjOrderedMap<Namespaced, T>) (Obj2ObjOrderedMap<?, ?>) map);
            return new SyncSchema<>(all(), entries, untyped);
        }

        private List<Version> all() {
            List<Version> all = new ArrayList<>(earlier);
            all.add(new Version(version, marshal, null));
            return all;
        }

    }

}
