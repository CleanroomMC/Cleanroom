/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata.client;

import zone.rong.imaginebreaker.Index;
import zone.rong.imaginebreaker.api.ImagineBreaker;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.block.Block;
import net.minecraft.block.BlockFire;
import net.minecraft.block.BlockLeaves;
import net.minecraft.block.BlockOldLeaf;
import net.minecraft.block.BlockRedstoneWire;
import net.minecraft.block.BlockStoneSlab;
import net.minecraft.block.properties.IProperty;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.renderer.block.model.ModelResourceLocation;
import net.minecraft.client.renderer.block.statemap.BlockStateMapper;
import net.minecraft.client.renderer.block.statemap.StateMap;
import net.minecraft.init.Blocks;
import net.minecraft.init.Bootstrap;

import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Which model each block state takes, against vanilla's own walk over the states.
 */
class StateVariantsTest {

    private static final List<IBlockState> ASKED = new ArrayList<>();

    // Called from the generated subclass
    public static ModelResourceLocation location(IBlockState state) {
        ASKED.add(state);
        return new ModelResourceLocation("mod:wire", "meta=" + Block.getStateId(state));
    }

    @BeforeAll
    static void bootstrap() {
        Bootstrap.register();
    }

    /**
     * {@code StateMapperBase.getPropertyString} as vanilla wrote it.
     */
    private static String variant(IBlockState state) {
        return state.getProperties().isEmpty()
                ? "normal"
                : state.getProperties()
                        .entrySet()
                        .stream()
                        .map(entry -> entry.getKey().getName() + '=' + name(entry.getKey(), entry.getValue()))
                        .collect(Collectors.joining(","));
    }

    @SuppressWarnings("unchecked")
    private static <T extends Comparable<T>> String name(IProperty<T> property, Comparable<?> value) {
        return property.getName((T) value);
    }

    private static Map<IBlockState, ModelResourceLocation> each(Block block,
            Function<IBlockState, ModelResourceLocation> location) {
        Map<IBlockState, ModelResourceLocation> map = new LinkedHashMap<>();
        block.getBlockState().getValidStates().forEach(state -> map.put(state, location.apply(state)));
        return map;
    }

    private static Map<IBlockState, ModelResourceLocation> vanilla(Block block) {
        return each(block, state -> new ModelResourceLocation(Block.REGISTRY.getNameForObject(block), variant(state)));
    }

    @Test
    void everyBlockMapsAsVanillaMapsIt() {
        for (Block block : Block.REGISTRY) {
            assertThat(StateVariants.defaults(block)).as(block.toString()).containsExactlyEntriesOf(vanilla(block));
        }
        assertThat(Block.REGISTRY.getKeys()).hasSizeGreaterThan(200);
    }

    @Test
    void stateMapsMapAsTheirOwnMethodDoes() {
        Map<Block, StateMap.Builder> mappers = Map.of(Blocks.LEAVES,
                new StateMap.Builder()
                        .withName(BlockOldLeaf.VARIANT)
                        .withSuffix("_leaves")
                        .ignore(BlockLeaves.CHECK_DECAY, BlockLeaves.DECAYABLE),
                Blocks.REDSTONE_WIRE, new StateMap.Builder().ignore(BlockRedstoneWire.POWER), Blocks.FIRE,
                new StateMap.Builder().ignore(BlockFire.AGE).withSuffix("_lit"), Blocks.DIRT,
                new StateMap.Builder().ignore(BlockLeaves.DECAYABLE));
        Method vanilla = Index.get().declaredMethod(StateMap.class, "getModelResourceLocation", IBlockState.class);
        mappers.forEach((block, builder) -> {
            StateMap mapper = builder.build();
            assertThat(mapper.putStateModelLocations(block))
                    .as(block.toString())
                    .containsExactlyEntriesOf(each(block, state -> (ModelResourceLocation) Index.get()
                                    .invoke(mapper, vanilla, state)));
        });
        // Vanilla throws for a name the block lacks, and says which
        assertThat(StateVariants.stateMap(Blocks.DIRT, BlockStoneSlab.VARIANT, null, List.of(),
                new LinkedHashMap<>())).isFalse();
    }

    /**
     * Mods extend {@code StateMap} with an access transformer. Its constructor is private here, so the class is
     * generated and takes the fields of a built mapper.
     */
    @Test
    void aSubclassIsAskedForEachState() {
        ImagineBreaker breaker = Index.get();
        MethodTypeDesc type = MethodTypeDesc.of(ModelResourceLocation.class.describeConstable().orElseThrow(),
                IBlockState.class.describeConstable().orElseThrow());
        String name = StateVariantsTest.class.getPackageName() + ".ModStateMap";
        byte[] bytes = ClassFile.of()
                .build(ClassDesc.of(name),
                        builder -> builder.withSuperclass(StateMap.class.describeConstable().orElseThrow())
                                .withMethodBody("getModelResourceLocation", type, ClassFile.ACC_PROTECTED,
                                        code -> code.aload(1)
                                                .invokestatic(StateVariantsTest.class.describeConstable().orElseThrow(),
                                                        "location", type)
                                                .areturn()));
        StateMap built = new StateMap.Builder().ignore(BlockRedstoneWire.POWER).build();
        StateMap subclass = (StateMap) breaker.allocate(breaker.defineClass(StateVariantsTest.class.getClassLoader(),
                name, bytes));
        for (Class<?> level = StateMap.class; level != Object.class; level = level.getSuperclass()) {
            for (Field field : level.getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers())) {
                    breaker.set(subclass, field, breaker.get(built, field));
                }
            }
        }
        BlockStateMapper mapper = new BlockStateMapper();
        mapper.registerBlockStateMapper(Blocks.REDSTONE_WIRE, subclass);
        assertThat(mapper.getVariants(Blocks.REDSTONE_WIRE)).allSatisfy((state,
                location) -> assertThat(location).isEqualTo(new ModelResourceLocation("mod:wire",
                "meta=" + Block.getStateId(state))));
        assertThat(ASKED).containsExactlyElementsOf(Blocks.REDSTONE_WIRE.getBlockState().getValidStates());
    }

}
