/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.common.id;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.network.PacketBuffer;
import net.minecraft.util.BitArray;
import net.minecraft.world.chunk.BlockStateContainer;
import net.minecraft.world.chunk.IBlockStatePalette;
import net.minecraftforge.fml.common.registry.ForgeTestRunner;
import net.minecraftforge.fml.common.registry.MinecraftTestHarness;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Renderers and other mods read a section's palette, width and packed longs directly, with vanilla 1.12's arithmetic.
 * They must find every block without knowing about Cleanroom's storage, however the section came to be.
 */
@ForgeTestRunner.Isolated
public class DirectStorageReadTest {

    private static final int[] DISTINCT = { 1, 2, 15, 16, 17, 33, 100, 255, 256, 300, 1024 };

    @BeforeAll
    public static void setup() {
        MinecraftTestHarness.bootstrap();
    }

    private static List<IBlockState> states() {
        List<IBlockState> states = new ArrayList<>();
        for (Block block : Block.REGISTRY) {
            states.addAll(block.getBlockState().getValidStates());
        }
        return states;
    }

    private static Object field(BlockStateContainer data, Class<?> type) throws ReflectiveOperationException {
        for (Field field : BlockStateContainer.class.getDeclaredFields()) {
            if (field.getType() == type && !Modifier.isStatic(field.getModifiers())) {
                field.setAccessible(true);
                return field.get(data);
            }
        }
        throw new AssertionError("no field of type " + type);
    }

    /* net.minecraft.util.BitArray.getAt as 1.12.2 ships it */
    private static int vanillaGetAt(long[] longs, int bits, int index) {
        long max = (1L << bits) - 1L;
        int i = index * bits;
        int j = i / 64;
        int k = ((index + 1) * bits - 1) / 64;
        int l = i % 64;
        if (j == k) {
            return (int) (longs[j] >>> l & max);
        }
        return (int) ((longs[j] >>> l | longs[k] << 64 - l) & max);
    }

    private static void assertReadableDirectly(BlockStateContainer data, String what) throws Exception {
        BitArray storage = (BitArray) field(data, BitArray.class);
        assertThat(storage).as(what + ": storage").isNotNull();
        int bits = (int) field(data, int.class);
        assertThat(bits).as(what + ": bits").isGreaterThanOrEqualTo(4);
        IBlockStatePalette palette = (IBlockStatePalette) field(data, IBlockStatePalette.class);
        assertThat(palette.getBlockState(0)).as(what + ": entry 0").isSameAs(Blocks.AIR.getDefaultState());
        long[] longs = storage.getBackingLongArray();
        assertThat(longs.length).as(what + ": longs").isEqualTo(bits * 64);
        for (int i = 0; i < 4096; i++) {
            assertThat(palette.getBlockState(vanillaGetAt(longs, bits, i)))
                .as(what + ": cell " + i)
                .isSameAs(data.get(i & 15, i >> 8, i >> 4 & 15));
        }
    }

    private static BlockStateContainer filled(int distinct, int first) {
        List<IBlockState> states = states();
        BlockStateContainer data = new BlockStateContainer();
        for (int i = 0; i < 4096; i++) {
            data.set(i & 15, i >> 8, i >> 4 & 15, states.get(first + i % distinct));
        }
        return data;
    }

    private static BlockStateContainer saved(BlockStateContainer data) {
        SectionBlockFormat.ChunkPalette palette = new SectionBlockFormat.ChunkPalette();
        NBTTagCompound section = new NBTTagCompound();
        SectionBlockFormat.write(data, section, palette);
        NBTTagCompound chunk = new NBTTagCompound();
        chunk.setTag(SectionBlockFormat.CHUNK_PALETTE, palette.toNBT());
        BlockStateContainer back = new BlockStateContainer();
        SectionBlockFormat.read(section, back, SectionBlockFormat.readChunkPalette(chunk));
        return back;
    }

    private static BlockStateContainer sent(BlockStateContainer data, BlockStateContainer into) {
        PacketBuffer buf = new PacketBuffer(io.netty.buffer.Unpooled.buffer());
        data.write(buf);
        into.read(buf);
        assertThat(buf.readableBytes()).isZero();
        return into;
    }

