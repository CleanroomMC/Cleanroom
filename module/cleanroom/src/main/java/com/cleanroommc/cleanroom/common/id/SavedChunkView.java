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

import com.cleanroommc.util.CleanroomLog;

import com.google.common.collect.MapMaker;
import org.jspecify.annotations.Nullable;

import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.nbt.NBTBase;
import net.minecraft.nbt.NBTTagByteArray;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagIntArray;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.world.chunk.BlockStateContainer;
import net.minecraft.world.chunk.NibbleArray;

import java.util.Arrays;
import java.util.concurrent.ConcurrentMap;

/**
 * Answers the 1.12 questions ({@code Blocks}, {@code Data}, {@code Add}, {@code Biomes}) on a saved chunk that only
 * holds names, for mods that read chunk NBT themselves (world maps). The answers carry this session's ids, are
 * worked out when first asked for, and are never part of the tag: writing or listing it gives the names only.
 *
 * <p>Ids above 4095 also need {@code Add2}, as in NotEnoughIDs. A section's own int {@code Palette} is hidden from
 * typed lookups, because next to {@code Blocks} it would be taken for a JEID one.</p>
 */
public final class SavedChunkView {

    private static final int SIZE = 4096;
    private static final int BIOMES = 256;

    /* What each Blocks array handed out was made from, by array identity; see {@link #load}. */
    private static final ConcurrentMap<byte[], Source> SOURCES = new MapMaker().weakKeys().makeMap();

    private SavedChunkView() { }

    /*
     * The chunk with 1.12 answers, or the same tag when it is not a chunk saved by name. Never changes the given
     * tag, which may be waiting to be written on another thread.
     */
    public static NBTTagCompound of(NBTTagCompound root) {
        if (!(root.getTag("Level") instanceof NBTTagCompound level) ||
            level instanceof View ||
            !level.hasKey(SectionBlockFormat.CHUNK_PALETTE, 9)) {
            return root;
        }
        NBTTagCompound view = new NBTTagCompound();
        for (String key : root.getKeySet()) {
            view.setTag(key, root.getTag(key));
        }
        view.setTag("Level", new Level(level));
        return view;
    }

    /*
     * Fills {@code target} from arrays a view handed out, with the exact saved states: ids past 4095 and states
     * without their own metadata survive. Cells the caller changed are read as this session's ids. Returns false
     * for any other array, which holds the ids of the world's own saved table.
     */
    public static boolean load(byte[] blocks, NibbleArray data, @Nullable NibbleArray add, BlockStateContainer target) {
        Source source = SOURCES.get(blocks);
        if (source == null) {
            return false;
        }
        SectionBlockFormat.read(source.section, target, source.states);
        for (int i = 0; i < SIZE; i++) {
            int x = i & 15;
            int y = i >> 8;
            int z = i >> 4 & 15;
            int packed = (add == null ? 0 : add.get(x, y, z)) << 12 | (blocks[i] & 255) << 4 | data.get(x, y, z);
            if (packed != (source.cells[i] & 0xFFFF)) {
                target.set(x, y, z, Block.getBlockById(packed >> 4).getStateFromMeta(packed & 15));
            }
        }
        return true;
    }

    /* A state as {@code blockId << 4 | meta} with this session's block id. */
    @SuppressWarnings("deprecation") // Cleanroom: metadata is what the 1.12 layout holds
    private static int pack(IBlockState state) {
        int id = Block.getIdFromBlock(state.getBlock());
        return id < 0 || id > 0xFFFF ? 0 : id << 4 | state.getBlock().getMetaFromState(state) & 15;
    }

    /* A saved section (not its view, which would keep the array alive) and the numbers given out for its cells. */
    private record Source(NBTTagCompound section, IBlockState[] states, int[] cells) { }

    private abstract static class View extends NBTTagCompound {

        @Override
        public NBTBase getTag(String key) {
            NBTBase saved = super.getTag(key);
            return saved != null ? saved : legacy(key);
        }

        @Override
        public byte getTagId(String key) {
            NBTBase tag = getTag(key);
            return tag == null ? 0 : tag.getId();
        }

        @Override
        public boolean hasKey(String key) {
            return getTag(key) != null;
        }

        @Override
        public byte[] getByteArray(String key) {
            return getTag(key) instanceof NBTTagByteArray array ? array.getByteArray() : new byte[0];
        }

        @Override
        public int[] getIntArray(String key) {
            return getTag(key) instanceof NBTTagIntArray array ? array.getIntArray() : new int[0];
        }

        /* The 1.12 tag for a key this chunk was not saved with, or null. */
        @Nullable
        abstract NBTBase legacy(String key);

    }

    private static final class Level extends View {

        @Nullable private volatile NBTBase biomes;

        Level(NBTTagCompound level) {
            for (String key : level.getKeySet()) {
                setTag(key, level.getTag(key));
            }
            if (super.getTag("Sections") instanceof NBTTagList sections && sections.getTagType() == 10) {
                Names names = new Names(this);
                NBTTagList views = new NBTTagList();
                for (int i = 0; i < sections.tagCount(); i++) {
                    NBTTagCompound section = sections.getCompoundTagAt(i);
                    views.appendTag(new Section(section instanceof Section view ? view.saved : section, names));
                }
                setTag("Sections", views);
            }
        }

