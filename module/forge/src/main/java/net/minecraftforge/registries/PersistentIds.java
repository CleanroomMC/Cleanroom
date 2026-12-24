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

import com.google.common.hash.Hashing;

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;

import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.world.biome.Biome;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Numbers for block states and biomes that mean the same in every session, for mods that write ids to their own
 * files. Runtime ids follow the set of installed blocks, so a file holding them is misread once that set changes.
 *
 * <p>Vanilla content keeps the number 1.12 gave it ({@code meta << 12 | blockId}, biome id), so files from before
 * still read right. Everything else gets a hash of its name, which needs no table on disk. Those are negative for
 * states and at least 2^30 for biomes, clear of any runtime id.</p>
 */
public final class PersistentIds {

    private static final int NONE = -1;
    private static final int STATE_BIT = 1 << 31;
    private static final int BIOME_BIT = 1 << 30;

    /* One numbering's translation; {@code token} is the registry numbering it was built from. */
    private record Table(Object token, int[] toSaved, Int2IntOpenHashMap toRuntime) { }

    private static volatile Table states = new Table(null, new int[0], new Int2IntOpenHashMap());
    private static volatile Table biomes = states;

    private PersistentIds() { }

    /* The number to write for {@code Block.getStateId(state)}; a number {@link #loadState} did not know is kept. */
    public static int saveState(int runtimeId) {
        int[] saved = states().toSaved;
        return runtimeId >= 0 && runtimeId < saved.length ? saved[runtimeId] : runtimeId;
    }

    /*
     * The runtime id for a written number. A block that is not installed gives back the negative number itself,
     * which {@code Block.getStateById} shows as air and {@link #saveState} writes again unchanged.
     */
    public static int loadState(int saved) {
        int id = states().toRuntime.get(saved);
        return id != NONE ? id : saved < 0 ? saved : Block.getStateId(Blocks.AIR.getDefaultState());
    }

    public static int saveBiome(int runtimeId) {
        int[] saved = biomes().toSaved;
        return runtimeId >= 0 && runtimeId < saved.length ? saved[runtimeId] : NONE;
    }

    /* The runtime biome id for a written number, or -1 (no biome) when it is not installed. */
    public static int loadBiome(int saved) {
        return biomes().toRuntime.get(saved);
    }

    private static int hash(String name) {
        return Hashing.murmur3_32_fixed().hashString(name, StandardCharsets.UTF_8).asInt();
    }

    private static Table states() {
        ForgeRegistry<Block> registry = RegistryManager.ACTIVE.getRegistry(GameData.BLOCKS);
        Table table = states;
        return table.token == registry.numberingToken() ? table : buildStates(registry);
    }

    @SuppressWarnings("deprecation") // Cleanroom: vanilla states are written with 1.12's metadata
    private static synchronized Table buildStates(ForgeRegistry<Block> registry) {
        Object token = registry.numberingToken();
        int[] toSaved = new int[Block.BLOCK_STATE_IDS.size()];
        Int2IntOpenHashMap toRuntime = new Int2IntOpenHashMap(toSaved.length);
        toRuntime.defaultReturnValue(NONE);
        for (int id = 0; id < toSaved.length; id++) {
            IBlockState state = Block.BLOCK_STATE_IDS.getByValue(id);
            Integer vanilla = registry.getVanillaBaseline().get(state.getBlock().getRegistryName());
            toSaved[id] = vanilla == null
                ? hash(state.toString()) | STATE_BIT
                : state.getBlock().getMetaFromState(state) << 12 | vanilla;
            if (vanilla == null) {
                toRuntime.putIfAbsent(toSaved[id], id);
            }
        }
        registry.getVanillaBaseline().forEach((name, vanilla) -> {
            Block block = registry.getValue(name); // by name: a few runtime ids differ from 1.12's
            for (int meta = 0; meta < 16; meta++) {
                toRuntime.put(meta << 12 | vanilla, stateOf(block, meta));
            }
        });
        return states = new Table(token, toSaved, toRuntime);
    }

    /* Metadata 1.12 never wrote may be rejected by the block. */
    @SuppressWarnings("deprecation")
    private static int stateOf(Block block, int meta) {
        try {
            return Block.getStateId(block.getStateFromMeta(meta));
        } catch (RuntimeException e) {
            return Block.getStateId(block.getDefaultState());
        }
    }

    private static Table biomes() {
        ForgeRegistry<Biome> registry = RegistryManager.ACTIVE.getRegistry(GameData.BIOMES);
        Table table = biomes;
        return table.token == registry.numberingToken() ? table : buildBiomes(registry);
    }

    private static synchronized Table buildBiomes(ForgeRegistry<Biome> registry) {
        Object token = registry.numberingToken();
        int size = 0;
        for (Biome biome : registry) {
            size = Math.max(size, registry.getID(biome) + 1);
        }
        int[] toSaved = new int[size];
        Arrays.fill(toSaved, NONE);
        Int2IntOpenHashMap toRuntime = new Int2IntOpenHashMap(size);
        toRuntime.defaultReturnValue(NONE);
        for (Biome biome : registry) {
            int id = registry.getID(biome);
            Integer vanilla = registry.getVanillaBaseline().get(biome.getRegistryName());
            toSaved[id] = vanilla == null
                ? hash(biome.getRegistryName().toString()) & BIOME_BIT - 1 | BIOME_BIT
                : vanilla;
            toRuntime.putIfAbsent(toSaved[id], id);
        }
        return biomes = new Table(token, toSaved, toRuntime);
    }

}