    @Test
    public void bitArrayKeepsVanillasLayout() {
        java.util.Random random = new java.util.Random(1);
        for (int bits = 1; bits <= 20; bits++) {
            BitArray array = new BitArray(bits, 4096);
            int[] expected = new int[4096];
            for (int i = 0; i < 4096; i++) {
                expected[i] = random.nextInt(1 << bits);
                array.setAt(i, expected[i]);
            }
            assertThat(array.getBackingLongArray()).as("bits " + bits).hasSize(bits * 64);
            for (int i = 0; i < 4096; i++) {
                assertThat(vanillaGetAt(array.getBackingLongArray(), bits, i)).isEqualTo(expected[i]);
            }
        }
    }

    @Test
    public void sectionsBuiltBlockByBlock() throws Exception {
        assertReadableDirectly(new BlockStateContainer(), "new section");
        for (int distinct : DISTINCT) {
            assertReadableDirectly(filled(distinct, 0), distinct + " states");
            assertReadableDirectly(filled(distinct, 1), distinct + " states without air");
        }
    }

    @Test
    public void sectionsLoadedFromASave() throws Exception {
        for (int distinct : DISTINCT) {
            BlockStateContainer data = filled(distinct, 1);
            BlockStateContainer back = saved(data);
            assertReadableDirectly(back, "saved " + distinct);
            for (int i = 0; i < 4096; i++) {
                assertThat(back.get(i & 15, i >> 8, i >> 4 & 15)).isSameAs(data.get(i & 15, i >> 8, i >> 4 & 15));
            }
        }
        BlockStateContainer stone = new BlockStateContainer();
        stone.loadLocalPalette(new IBlockState[] { Blocks.STONE.getDefaultState() }, 0);
        assertReadableDirectly(stone, "uniform stone");
        assertReadableDirectly(saved(stone), "saved uniform stone");
    }

    /* Into containers that already hold something: the client reuses them, and a uniform one must not be written to. */
    @Test
    public void sectionsReceivedInAPacket() throws Exception {
        BlockStateContainer stone = new BlockStateContainer();
        stone.loadLocalPalette(new IBlockState[] { Blocks.STONE.getDefaultState() }, 0);
        for (int distinct : DISTINCT) {
            BlockStateContainer data = filled(distinct, 1);
            for (BlockStateContainer into : new BlockStateContainer[] {
                new BlockStateContainer(),
                saved(stone),
                filled(3, 5),
                filled(40, 5)
            }) {
                BlockStateContainer back = sent(data, into);
                assertReadableDirectly(back, "sent " + distinct);
                for (int i = 0; i < 4096; i++) {
                    assertThat(back.get(i & 15, i >> 8, i >> 4 & 15)).isSameAs(data.get(i & 15, i >> 8, i >> 4 & 15));
                }
                assertReadableDirectly(sent(stone, into), "uniform after " + distinct);
                assertThat(into.get(7, 7, 7)).isSameAs(Blocks.STONE.getDefaultState());
            }
        }
        assertThat(new BlockStateContainer().get(1, 2, 3)).isSameAs(Blocks.AIR.getDefaultState());
        assertThat(stone.get(1, 2, 3)).isSameAs(Blocks.STONE.getDefaultState());
    }

    /* A server may still send the 5 to 7 bit widths vanilla uses. */
    @Test
    public void vanillaWidthsAreAcceptedFromThePacket() throws Exception {
        List<IBlockState> states = states();
        for (int bits = 5; bits <= 8; bits++) {
            int entries = (1 << bits) - 3;
            PacketBuffer buf = new PacketBuffer(io.netty.buffer.Unpooled.buffer());
            buf.writeByte(bits);
            buf.writeVarInt(entries);
            for (int i = 0; i < entries; i++) {
                buf.writeVarInt(Block.BLOCK_STATE_IDS.get(states.get(i)));
            }
            long[] longs = new long[bits * 64];
            for (int i = 0; i < 4096; i++) {
                for (int b = 0; b < bits; b++) {
                    int at = i * bits + b;
                    longs[at >> 6] |= (long) (i % entries >> b & 1) << (at & 63);
                }
            }
            buf.writeLongArray(longs);
            BlockStateContainer back = new BlockStateContainer();
            back.read(buf);
            assertReadableDirectly(back, "vanilla width " + bits);
            for (int i = 0; i < 4096; i++) {
                assertThat(back.get(i & 15, i >> 8, i >> 4 & 15)).isSameAs(states.get(i % entries));
            }
        }
    }

}
