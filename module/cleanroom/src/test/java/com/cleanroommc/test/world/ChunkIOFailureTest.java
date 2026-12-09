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

import zone.rong.imaginebreaker.Index;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.datafix.DataFixer;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.World;
import net.minecraft.world.chunk.storage.AnvilChunkLoader;
import net.minecraft.world.chunk.storage.RegionFileCache;
import net.minecraft.world.gen.ChunkProviderServer;
import net.minecraft.world.storage.ThreadedFileIOBase;
import net.minecraftforge.common.chunkio.ChunkIOExecutor;

import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class ChunkIOFailureTest {

    private static final World WORLD = mock(World.class);
    private static final ChunkProviderServer PROVIDER = mock(ChunkProviderServer.class);

    @TempDir Path dir;

    /**
     * Ticks until a queued load finishes, returning what the finishing tick threw.
     */
    private static RuntimeException tickUntil(AtomicInteger callbacks) throws InterruptedException {
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (System.nanoTime() < deadline) {
            try {
                ChunkIOExecutor.tick();
            } catch (RuntimeException e) {
                return e;
            }
            if (callbacks.get() > 0) {
                return null;
            }
            Thread.sleep(5);
        }
        throw new AssertionError("The queued chunk load never finished");
    }

    @Test
    void aFailedAsyncLoadThrowsOnceAndRunsNoCallback() throws Exception {
        AnvilChunkLoader loader = mock(AnvilChunkLoader.class);
        when(loader.loadChunk__Async(any(), eq(5), eq(5))).thenThrow(new IOException("boom"));
        // The chunk's data can't be backed up, so the load has to fail
        Path region = Files.createDirectories(dir.resolve("region")).resolve("r.0.0.mca");
        Files.write(region, new byte[] { 1 });
        Files.createFile(dir.resolve("corrupted"));
        Index.get().set(loader, Index.get().declaredField(AnvilChunkLoader.class, "chunkSaveLocation"), dir.toFile());
        AtomicInteger callbacks = new AtomicInteger();
        ChunkIOExecutor.queueChunkLoad(WORLD, loader, PROVIDER, 5, 5, callbacks::incrementAndGet);

        RuntimeException failure = tickUntil(callbacks);
        assertThat(failure).hasMessageContaining("(5, 5)").hasRootCauseMessage("boom");
        assertThat(callbacks).hasValue(0);
        ChunkIOExecutor.tick();
        assertThat(callbacks).hasValue(0);
    }

    @Test
    void aBrokenLoadWithNothingToLoseGeneratesTheChunk() throws Exception {
        AnvilChunkLoader loader = mock(AnvilChunkLoader.class);
        when(loader.loadChunk__Async(any(), eq(7), eq(7))).thenThrow(new IOException("boom"));
        Index.get().set(loader, Index.get().declaredField(AnvilChunkLoader.class, "chunkSaveLocation"), dir.toFile());
        AtomicInteger callbacks = new AtomicInteger();
        ChunkIOExecutor.queueChunkLoad(WORLD, loader, PROVIDER, 7, 7, callbacks::incrementAndGet);

        assertThat(tickUntil(callbacks)).isNull();
        assertThat(callbacks).hasValue(1);
    }

    @Test
    void aChunkSavedAgainDuringItsWriteKeepsTheNewerSave() throws Exception {
        PendingLoader loader = new PendingLoader(dir.toFile());
        Set<?> writing = (Set<?>) Index.get()
                .get(loader, Index.get().declaredField(AnvilChunkLoader.class, "chunksBeingSaved"));
        // The write needs this lock, so the first save waits in the middle of it
        synchronized (RegionFileCache.class) {
            loader.save(1);
            while (writing.isEmpty()) {
                Thread.onSpinWait();
            }
            loader.save(2);
        }
        ThreadedFileIOBase.getThreadedIOInstance().waitForFinish();
        try (DataInputStream in = RegionFileCache.getChunkInputStream(dir.toFile(), 3, 4)) {
            assertThat(CompressedStreamTools.read(in).getInteger("version")).isEqualTo(2);
        } finally {
            RegionFileCache.clearRegionFileReferences();
        }
    }

    private static final class PendingLoader extends AnvilChunkLoader {

        PendingLoader(File folder) {
            super(folder, new DataFixer(1343));
        }

        void save(int version) {
            NBTTagCompound chunk = new NBTTagCompound();
            chunk.setInteger("version", version);
            addChunkToPending(new ChunkPos(3, 4), chunk);
        }

    }

}
