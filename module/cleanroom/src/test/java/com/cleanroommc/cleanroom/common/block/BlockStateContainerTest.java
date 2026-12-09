/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.common.block;

import com.google.common.collect.ImmutableMap;
import com.google.common.collect.ImmutableTable;
import com.google.common.collect.Lists;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.block.properties.IProperty;
import net.minecraft.block.properties.PropertyBool;
import net.minecraft.block.properties.PropertyDirection;
import net.minecraft.block.properties.PropertyEnum;
import net.minecraft.block.properties.PropertyInteger;
import net.minecraft.block.state.BlockStateBase;
import net.minecraft.block.state.BlockStateContainer;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.init.Bootstrap;
import net.minecraft.util.EnumFacing;
import net.minecraftforge.common.property.ExtendedBlockState;
import net.minecraftforge.common.property.IExtendedBlockState;
import net.minecraftforge.common.property.IUnlistedProperty;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BlockStateContainerTest {

    private static final PropertyInteger AGE = PropertyInteger.create("age", 0, 3);
    private static final PropertyBool LIT = PropertyBool.create("lit");
    private static final PropertyDirection FACING = PropertyDirection.create("facing");
    private static final IUnlistedProperty<String> LABEL = new IUnlistedProperty<>() {

        @Override
        public String getName() {
            return "label";
        }

        @Override
        public boolean isValid(String value) {
            return true;
        }

        @Override
        public Class<String> getType() {
            return String.class;
        }

        @Override
        public String valueToString(String value) {
            return value;
        }

    };

    @BeforeAll
    static void bootstrap() {
        Bootstrap.register();
    }

    /**
     * Compares {@code container} with vanilla's own way to make the states, a cartesian product of the sorted
     * properties' values in Guava maps.
     */
    @SuppressWarnings({ "unchecked", "rawtypes" })
    private static void assertMatchesVanilla(BlockStateContainer container, IProperty<?>... properties) {
        List<IProperty<?>> sorted = new ArrayList<>(List.of(properties));
        sorted.sort(Comparator.comparing(IProperty::getName));
        List<List<Comparable<?>>> values = new ArrayList<>();
        for (IProperty<?> property : sorted) {
            values.add(List.copyOf(property.getAllowedValues()));
        }
        Map<Map<IProperty<?>, Comparable<?>>, IBlockState> states = new HashMap<>();
        List<ImmutableMap<IProperty<?>, Comparable<?>>> expected = new ArrayList<>();
        for (List<Comparable<?>> combination : Lists.cartesianProduct(values)) {
            ImmutableMap.Builder<IProperty<?>, Comparable<?>> map = ImmutableMap.builder();
            for (int i = 0; i < sorted.size(); i++) {
                map.put(sorted.get(i), combination.get(i));
            }
            expected.add(map.build());
            states.put(expected.getLast(), container.getValidStates().get(expected.size() - 1));
        }
        assertThat(container.getValidStates()).hasSameSizeAs(expected);
        assertThat(container.getProperties()).containsExactlyElementsOf(sorted);
        for (int i = 0; i < expected.size(); i++) {
            IBlockState state = container.getValidStates().get(i);
            assertSameMap(state.getProperties(), expected.get(i));
            ImmutableTable.Builder<IProperty<?>, Comparable<?>, IBlockState> table = ImmutableTable.builder();
            for (IProperty property : sorted) {
                for (Object value : property.getAllowedValues()) {
                    Map<IProperty<?>, Comparable<?>> wanted = new HashMap<>(expected.get(i));
                    wanted.put(property, (Comparable<?>) value);
                    IBlockState neighbour = states.get(wanted);
                    assertThat(state.withProperty(property, (Comparable) value)).isSameAs(neighbour);
                    if (!value.equals(state.getValue(property))) {
                        table.put(property, (Comparable<?>) value, neighbour);
                    }
                }
            }
            assertThat(((BlockStateBase) state).getPropertyValueTable()).isEqualTo(table.build());
        }
    }

    private static void assertSameMap(ImmutableMap<IProperty<?>, Comparable<?>> actual,
            ImmutableMap<IProperty<?>, Comparable<?>> expected) {
        assertThat(actual.equals(expected)).isTrue();
        assertThat(expected.equals(actual)).isTrue();
        assertThat(actual.hashCode()).isEqualTo(expected.hashCode());
        assertThat(actual).hasToString(expected.toString());
        assertThat(List.copyOf(actual.entrySet())).isEqualTo(List.copyOf(expected.entrySet()));
        assertThat(List.copyOf(actual.keySet())).isEqualTo(List.copyOf(expected.keySet()));
        assertThat(List.copyOf(actual.values())).isEqualTo(List.copyOf(expected.values()));
        Map<IProperty<?>, Comparable<?>> visited = new LinkedHashMap<>();
        actual.forEach(visited::put);
        assertThat(visited).isEqualTo(expected);
        assertThat(actual.get("age")).isNull();
        assertThat(actual.containsKey(null)).isFalse();
    }

    private static int readAge(IBlockState state) {
        return state.getValue(AGE);
    }

    private static boolean hasAge(IBlockState state) {
        try {
            state.getValue(AGE);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static boolean canSetAge(IBlockState state) {
        try {
            state.withProperty(AGE, 1);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    @Test
    void everyVanillaBlockMatchesVanilla() {
        for (Block block : Block.REGISTRY) {
            BlockStateContainer container = block.getBlockState();
            assertMatchesVanilla(container, container.getProperties().toArray(IProperty<?>[]::new));
        }
    }

    @Test
    void unevenValueCountsMatchVanilla() {
        IProperty<?>[] properties = {
                AGE, LIT, FACING, PropertyInteger.create("one", 5, 6), PropertyInteger.create("three", 0, 2),
                PropertyInteger.create("big", 1000, 1008), PropertyEnum.create("single", EnumFacing.class,
                        EnumFacing.UP)
        };
        BlockStateContainer container = new BlockStateContainer(new Block(Material.ROCK), properties);
        assertMatchesVanilla(container, properties);
        assertThat(container.getProperty("big")).isSameAs(properties[5]);
        assertThat(container.getProperty("missing")).isNull();
    }

    @Test
    void valuesThatArentAllowedStillThrow() {
        BlockStateContainer container = new BlockStateContainer(new Block(Material.ROCK), AGE, LIT);
        assertThatThrownBy(() -> container.getBaseState()
                .withProperty(AGE, 7)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> container.getBaseState()
                .withProperty(AGE, null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void anotherBlocksPropertyDoesntCrash() {
        for (IBlockState state : List.of(Blocks.AIR.getDefaultState(), Blocks.LEVER.getDefaultState())) {
            assertThat(readAge(state)).isZero();
            assertThat(state.getValue(LIT)).isFalse();
            assertThat(state.getValue(PropertyDirection.create("other"))).isEqualTo(EnumFacing.DOWN);
            assertThat(state.withProperty(AGE, 2)).isSameAs(state);
            assertThat(state.cycleProperty(AGE)).isSameAs(state);
        }
    }

    @Test
    void callersThatCatchTheExceptionStillGetIt() {
        IBlockState with = new BlockStateContainer(new Block(Material.ROCK), AGE).getBaseState();
        assertThat(hasAge(with)).isTrue();
        assertThat(canSetAge(with)).isTrue();
        assertThat(hasAge(Blocks.AIR.getDefaultState())).isFalse();
        assertThat(canSetAge(Blocks.AIR.getDefaultState())).isFalse();
    }

    @Test
    void extendedStatesKeepTheirNeighbours() {
        BlockStateContainer container = new ExtendedBlockState(new Block(Material.ROCK),
                new IProperty<?>[] { AGE, LIT }, new IUnlistedProperty<?>[] { LABEL });
        assertMatchesVanilla(container, AGE, LIT);
        IExtendedBlockState labelled = ((IExtendedBlockState) container.getBaseState()).withProperty(LABEL, "a");
        IBlockState aged = labelled.withProperty(AGE, 2);
        assertThat(aged).isInstanceOf(IExtendedBlockState.class);
        assertThat(((IExtendedBlockState) aged).getValue(LABEL)).isEqualTo("a");
        assertThat(aged.withProperty(LIT, true).getValue(LIT)).isTrue();
        assertThat(((BlockStateBase) aged).getPropertyValueTable().get(AGE, 1)).isSameAs(container.getBaseState()
                        .withProperty(AGE, 1));
    }

    @Test
    void valuesInAnUnstableOrderStillFindTheirNeighbours() {
        PropertyInteger shuffled = new PropertyInteger("shuffled", 0, 3) {

            private int calls;

            @Override
            public Collection<Integer> getAllowedValues() {
                List<Integer> values = new ArrayList<>(super.getAllowedValues());
                Collections.rotate(values, this.calls++);
                return values;
            }

        };
        for (IBlockState state : new BlockStateContainer(new Block(Material.ROCK), shuffled, LIT).getValidStates()) {
            for (int value = 0; value < 4; value++) {
                IBlockState neighbour = state.withProperty(shuffled, value);
                assertThat(neighbour.getValue(shuffled)).isEqualTo(value);
                assertThat(neighbour.getValue(LIT)).isEqualTo(state.getValue(LIT));
            }
        }
    }

    @Test
    void otherStateClassesBuildTheirTablesAsVanilla() {
        class Custom extends BlockStateContainer.StateImplementation {

            Custom(Block block, ImmutableMap<IProperty<?>, Comparable<?>> properties) {
                super(block, properties);
            }

            ImmutableTable<IProperty<?>, Comparable<?>, IBlockState> table() {
                return this.propertyValueTable;
            }

        }
        BlockStateContainer container = new BlockStateContainer(new Block(Material.ROCK), AGE, LIT) {

            @Override
            protected StateImplementation createState(Block block, ImmutableMap<IProperty<?>, Comparable<?>> properties,
                    @Nullable ImmutableMap<IUnlistedProperty<?>, Optional<?>> unlisted) {
                return new Custom(block, properties);
            }

        };
        assertThat(((Custom) container.getBaseState()).table()).isNotNull();
        assertMatchesVanilla(container, AGE, LIT);
    }

}
