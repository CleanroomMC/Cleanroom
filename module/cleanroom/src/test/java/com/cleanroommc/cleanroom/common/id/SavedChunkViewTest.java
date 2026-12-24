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
import net.minecraft.block.material.Material;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Biomes;
import net.minecraft.init.Blocks;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.world.biome.Biome;
import net.minecraft.world.chunk.BlockStateContainer;
import net.minecraft.world.chunk.NibbleArray;
import net.minecraftforge.fml.common.registry.ForgeRegistries;
import net.minecraftforge.fml.common.registry.ForgeTestRunner;
import net.minecraftforge.fml.common.registry.MinecraftTestHarness;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Map mods read saved chunks with 1.12's keys; a chunk saved by name must give them every block and biome. */
@ForgeTestRunner.Isolated
public class SavedChunkViewTest {

    @BeforeAll
    public static void setup() {
        MinecraftTestHarness.bootstrap();
    }

    /* What a 1.12 save can hold: every state that metadata gives back. */
    private static List<IBlockState> savedStates() {
        List<IBlockState> states = new ArrayList<>();
        for (Block block : Block.REGISTRY) {
            for (IBlockState state : block.getBlockState().getValidStates()) {
                if (block.getStateFromMeta(block.getMetaFromState(state)) == state) {
                    states.add(state);
                }
            }
        }
        return states;
    }

    private static List<BlockStateContainer> sections(List<IBlockState> states, int distinct) {
        List<BlockStateContainer> sections = new ArrayList<>();
        for (int first = 0; first < states.size(); first += distinct) {
            BlockStateContainer data = new BlockStateContainer();
            for (int i = 0; i < 4096; i++) {
                data.set(i & 15, i >> 8, i >> 4 & 15, states.get((first + i % distinct) % states.size()));
            }
            sections.add(data);
        }
        return sections;
    }

    private static NBTTagCompound chunk(List<BlockStateContainer> sections) {
        NBTTagCompound level = new NBTTagCompound();
        SectionBlockFormat.ChunkPalette palette = new SectionBlockFormat.ChunkPalette();
        NBTTagList list = new NBTTagList();
        for (BlockStateContainer data : sections) {
            NBTTagCompound section = new NBTTagCompound();
            section.setInteger("Y", list.tagCount());
            section.setByteArray("BlockLight", new byte[2048]);
            SectionBlockFormat.write(data, section, palette);
            list.appendTag(section);
        }
        level.setTag("Sections", list);
        level.setTag(SectionBlockFormat.CHUNK_PALETTE, palette.toNBT());
        ChunkBiomes biomes = new ChunkBiomes(null);
        for (int i = 0; i < 256; i++) {
            biomes.set(i, Biome.getIdForBiome(i % 3 == 0 ? Biomes.DESERT : Biomes.JUNGLE));
        }
        biomes.writeNBT(level);
        NBTTagCompound root = new NBTTagCompound();
        root.setTag("Level", level);
        root.setInteger("DataVersion", 1343);
        return root;
    }

