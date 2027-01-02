/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.common.world;

import com.cleanroommc.cleanroom.event.Events;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import org.jspecify.annotations.Nullable;

import net.minecraft.entity.Entity;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.ClassInheritanceMultiMap;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.RegionFileCache;
import net.minecraftforge.common.ForgeChunkManager;
import net.minecraftforge.event.world.ChunkEvent;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

/**
 * Hooks called from patched Minecraft chunk storage.
 * Checks chunks before saving and backs up chunks that fail to load before they are generated again.
 */
public final class ChunkStorageHooks {

    private static final int MAX_NBT_BYTES = 512 << 20;
    private static final ThreadLocal<Boolean> REJECTED = new ThreadLocal<>();

    private ChunkStorageHooks() { }

    /**
     * Called by {@code ChunkProviderServer.saveChunkData} first. Clears a mark that an earlier save left unread, as mods
     * that call the method themselves do.
     */
    public static void begin() {
        REJECTED.remove();
    }

    /**
     * Marks this thread's current chunk save as not written.
     */
    public static void reject() {
        REJECTED.set(Boolean.TRUE);
    }

    /**
     * Whether this thread's last chunk save was written or queued, and clears the mark. Read right after
     * {@code ChunkProviderServer.saveChunkData}, whose caller keeps the chunk dirty when it was not.
     */
    public static boolean accepted() {
        boolean accepted = REJECTED.get() == null;
        REJECTED.remove();
        return accepted;
    }

    /**
     * Called by {@code ChunkProviderServer.saveChunks} after a full save, such as the one at shutdown.
     */
    public static void reportUnsaved(int unsaved, int dimension) {
        if (unsaved > 0) {
            CleanroomLog.chunkStorage()
                    .error("{} chunk(s) in dimension {} were not saved, their changes since the last readable copy "
                                    + "are not on disk",
                            unsaved, dimension);
        }
    }

    /**
     * Called by {@code ChunkProviderServer.tick} when an unloading chunk's save was rejected. The chunk stays loaded,
     * so its changes since the last readable copy are kept for a later save.
     * <p>
     * The unload already queued the chunk's entities and tile entities for removal, and those queues are drained later
     * in the tick, so this takes them back out. With Forge's dormant chunk cache a save may have moved them into the
     * cache's NBT, so the chunk loads them again from there.
     */
    public static void keepLoaded(World world, Chunk chunk) {
        chunk.unloadQueued = false;
        CleanroomLog.chunkStorage()
                .error("Chunk {}, {} in dimension {} stays loaded because it could not be saved", chunk.x, chunk.z,
                        world.provider.getDimension());
        ObjSet<Entity> entities = ObjSet.identity();
        for (ClassInheritanceMultiMap<Entity> section : chunk.getEntityLists()) {
            section.forEach(entities::add);
        }
        ObjSet<TileEntity> tiles = ObjSet.identity();
        chunk.getTileEntityMap().values().forEach(tiles::add);
        // The dormant cache empties a chunk once it holds its contents, which a save that fails early never reaches
        boolean moved = entities.isEmpty() && tiles.isEmpty();
        // Always drain any dormant copy so stale NBT is not reloaded later, even when entities stayed in-chunk
        Chunk dormant = ForgeChunkManager.fetchDormantChunk(ChunkPos.asLong(chunk.x, chunk.z), world);
        if (dormant != null && moved) {
            chunk.onLoad();
            return;
        }
        world.unloadedEntityList.removeIf(entities::contains);
        world.tileEntitiesToBeRemoved.removeIf(tiles::contains);
        chunk.markLoaded(true);
        Events.post(new ChunkEvent.Load(chunk));
    }

    /**
     * Called by {@code AnvilChunkLoader.saveChunk} once the chunk compound is complete.
     * Cuts out what cannot be saved, see {@link SaveHooks}.
     *
     * @param dimension the dimension's save directory
     */
    public static void trimChunk(NBTTagCompound chunk, File dimension) {
        // A save outside ChunkProviderServer leaves its mark unread
        REJECTED.remove();
        NBTTagCompound level = chunk.getCompoundTag("Level");
        SaveHooks.trim(chunk, dimension, level.getInteger("xPos") + "." + level.getInteger("zPos"));
    }

