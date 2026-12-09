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

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;

import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagDouble;
import net.minecraft.nbt.NBTTagList;

import java.util.concurrent.TimeUnit;

/**
 * Cost of checking a busy but readable chunk on every save. The chunk holds 512 entities and 1,024 tile entities,
 * each tile entity with a small inventory-shaped tree.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
@Fork(1)
public class ChunkStorageBenchmark {

    private NBTTagCompound chunk;

    private static NBTTagCompound entity(int index) {
        NBTTagCompound entity = new NBTTagCompound();
        entity.setString("id", index % 2 == 0 ? "minecraft:zombie" : "minecraft:item");
        NBTTagList position = new NBTTagList();
        position.appendTag(new NBTTagDouble(index % 16));
        position.appendTag(new NBTTagDouble(64));
        position.appendTag(new NBTTagDouble(index / 16 % 16));
        entity.setTag("Pos", position);
        entity.setInteger("Health", 20);
        entity.setInteger("Age", index);
        return entity;
    }

    private static NBTTagCompound tileEntity(int index) {
        NBTTagCompound tileEntity = new NBTTagCompound();
        tileEntity.setString("id", "minecraft:chest");
        tileEntity.setInteger("x", index % 16);
        tileEntity.setInteger("y", 64 + index / 256);
        tileEntity.setInteger("z", index / 16 % 16);
        NBTTagList items = new NBTTagList();
        for (int slot = 0; slot < 9; slot++) {
            NBTTagCompound item = new NBTTagCompound();
            item.setString("id", "minecraft:stone");
            item.setByte("Count", (byte) 1);
            item.setShort("Damage", (short) 0);
            item.setByte("Slot", (byte) slot);
            NBTTagCompound tag = new NBTTagCompound();
            tag.setString("display", "stone " + index);
            item.setTag("tag", tag);
            items.appendTag(item);
        }
        tileEntity.setTag("Items", items);
        return tileEntity;
    }

    @Setup
    public void setUp() {
        NBTTagList entities = new NBTTagList();
        for (int i = 0; i < 512; i++) {
            entities.appendTag(entity(i));
        }
        NBTTagList tileEntities = new NBTTagList();
        for (int i = 0; i < 1024; i++) {
            tileEntities.appendTag(tileEntity(i));
        }
        NBTTagCompound level = new NBTTagCompound();
        level.setInteger("xPos", 0);
        level.setInteger("zPos", 0);
        level.setTag("Entities", entities);
        level.setTag("TileEntities", tileEntities);
        level.setIntArray("Heightmap", new int[256]);
        chunk = new NBTTagCompound();
        chunk.setTag("Level", level);
    }

    @Benchmark
    public void trimChunk(Blackhole hole) {
        // A readable chunk is only checked, so nothing is written to the directory
        ChunkStorageHooks.trimChunk(chunk, null);
        hole.consume(chunk);
    }

}