    private static byte[] bytes(NBTTagCompound tag) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        CompressedStreamTools.write(tag, new DataOutputStream(out));
        return out.toByteArray();
    }

    private static NBTTagCompound parse(byte[] saved) throws IOException {
        return CompressedStreamTools.read(new DataInputStream(new ByteArrayInputStream(saved)));
    }

    private static NBTTagCompound section(NBTTagCompound root, int index) {
        return root.getCompoundTag("Level").getTagList("Sections", 10).getCompoundTagAt(index);
    }

    private static int nibble(byte[] array, int index) {
        return array[index >> 1] >> ((index & 1) << 2) & 15;
    }

    /* Xaero's World Map 1.47: region file, own arithmetic, Block.getBlockById, JEID when an int Palette is there. */
    private static IBlockState asXaero(NBTTagCompound section, int i) {
        assertThat(section.hasKey("Blocks", 7)).isTrue();
        assertThat(section.hasKey("Palette", 11)).isFalse();
        int id = section.getByteArray("Blocks")[i] & 255;
        if (section.hasKey("Add", 7)) {
            id |= nibble(section.getByteArray("Add"), i) << 8;
        }
        if (section.hasKey("Add2", 7)) {
            id |= nibble(section.getByteArray("Add2"), i) << 12;
        }
        return Block.getBlockById(id).getStateFromMeta(nibble(section.getByteArray("Data"), i));
    }

    /* JourneyMap 6.0.12: the chunk loader's tag, through BlockStateContainer.setDataFromNBT. */
    private static BlockStateContainer asJourneyMap(NBTTagCompound section) {
        assertThat(section.hasKey("Blocks", 7) && section.hasKey("Palette", 11)).isFalse();
        NibbleArray add = section.hasKey("Add", 7) ? new NibbleArray(section.getByteArray("Add")) : null;
        BlockStateContainer data = new BlockStateContainer();
        data.setDataFromNBT(section.getByteArray("Blocks"), new NibbleArray(section.getByteArray("Data")), add);
        return data;
    }

    private static void assertSame(BlockStateContainer actual, BlockStateContainer expected) {
        for (int i = 0; i < 4096; i++) {
            assertThat(actual.get(i & 15, i >> 8, i >> 4 & 15)).isSameAs(expected.get(i & 15, i >> 8, i >> 4 & 15));
        }
    }

    @Test
    public void mapModsGetEverySavedBlock() throws IOException {
        List<IBlockState> states = savedStates();
        assertThat(states.size()).isGreaterThan(1000);
        for (int distinct : new int[] { 1, 16, 300, states.size() }) {
            List<BlockStateContainer> sections = sections(distinct == 1 ? states.subList(0, 40) : states, distinct);
            NBTTagCompound root = parse(bytes(chunk(sections)));
            for (int s = 0; s < sections.size(); s++) {
                for (int i = 0; i < 4096; i++) {
                    assertThat(asXaero(section(root, s), i)).isSameAs(sections.get(s).get(i & 15, i >> 8, i >> 4 & 15));
                }
                assertSame(asJourneyMap(section(root, s)), sections.get(s));
            }
        }
    }

    /* JourneyMap's route keeps states metadata cannot name, and honours cells the mod changed. */
    @Test
    @SuppressWarnings("deprecation")
    public void setDataFromNBTGetsExactStates() throws IOException {
        List<IBlockState> all = new ArrayList<>();
        for (Block block : Block.REGISTRY) {
            all.addAll(block.getBlockState().getValidStates());
        }
        assertThat(all.size()).isGreaterThan(savedStates().size());
        List<BlockStateContainer> sections = sections(all, 512);
        NBTTagCompound root = parse(bytes(chunk(sections)));
        for (int s = 0; s < sections.size(); s++) {
            assertSame(asJourneyMap(section(root, s)), sections.get(s));
        }
        NBTTagCompound edited = section(root, 0);
        edited.getByteArray("Blocks")[7] = (byte) Block.getIdFromBlock(Blocks.GOLD_BLOCK);
        edited.getByteArray("Data")[3] &= 0x0F;
        if (edited.hasKey("Add", 7)) {
            edited.getByteArray("Add")[3] &= 0x0F;
        }
        assertThat(asJourneyMap(edited).get(7, 0, 0)).isSameAs(Blocks.GOLD_BLOCK.getDefaultState());
    }

    /* Packs past 1.12's 4096 blocks: Xaero reads the NotEnoughIDs nibbles, JourneyMap gets the exact states. */
    @Test
    public void blockIdsPast4095() throws IOException {
        List<IBlockState> states = new ArrayList<>();
        for (int i = 0; i < 4200; i++) {
            Block block = new Block(Material.ROCK).setRegistryName("cleanroom_test", "many_" + i);
            ForgeRegistries.BLOCKS.register(block);
            states.add(block.getDefaultState());
        }
        assertThat(states).anyMatch(state -> Block.getIdFromBlock(state.getBlock()) > 4095);
        List<BlockStateContainer> sections = sections(states, 1024);
        NBTTagCompound root = parse(bytes(chunk(sections)));
        for (int s = 0; s < sections.size(); s++) {
            for (int i = 0; i < 4096; i++) {
                assertThat(asXaero(section(root, s), i)).isSameAs(sections.get(s).get(i & 15, i >> 8, i >> 4 & 15));
            }
            assertSame(asJourneyMap(section(root, s)), sections.get(s));
        }
    }

    /* A world from before the names keeps its id table; ids we made up this session must not go through it. */
    @Test
    public void upgradedWorldsDoNotTranslateTwice() throws IOException {
        List<BlockStateContainer> sections = sections(List.of(Blocks.STONE.getDefaultState()), 1);
        NBTTagCompound root = parse(bytes(chunk(sections)));
        NBTTagCompound entry = new NBTTagCompound();
        entry.setString("K", "minecraft:gold_block");
        entry.setInteger("V", Block.getIdFromBlock(Blocks.STONE));
        NBTTagList ids = new NBTTagList();
        ids.appendTag(entry);
        NBTTagCompound blocks = new NBTTagCompound();
        blocks.setTag("ids", ids);
        NBTTagCompound registries = new NBTTagCompound();
        registries.setTag("minecraft:blocks", blocks);
        LegacyIds.install(registries);
        try {
            assertThat(LegacyIds.block(Block.getIdFromBlock(Blocks.STONE))).isSameAs(Blocks.GOLD_BLOCK);
            assertSame(asJourneyMap(section(root, 0)), sections.get(0));
        } finally {
            LegacyIds.clear();
        }
    }

    @Test
    public void biomesComeBackAsIds() throws IOException {
        NBTTagCompound level = parse(bytes(chunk(sections(savedStates(), 300)))).getCompoundTag("Level");
        assertThat(level.hasKey("Biomes", 7)).isTrue();
        byte[] biomes = level.getByteArray("Biomes");
        assertThat(biomes).hasSize(256);
        for (int i = 0; i < 256; i++) {
            assertThat(Biome.getBiome(biomes[i] & 255)).isSameAs(i % 3 == 0 ? Biomes.DESERT : Biomes.JUNGLE);
        }
    }

    /* The game's own read, and the bytes of a chunk written back, are the same as without the view. */
    @Test
    public void savedFormatIsUntouched() throws IOException {
        List<BlockStateContainer> sections = sections(savedStates(), 300);
        byte[] saved = bytes(chunk(sections));
        NBTTagCompound root = parse(saved);
        asXaero(section(root, 0), 0);
        root.getCompoundTag("Level").getByteArray("Biomes");
        assertThat(root).isEqualTo(chunk(sections));
        assertThat(parse(bytes(root))).isEqualTo(chunk(sections));
        assertThat(section(root, 0).getKeySet()).doesNotContain("Blocks", "Data", "Add", "Add2");
        assertThat(root.getCompoundTag("Level").getKeySet()).doesNotContain("Biomes");
        IBlockState[] palette = SectionBlockFormat.readChunkPalette(root.getCompoundTag("Level"));
        for (int s = 0; s < sections.size(); s++) {
            BlockStateContainer data = new BlockStateContainer();
            SectionBlockFormat.read(section(root, s), data, palette);
            assertSame(data, sections.get(s));
        }
    }

    @Test
    public void copiesStillAnswer() throws IOException {
        List<BlockStateContainer> sections = sections(savedStates(), 300);
        NBTTagCompound copy = parse(bytes(chunk(sections))).copy();
        assertThat(copy).isEqualTo(chunk(sections));
        assertThat(asXaero(section(copy, 1), 5)).isSameAs(sections.get(1).get(5, 0, 0));
        assertThat(copy.getCompoundTag("Level").getByteArray("Biomes")).hasSize(256);
    }

    /* A chunk waiting to be written is shared with the writing thread: a view must not change it. */
    @Test
    public void pendingChunkIsNotChanged() {
        NBTTagCompound pending = chunk(sections(savedStates(), 300));
        NBTTagCompound level = pending.getCompoundTag("Level");
        NBTTagCompound view = SavedChunkView.of(pending);
        assertThat(section(view, 0).hasKey("Blocks", 7)).isTrue();
        assertThat(pending.getCompoundTag("Level")).isSameAs(level);
        assertThat(section(pending, 0).hasKey("Blocks")).isFalse();
        assertThat(SavedChunkView.of(view)).isSameAs(view);
    }

    @Test
    public void otherTagsAreLeftAlone() throws IOException {
        NBTTagCompound section = new NBTTagCompound();
        section.setByteArray("Blocks", new byte[4096]);
        section.setIntArray("Palette", new int[] { 16 });
        NBTTagList list = new NBTTagList();
        list.appendTag(section);
        NBTTagCompound level = new NBTTagCompound();
        level.setTag("Sections", list);
        NBTTagCompound root = new NBTTagCompound();
        root.setTag("Level", level);
        assertThat(SavedChunkView.of(root)).isSameAs(root);
        assertThat(section(parse(bytes(root)), 0).getIntArray("Palette")).containsExactly(16);
        assertThat(section(parse(bytes(root)), 0).getClass()).isEqualTo(NBTTagCompound.class);
    }

    /* A damaged section looks as empty as it did before, instead of throwing inside the mod. */
    @Test
    public void damagedSectionHasNoBlocks() {
        NBTTagCompound root = chunk(sections(savedStates(), 300));
        section(root, 0).setIntArray(SectionBlockFormat.PALETTE, new int[] { 1 << 20 });
        NBTTagCompound view = SavedChunkView.of(root);
        assertThat(section(view, 0).hasKey("Blocks", 7)).isFalse();
        assertThat(section(view, 0).getByteArray("Blocks")).isEmpty();
        assertThat(section(view, 1).hasKey("Blocks", 7)).isTrue();
    }

    @Test
    public void severalThreadsMayAskAtOnce() throws Exception {
        List<BlockStateContainer> sections = sections(savedStates(), 300);
        NBTTagCompound root = parse(bytes(chunk(sections)));
        byte[] expected = section(parse(bytes(chunk(sections))), 0).getByteArray("Blocks");
        boolean[] same = new boolean[8];
        Thread[] threads = new Thread[same.length];
        for (int t = 0; t < threads.length; t++) {
            int index = t;
            threads[t] = new Thread(() -> same[index] = Arrays.equals(
                section(root, 0).getByteArray("Blocks"), expected
            ));
            threads[t].start();
        }
        for (Thread thread : threads) {
            thread.join();
        }
        assertThat(same).containsOnly(true);
    }

}