    /**
     * Wraps the calls of {@code AnvilChunkLoader.loadChunk__Async}. Mods redirect calls inside that method, so its body
     * stays there.
     * A stored chunk that throws or reads as nothing is copied out before the caller generates it again.
     * When the copy fails the load fails too, so the caller never generates over the only copy.
     *
     * @param dimension the dimension's save directory
     */
    public static Object @Nullable [] loadOrBackUp(File dimension, int x, int z, ChunkLoad load) throws IOException {
        Object[] data;
        try {
            data = load.load();
        } catch (IOException | RuntimeException e) {
            if (!backUp(dimension, x, z, e)) {
                throw e;
            }
            return null;
        }
        if (data == null && RegionFileCache.chunkExists(dimension, x, z) && !backUp(dimension, x, z, null)) {
            throw new IOException("Chunk " + x + ", " + z + " in " + dimension
                            + " read as nothing and could not be backed up");
        }
        return data;
    }

    /**
     * Copies the chunk's record out of its region file into {@code <dimension>/corrupted/}.
     * It is written as plain NBT when it inflates, and as the raw record otherwise.
     * A record that cannot be read is backed up as a copy of its whole region file.
     *
     * @return whether nothing is left to lose, either the stored data was copied or there was none
     */
    private static boolean backUp(File dimension, int x, int z, @Nullable Exception cause) {
        File region = new File(dimension, "region/r." + (x >> 5) + "." + (z >> 5) + ".mca");
        String name = x + "." + z + "." + System.currentTimeMillis();
        try {
            byte[] record = null;
            try {
                record = readRecord(region, x, z);
                if (record == null) {
                    return true;
                }
            } catch (IOException e) {
                cause = cause != null ? cause : e;
            }
            Path corrupted = Files.createDirectories(dimension.toPath().resolve("corrupted"));
            Path target;
            if (record == null) {
                target = corrupted.resolve(name + "." + region.getName());
                Files.copy(region.toPath(), target);
            } else {
                byte[] nbt = inflate(record);
                target = corrupted.resolve(nbt != null ? name + ".nbt" : name + ".bin");
                Files.write(target, nbt != null ? nbt : record);
            }
            CleanroomLog.chunkStorage()
                    .error("Chunk {}, {} in {} failed to load and will be generated again, it is backed up at {}", x, z,
                            dimension, target, cause);
            return true;
        } catch (IOException | RuntimeException e) {
            CleanroomLog.chunkStorage()
                    .error("Chunk {}, {} in {} failed to load and could not be backed up, it stays unloaded", x, z,
                            dimension, e);
            return false;
        }
    }

    /**
     * @return the compression byte followed by the stored data, or {@code null} when the region has no such chunk
     */
    private static byte @Nullable [] readRecord(File region, int x, int z) throws IOException {
        if (!region.isFile()) {
            return null;
        }
        try (RandomAccessFile file = new RandomAccessFile(region, "r")) {
            file.seek(4L * ((x & 31) + (z & 31) * 32));
            long sector = file.readInt() >>> 8;
            if (sector == 0) {
                return null;
            }
            file.seek(sector * 4096);
            int length = file.readInt();
            if (length <= 0 || length > file.length() - file.getFilePointer()) {
                throw new IOException("Chunk record declares " + length + " bytes, the region file is "
                                + file.length());
            }
            byte[] record = new byte[length];
            file.readFully(record);
            return record;
        }
    }

    private static byte @Nullable [] inflate(byte[] record) {
        InputStream data = new ByteArrayInputStream(record, 1, record.length - 1);
        try (InputStream in = switch (record[0]) {
            case 1 -> new GZIPInputStream(data);
            case 2 -> new InflaterInputStream(data);
            default -> throw new IOException("Unknown chunk compression " + record[0]);
        }) {
            byte[] nbt = in.readNBytes(MAX_NBT_BYTES);
            return in.read() == -1 ? nbt : null;
        } catch (IOException e) {
            return null;
        }
    }

    @FunctionalInterface
    public interface ChunkLoad {

        Object @Nullable [] load() throws IOException;

    }

}
