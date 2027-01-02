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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.world.chunk.storage.RegionFileCache;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public class ChunkStorageHooksTest {

    @TempDir File dimension;

    private static NBTTagCompound chunk(NBTTagCompound... tileEntities) {
        NBTTagList list = new NBTTagList();
        for (NBTTagCompound tileEntity : tileEntities) {
            list.appendTag(tileEntity);
        }
        NBTTagCompound level = new NBTTagCompound();
        level.setTag("TileEntities", list);
        NBTTagCompound chunk = new NBTTagCompound();
        chunk.setTag("Level", level);
        return chunk;
    }

    /**
     * A tile entity whose deepest compound sits at {@code depth} once placed in a chunk.
     */
    private static NBTTagCompound nested(int depth) {
        NBTTagCompound root = new NBTTagCompound();
        root.setString("id", String.valueOf(depth));
        NBTTagCompound tag = root;
        for (int i = 3; i < depth; i++) {
            NBTTagCompound child = new NBTTagCompound();
            tag.setTag("c", child);
            tag = child;
        }
        return root;
    }

    private static NBTTagCompound readBack(NBTTagCompound chunk) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        CompressedStreamTools.write(chunk, new DataOutputStream(out));
        return CompressedStreamTools.read(new DataInputStream(new ByteArrayInputStream(out.toByteArray())));
    }

    @Test
    void aBadItemLeavesTheRestOfItsChest() throws IOException {
        NBTTagCompound deep = nested(513);
        deep.setString("id", "minecraft:stone");
        deep.setByte("Count", (byte) 1);
        NBTTagCompound stone = new NBTTagCompound();
        stone.setString("id", "minecraft:stone");
        stone.setByte("Count", (byte) 1);
        NBTTagList items = new NBTTagList();
        items.appendTag(stone);
        items.appendTag(deep);
        NBTTagCompound chest = new NBTTagCompound();
        chest.setTag("Items", items);
        NBTTagCompound chunk = chunk(chest);

        ChunkStorageHooks.trimChunk(chunk, dimension);

        NBTTagList saved = chunk.getCompoundTag("Level")
                .getTagList("TileEntities", 10)
                .getCompoundTagAt(0)
                .getTagList("Items", 10);
        assertThat(saved.getCompoundTagAt(0)).isEqualTo(stone);
        assertThat(saved.getCompoundTagAt(1).getKeySet()).containsExactly("Count");
        assertThat(readBack(chunk)).isEqualTo(chunk);
    }

    @Test
    void backsUpChunkThatFailsToLoad() throws IOException {
        NBTTagCompound stored = new NBTTagCompound();
        stored.setString("broken", "yes");
        try (DataOutputStream out = RegionFileCache.getChunkOutputStream(dimension, 33, -2)) {
            CompressedStreamTools.write(stored, out);
        }
        try {
            assertThat(ChunkStorageHooks.loadOrBackUp(dimension, 33, -2, () -> {
                throw new IOException("bad");
            })).isNull();
        } finally {
            RegionFileCache.clearRegionFileReferences();
        }

        try (var files = Files.list(dimension.toPath().resolve("corrupted"))) {
            List<Path> backups = files.toList();
            assertThat(backups)
                    .singleElement()
                    .satisfies(path -> assertThat(path.getFileName().toString()).startsWith("33.-2.").endsWith(".nbt"));
            assertThat(CompressedStreamTools.read(new DataInputStream(
                    Files.newInputStream(backups.getFirst())))).isEqualTo(stored);
        }
    }

    @Test
    void failedBackupFailsTheLoad() throws IOException {
        try (DataOutputStream out = RegionFileCache.getChunkOutputStream(dimension, -8, -12)) {
            CompressedStreamTools.write(new NBTTagCompound(), out);
        }
        Files.writeString(dimension.toPath().resolve("corrupted"), "blocks the backup directory");
        try {
            assertThatThrownBy(() -> ChunkStorageHooks.loadOrBackUp(dimension, -8, -12, () -> {
                throw new IOException("bad");
            })).isInstanceOf(IOException.class).hasMessage("bad");
            assertThatThrownBy(() -> ChunkStorageHooks.loadOrBackUp(dimension, -8, -12,
                    () -> null)).isInstanceOf(IOException.class);
            assertThat(RegionFileCache.chunkExists(dimension, -8, -12)).isTrue();
        } finally {
            RegionFileCache.clearRegionFileReferences();
        }
    }

}
