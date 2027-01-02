/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.test.world;

import com.cleanroommc.cleanroom.common.world.ChunkStorageHooks;
import zone.rong.imaginebreaker.Index;

import com.google.common.collect.ImmutableSetMultimap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import net.minecraft.entity.Entity;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.World;
import net.minecraft.world.WorldProvider;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.IChunkLoader;
import net.minecraft.world.gen.ChunkProviderServer;
import net.minecraft.world.gen.IChunkGenerator;
import net.minecraft.world.storage.ISaveHandler;
import net.minecraft.world.storage.MapStorage;
import net.minecraft.world.storage.WorldSavedData;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class SaveRejectionTest {

    private final AtomicBoolean reject = new AtomicBoolean(true);

    private WorldServer world;
    private IChunkLoader loader;
    private ChunkProviderServer provider;
    private Chunk chunk;

    private static Method saveData() {
        return Index.get().declaredMethod(MapStorage.class, "saveData", WorldSavedData.class);
    }

    private static Method saveChunkData() {
        return Index.get().declaredMethod(ChunkProviderServer.class, "saveChunkData", Chunk.class);
    }

    @BeforeEach
    void setUp() throws Exception {
        world = mock(WorldServer.class);
        WorldProvider dimension = mock(WorldProvider.class);
        when(dimension.canDropChunk(anyInt(), anyInt())).thenReturn(true);
        Index.get().set(world, Index.get().declaredField(World.class, "provider"), dimension);
        when(world.getPersistentChunks()).thenReturn(ImmutableSetMultimap.of());
        loader = mock(IChunkLoader.class);
        doAnswer(_ -> {
            if (reject.get()) {
                ChunkStorageHooks.reject();
            }
            return null;
        }).when(loader).saveChunk(any(), any());
        provider = new ChunkProviderServer(world, loader, mock(IChunkGenerator.class));
        chunk = new Chunk(world, 0, 0);
        provider.loadedChunks.put(ChunkPos.asLong(0, 0), chunk);
        chunk.markDirty();
    }

    @Test
    void rejectedSaveKeepsTheChunkDirtyUntilARepairedSave() {
        provider.saveChunks(true);
        assertThat(chunk.needsSaving(false)).isTrue();

        reject.set(false);
        provider.saveChunks(true);
        assertThat(chunk.needsSaving(false)).isFalse();
    }

    @Test
    void aRejectedUnloadKeepsTheChunkAndItsEntities() {
        Index.get().set(world, Index.get().declaredField(World.class, "unloadedEntityList"), new ArrayList<>());
        Index.get().set(world, Index.get().declaredField(World.class, "tileEntitiesToBeRemoved"), new ArrayList<>());
        doCallRealMethod().when(world).unloadEntities(any());
        doCallRealMethod().when(world).markTileEntityForRemoval(any());
        Entity entity = mock(Entity.class);
        chunk.addEntity(entity);
        TileEntity tile = mock(TileEntity.class);
        chunk.getTileEntityMap().put(BlockPos.ORIGIN, tile);
        chunk.markLoaded(true);

        provider.queueUnload(chunk);
        provider.tick();
        provider.tick();

        assertThat(provider.loadedChunks).containsValue(chunk);
        assertThat(chunk.isLoaded()).isTrue();
        assertThat(chunk.needsSaving(false)).isTrue();
        assertThat(world.unloadedEntityList).isEmpty();
        assertThat(world.tileEntitiesToBeRemoved).isEmpty();

        reject.set(false);
        provider.queueUnload(chunk);
        provider.tick();
        assertThat(provider.loadedChunks).doesNotContainValue(chunk);
        assertThat(world.unloadedEntityList).containsExactly(entity);
        assertThat(world.tileEntitiesToBeRemoved).containsExactly(tile);
    }

    @Test
    void savedDataThatFailsToWriteStaysDirty(@TempDir File dir) throws IOException {
        ISaveHandler handler = mock(ISaveHandler.class);
        when(handler.getMapFileFromName(any())).thenAnswer(call -> new File(dir, call.getArgument(0) + ".dat"));
        MapStorage storage = new MapStorage(handler);
        Broken data = new Broken();
        storage.setData(data.mapName, data);
        data.markDirty();

        storage.saveAllData();
        assertThat(data.isDirty()).isTrue();
        assertThat(new File(dir, "broken.dat")).doesNotExist();

        data.broken = false;
        storage.saveAllData();
        assertThat(data.isDirty()).isFalse();
        assertThat(CompressedStreamTools.readCompressed(new FileInputStream(new File(dir, "broken.dat")))).isNotNull();
    }

    @Test
    void modsCallTheSaveMethodsWithTheirVanillaDescriptor() {
        assertThat(saveData().getReturnType()).isEqualTo(void.class);
        assertThat(saveChunkData().getReturnType()).isEqualTo(void.class);
    }

    @Test
    void aSaveThatThrowsKeepsTheChunkDirty() throws Exception {
        doThrow(new IOException("no space left")).when(loader).saveChunk(any(), any());
        provider.saveChunks(true);
        assertThat(chunk.needsSaving(false)).isTrue();
        assertThat(ChunkStorageHooks.accepted()).isTrue();
    }

    @Test
    void aRejectedSaveByAModDoesNotRejectTheNextOne() {
        Index.get().invoke(provider, saveChunkData(), chunk);
        assertThat(chunk.needsSaving(false)).isTrue();

        reject.set(false);
        provider.saveChunks(true);
        assertThat(chunk.needsSaving(false)).isFalse();

        reject.set(true);
        Index.get().invoke(provider, saveChunkData(), chunk);
        reject.set(false);
        provider.queueUnload(chunk);
        provider.tick();
        assertThat(provider.loadedChunks).doesNotContainValue(chunk);
    }

    @Test
    void aRejectedSaveWithinASaveRejectsOnlyItself() throws Exception {
        // A ChunkDataEvent.Save listener saves another chunk, which fails to save
        Chunk other = new Chunk(world, 1, 0);
        other.markDirty();
        doAnswer(call -> {
            if (call.getArgument(1) == other) {
                ChunkStorageHooks.reject();
                return null;
            }
            Index.get().invoke(provider, saveChunkData(), other);
            ChunkStorageHooks.trimChunk(new NBTTagCompound(), null);
            return null;
        }).when(loader).saveChunk(any(), any());
        provider.saveChunks(true);
        assertThat(chunk.needsSaving(false)).isFalse();
        assertThat(other.needsSaving(false)).isTrue();
    }

    private static final class Broken extends WorldSavedData {

        boolean broken = true;

        Broken() {
            super("broken");
        }

        @Override
        public void readFromNBT(NBTTagCompound nbt) { }

        @Override
        public NBTTagCompound writeToNBT(NBTTagCompound compound) {
            if (broken) {
                throw new IllegalStateException("broken");
            }
            return compound;
        }

    }

}
