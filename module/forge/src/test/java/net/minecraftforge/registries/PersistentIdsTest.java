/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package net.minecraftforge.registries;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Biomes;
import net.minecraft.init.Blocks;
import net.minecraft.world.biome.Biome;
import net.minecraftforge.fml.common.registry.ForgeTestRunner;
import net.minecraftforge.fml.common.registry.MinecraftTestHarness;

import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** Numbers in other mods' files must mean the same block and biome after the installed mods change. */
@ForgeTestRunner.Isolated
@SuppressWarnings("deprecation")
public class PersistentIdsTest {

    @BeforeAll
    public static void setup() {
        MinecraftTestHarness.bootstrap();
        GameData.freezeData();
    }

    static Block install(String name) {
        ForgeRegistry<Block> blocks = RegistryManager.ACTIVE.getRegistry(GameData.BLOCKS);
        blocks.unfreeze();
        Block block = new Block(Material.ROCK).setRegistryName("persistent_test", name);
        blocks.register(block);
        blocks.freeze();
        return block;
    }

    static Biome installBiome(String name) {
        ForgeRegistry<Biome> biomes = RegistryManager.ACTIVE.getRegistry(GameData.BIOMES);
        biomes.unfreeze();
        Biome biome = new Biome(new Biome.BiomeProperties(name)) { };
        biome.setRegistryName("persistent_test", name);
        biomes.register(biome);
        biomes.freeze();
        return biome;
    }

    @Test
    public void numbersSurviveAChangedModList() {
        IBlockState state = install("m_block").getDefaultState();
        Biome biome = installBiome("m_biome");
        int before = Block.getStateId(state);
        int biomeBefore = Biome.getIdForBiome(biome);
        int saved = PersistentIds.saveState(before);
        int savedBiome = PersistentIds.saveBiome(biomeBefore);
        install("a_block"); // sorts first, so everything modded moves up
        installBiome("a_biome");
        assertThat(Block.getStateId(state)).isNotEqualTo(before);
        assertThat(Biome.getIdForBiome(biome)).isNotEqualTo(biomeBefore);
        assertThat(PersistentIds.loadState(saved)).isEqualTo(Block.getStateId(state));
        assertThat(PersistentIds.saveState(Block.getStateId(state))).isEqualTo(saved);
        assertThat(PersistentIds.loadBiome(savedBiome)).isEqualTo(Biome.getIdForBiome(biome));
        assertThat(PersistentIds.saveBiome(Biome.getIdForBiome(biome))).isEqualTo(savedBiome);
    }

    /* The very numbers are part of players' files. */
    @Test
    public void writtenNumbersNeverChange() {
        assertThat(PersistentIds.saveState(Block.getStateId(install("pinned").getDefaultState()))).isEqualTo(-1606304362);
    }

    @Test
    public void vanillaKeepsThe112Numbers() {
        ForgeRegistry<Block> blocks = RegistryManager.ACTIVE.getRegistry(GameData.BLOCKS);
        assertThat(blocks.getVanillaBaseline().get(Blocks.STRUCTURE_BLOCK.getRegistryName())).isEqualTo(255);
        blocks.getVanillaBaseline().forEach((name, id) -> {
            Block block = blocks.getValue(name);
            for (IBlockState state : block.getBlockState().getValidStates()) {
                int meta = block.getMetaFromState(state);
                int saved = PersistentIds.saveState(Block.getStateId(state));
                assertThat(saved).isEqualTo(id | meta << 12);
                assertThat(PersistentIds.loadState(saved)).isEqualTo(Block.getStateId(block.getStateFromMeta(meta)));
            }
        });
        int desert = Biome.getIdForBiome(Biomes.DESERT);
        assertThat(PersistentIds.saveBiome(desert)).isEqualTo(desert);
        assertThat(PersistentIds.loadBiome(desert)).isEqualTo(desert);
    }

    @Test
    public void missingContentIsAirAndIsKept() {
        int gone = -123456789;
        assertThat(PersistentIds.loadState(gone)).isEqualTo(gone);
        assertThat(Block.getStateById(gone)).isSameAs(Blocks.AIR.getDefaultState());
        assertThat(PersistentIds.saveState(gone)).isEqualTo(gone);
        assertThat(PersistentIds.loadState(4000)).isEqualTo(Block.getStateId(Blocks.AIR.getDefaultState()));
        assertThat(PersistentIds.loadBiome(1 << 30 | 77)).isEqualTo(-1);
        assertThat(PersistentIds.loadBiome(-1)).isEqualTo(-1);
        assertThat(PersistentIds.saveBiome(-1)).isEqualTo(-1);
    }

    @Test
    public void manyModdedStatesStayApart() {
        ForgeRegistry<Block> blocks = RegistryManager.ACTIVE.getRegistry(GameData.BLOCKS);
        blocks.unfreeze();
        for (int i = 0; i < 5000; i++) {
            blocks.register(new Block(Material.ROCK).setRegistryName("persistent_test", "many_" + i));
        }
        blocks.freeze();
        Set<Integer> saved = new HashSet<>();
        for (int id = 0; id < Block.BLOCK_STATE_IDS.size(); id++) {
            Block block = Block.getStateById(id).getBlock();
            if (block.getRegistryName().getNamespace().equals("persistent_test")) {
                assertThat(saved.add(PersistentIds.saveState(id))).isTrue();
                assertThat(PersistentIds.loadState(PersistentIds.saveState(id))).isEqualTo(id);
            }
        }
        assertThat(saved.size()).isGreaterThanOrEqualTo(5000);
    }

}