        @Override
        public NBTTagCompound copy() {
            return new Level(super.copy());
        }

        @Override
        @Nullable
        NBTBase legacy(String key) {
            if (!key.equals("Biomes") || !super.hasKey(ChunkBiomes.PALETTE)) {
                return null;
            }
            NBTBase result = biomes;
            if (result == null) {
                biomes = result = decodeBiomes();
            }
            return result;
        }

        private NBTBase decodeBiomes() {
            ChunkBiomes saved = new ChunkBiomes(null);
            try {
                saved.readNBT(this);
            } catch (IllegalStateException e) {
                CleanroomLog.get().error("Could not give a mod the biomes of a saved chunk", e);
            }
            int[] ids = Arrays.copyOf(saved.copy(), BIOMES); // the bottom layer, like every 2D lookup
            byte[] bytes = new byte[BIOMES];
            for (int i = 0; i < BIOMES; i++) {
                if (ids[i] > 254) {
                    return new NBTTagIntArray(ids);
                }
                bytes[i] = (byte) ids[i];
            }
            return new NBTTagByteArray(bytes);
        }

    }

    private static final class Section extends View {

        private final NBTTagCompound saved;
        private final Names names;

        @Nullable private volatile Arrays112 arrays;

        /* Shares the saved section's tags instead of copying them: every chunk load makes these. */
        Section(NBTTagCompound saved, Names names) {
            this.saved = saved;
            this.names = names;
            this.tagMap = saved.tagMap;
        }

        @Override
        public boolean hasKey(String key, int type) {
            return !(type == 11 && key.equals(SectionBlockFormat.PALETTE)) && super.hasKey(key, type);
        }

        @Override
        public int[] getIntArray(String key) {
            return key.equals(SectionBlockFormat.PALETTE) ? new int[0] : super.getIntArray(key);
        }

        @Override
        public NBTTagCompound copy() {
            return new Section(super.copy(), names);
        }

        @Override
        @Nullable
        NBTBase legacy(String key) {
            return switch (key) {
                case "Blocks" -> arrays().blocks;
                case "Data" -> arrays().data;
                case "Add" -> arrays().add;
                case "Add2" -> arrays().add2;
                default -> null;
            };
        }

        private Arrays112 arrays() {
            Arrays112 result = arrays;
            if (result == null) {
                arrays = result = decode();
            }
            return result;
        }

        private Arrays112 decode() {
            try {
                return Arrays112.of(saved, names);
            } catch (IllegalStateException e) {
                CleanroomLog.get().error("Could not give a mod the blocks of a saved chunk", e);
                return Arrays112.NONE;
            }
        }

    }

    /* The chunk's block names, looked up once for all its sections. */
    private static final class Names {

        private final NBTTagCompound level;

        private volatile IBlockState @Nullable [] states;
        private volatile int @Nullable [] packed;

        Names(NBTTagCompound level) {
            this.level = level;
        }

        IBlockState[] states() {
            IBlockState[] result = states;
            if (result == null) {
                states = result = SectionBlockFormat.readChunkPalette(level);
            }
            return result;
        }

        int[] packed() {
            int[] result = packed;
            if (result == null) {
                packed = result = Arrays.stream(states()).mapToInt(SavedChunkView::pack).toArray();
            }
            return result;
        }

    }

    private record Arrays112(
        @Nullable NBTBase blocks,
        @Nullable NBTBase data,
        @Nullable NBTBase add,
        @Nullable NBTBase add2) {

        static final Arrays112 NONE = new Arrays112(null, null, null, null);

        static Arrays112 of(NBTTagCompound section, Names names) {
            int[] cells = SectionBlockFormat.readMapped(section, names.packed());
            byte[] blocks = new byte[SIZE];
            byte[] data = new byte[SIZE / 2];
            byte[] add = new byte[SIZE / 2];
            byte[] add2 = new byte[SIZE / 2];
            int all = 0;
            for (int i = 0; i < SIZE; i += 2) {
                int even = cells[i];
                int odd = cells[i + 1];
                all |= even | odd;
                blocks[i] = (byte) (even >> 4);
                blocks[i + 1] = (byte) (odd >> 4);
                data[i >> 1] = (byte) (even & 15 | (odd & 15) << 4);
                add[i >> 1] = (byte) (even >> 12 & 15 | (odd >> 12 & 15) << 4);
                add2[i >> 1] = (byte) (even >> 16 & 15 | (odd >> 16 & 15) << 4);
            }
            SOURCES.put(blocks, new Source(section, names.states(), cells));
            return new Arrays112(
                new NBTTagByteArray(blocks), new NBTTagByteArray(data),
                (all & 0xF000) == 0 ? null : new NBTTagByteArray(add),
                (all & 0xF0000) == 0 ? null : new NBTTagByteArray(add2)
            );
        }

    }

}
