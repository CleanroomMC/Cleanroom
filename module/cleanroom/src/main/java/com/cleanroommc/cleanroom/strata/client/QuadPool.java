/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata.client;

import com.cleanroommc.cleanroom.util.Mapping;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import zone.rong.imaginebreaker.Index;
import zone.rong.imaginebreaker.api.ImagineBreaker;

import org.jspecify.annotations.Nullable;

import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.vertex.VertexFormat;
import net.minecraft.util.EnumFacing;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Set;

/**
 * Shares equal quads between the models one bake and its {@code ModelBakeEvent} build, since most baked quads repeat
 * one another model baked. Vanilla already shares quads between the states of one model, so a shared quad is no new
 * contract. Quads that differ only past their vertices, such as in sprite or tint, share the vertex array.
 * <p>
 * Off unless {@code -Dcleanroom.strata.quadPool=true}, since a mod that writes to a baked quad's vertex data in place
 * would change every model sharing it, and those mods haven't been audited yet.
 */
public final class QuadPool {

    /**
     * Fields a subclass may declare and still be shared, since the getters the key compares expose them. Mods that
     * squash quads move these off {@link BakedQuad} into subclasses.
     */
    private static final Set<String> MIRRORED_FIELDS = Set.of("tintIndex", "face", "applyDiffuseLighting");
    private static final ClassValue<Boolean> SHAREABLE = new ClassValue<>() {

        @Override
        protected Boolean computeValue(Class<?> type) {
            for (Class<?> level = type; level != BakedQuad.class; level = level.getSuperclass()) {
                for (Field field : level.getDeclaredFields()) {
                    if (!Modifier.isStatic(field.getModifiers()) && !MIRRORED_FIELDS.contains(field.getName())) {
                        return false;
                    }
                }
            }
            return true;
        }

    };
    private static final ImagineBreaker IB = Index.get();
    private static final Field VERTEX_DATA = IB.declaredField(BakedQuad.class, Mapping.name("vertexData",
                    "field_178215_a"));

    private static volatile @Nullable Obj2ObjMap<Key, BakedQuad> pool;
    private static volatile @Nullable VertexPool vertices;

    private QuadPool() { }

    /**
     * Starts sharing quads, for the bake and {@code ModelBakeEvent} that follow, when sharing is on.
     */
    public static void open() {
        if (!Boolean.getBoolean("cleanroom.strata.quadPool")) {
            return;
        }
        pool = Obj2ObjMap.concurrent(1 << 14);
        vertices = new VertexPool();
    }

    /**
     * Stops sharing quads, once {@code ModelManager} reloaded or failed to. Shared quads stay shared, only the lookup
     * goes.
     */
    public static void close() {
        pool = null;
        vertices = null;
    }

    /**
     * The quad of the same class equal to {@code quad} that the bake met first, or {@code quad} outside a bake.
     * Subclasses that hold more than the compared values are never shared.
     */
    public static BakedQuad intern(BakedQuad quad) {
        Obj2ObjMap<Key, BakedQuad> shared = pool;
        VertexPool sharedVertices = vertices;
        if (shared == null || sharedVertices == null || !SHAREABLE.get(quad.getClass())) {
            return quad;
        }
        int[] data = quad.getVertexData();
        int[] same = sharedVertices.canonical(data);
        if (same != data) {
            IB.set(quad, VERTEX_DATA, same);
        }
        BakedQuad first = shared.putIfAbsent(Key.of(quad), quad);
        return first == null ? quad : first;
    }

    /**
     * The array equal to {@code data} that the bake met first, or {@code data} outside a bake. Only for complete vertex
     * data that nothing changes afterwards.
     */
    public static int[] share(int[] data) {
        VertexPool sharedVertices = vertices;
        return sharedVertices == null ? data : sharedVertices.canonical(data);
    }

    /**
     * @param data compared by identity, since equal arrays were shared first
     */
    private record Key(Class<?> type,
            int[] data,
            int tint,
            EnumFacing face,
            TextureAtlasSprite sprite,
            boolean diffuse,
            VertexFormat format,
            int hash) {

        static Key of(BakedQuad quad) {
            return new Key(quad.getClass(), quad.getVertexData(), quad.getTintIndex(), quad.getFace(), quad.getSprite(),
                    quad.shouldApplyDiffuseLighting(), quad.getFormat(),
                    System.identityHashCode(quad.getVertexData()) * 31 + quad.getTintIndex() * 7
                            + System.identityHashCode(quad.getSprite()));
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Key key
                    && hash == key.hash
                    && type == key.type
                    && tint == key.tint
                    && face == key.face
                    && sprite == key.sprite
                    && diffuse == key.diffuse
                    && format == key.format
                    && data == key.data;
        }

        @Override
        public int hashCode() {
            return hash;
        }

    }

}
