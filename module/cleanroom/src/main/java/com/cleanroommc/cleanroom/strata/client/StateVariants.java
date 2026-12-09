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

import com.cleanroommc.vectra.map.objs.Obj2ObjLinkedMap;

import com.google.common.collect.ImmutableMap;
import org.jspecify.annotations.Nullable;

import net.minecraft.block.Block;
import net.minecraft.block.properties.IProperty;
import net.minecraft.block.state.BlockStateContainer;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.renderer.block.model.ModelResourceLocation;
import net.minecraft.util.ResourceLocation;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;

/**
 * Builds the variant strings that state mappers key models by, such as {@code facing=north,lit=true}.
 */
public final class StateVariants {

    private StateVariants() { }

    /**
     * What {@code DefaultStateMapper} maps the block's states to.
     */
    public static Map<IBlockState, ModelResourceLocation> defaults(Block block) {
        List<IBlockState> states = block.getBlockState().getValidStates();
        Map<IBlockState, ModelResourceLocation> map = new Obj2ObjLinkedMap<IBlockState, ModelResourceLocation>(states.size()).asMap();
        if (!put(block, null, null, false, List.of(), map)) {
            ResourceLocation name = Block.REGISTRY.getNameForObject(block);
            for (IBlockState state : states) {
                map.put(state, new ModelResourceLocation(name, variant(state.getProperties())));
            }
        }
        return map;
    }

    /**
     * Puts what {@code StateMap} maps the block's states to.
     *
     * @return false when the states can't be counted through, which leaves {@code out} as it was
     */
    public static boolean stateMap(Block block, @Nullable IProperty<?> named, @Nullable String suffix,
            List<IProperty<?>> ignored, Map<IBlockState, ModelResourceLocation> out) {
        return put(block, named, suffix, true, ignored, out);
    }

    /**
     * The block's own states out of what its mapper returned. A {@code StateMapperBase} returns every state it has
     * mapped, so one shared between blocks returns the states of all those before this one too.
     */
    public static Map<IBlockState, ModelResourceLocation> own(Block block,
            Map<IBlockState, ModelResourceLocation> mapped) {
        List<IBlockState> states = block.getBlockState().getValidStates();
        if (mapped.size() == states.size()) {
            return mapped;
        }
        Map<IBlockState, ModelResourceLocation> own = new Obj2ObjLinkedMap<IBlockState, ModelResourceLocation>(states.size()).asMap();
        for (IBlockState state : states) {
            ModelResourceLocation location = mapped.get(state);
            if (location != null) {
                own.put(state, location);
            }
        }
        return own;
    }

    /**
     * {@code StateMapperBase.getPropertyString}, which joins each {@code property=value} in the map's order.
     */
    public static String variant(Map<IProperty<?>, Comparable<?>> values) {
        if (values.isEmpty()) {
            return "normal";
        }
        StringBuilder builder = new StringBuilder(values.size() * 16);
        for (Entry<IProperty<?>, Comparable<?>> entry : values.entrySet()) {
            if (!builder.isEmpty()) {
                builder.append(',');
            }
            IProperty<?> property = entry.getKey();
            builder.append(property.getName()).append('=').append(name(property, entry.getValue()));
        }
        return builder.toString();
    }

    /**
     * A container lists its states as the product of its properties' values, sorted by property name with the last
     * property changing fastest. So the variants come from counting through the values, without reading each state's
     * own property map, which costs more than the rest of the mapping.
     *
     * @param named the property whose value names the blockstate file in the block's namespace
     * @param parse whether to name the file as {@code StateMap} does, which parses {@code namespace:path} from a string,
     *     rather than by the block's registry name as {@code DefaultStateMapper} does
     */
    private static boolean put(Block block, @Nullable IProperty<?> named, @Nullable String suffix, boolean parse,
            List<IProperty<?>> ignored, Map<IBlockState, ModelResourceLocation> out) {
        BlockStateContainer container = block.getBlockState();
        List<IBlockState> states = container.getValidStates();
        IProperty<?>[] properties = container.getProperties().toArray(new IProperty<?>[0]);
        Comparable<?>[][] values = new Comparable<?>[properties.length][];
        for (int i = 0; i < properties.length; i++) {
            values[i] = properties[i].getAllowedValues().toArray(new Comparable<?>[0]);
        }
        int naming = named == null ? -1 : Arrays.asList(properties).indexOf(named);
        if (named != null && naming < 0 || !counted(states, properties, values)) {
            return false;
        }

        ResourceLocation name = Block.REGISTRY.getNameForObject(block);
        String end = suffix == null ? "" : suffix;
        ResourceLocation[] locations = new ResourceLocation[naming < 0 ? 1 : values[naming].length];
        for (int i = 0; i < locations.length; i++) {
            String location = naming < 0
                    ? name + end
                    : name.getNamespace() + ':' + name(named, values[naming][i]) + end;
            // ModelResourceLocation(String, String) reads the location up to a '#', which is left to it
            if (location.indexOf('#') >= 0) {
                return false;
            }
            locations[i] = parse ? new ResourceLocation(location) : name;
        }

        int[] kept = new int[properties.length];
        int count = 0;
        for (int i = 0; i < properties.length; i++) {
            if (i != naming && !ignored.contains(properties[i])) {
                kept[count++] = i;
            }
        }
        String[][] parts = new String[properties.length][];
        for (int i = 0; i < count; i++) {
            parts[kept[i]] = parts(properties[kept[i]], values[kept[i]]);
        }
        int[] at = new int[properties.length];
        String[] chosen = new String[count];
        for (IBlockState state : states) {
            String variant = "normal";
            if (count > 0) {
                for (int i = 0; i < count; i++) {
                    chosen[i] = parts[kept[i]][at[kept[i]]];
                }
                variant = String.join(",", chosen);
            }
            out.put(state, new ModelResourceLocation(locations[naming < 0 ? 0 : at[naming]], variant));
            for (int i = properties.length - 1; i >= 0 && ++at[i] == values[i].length; i--) {
                at[i] = 0;
            }
        }
        return true;
    }

    /**
     * Whether the states are listed as {@link #put} counts them. The second state and the last tell the last
     * property apart from the first, which a container that lists them otherwise would differ in.
     */
    private static boolean counted(List<IBlockState> states, IProperty<?>[] properties, Comparable<?>[][] values) {
        long product = 1;
        for (Comparable<?>[] options : values) {
            product *= options.length;
        }
        return product == states.size()
                && holds(states, properties, values, 0)
                && holds(states, properties, values, Math.min(1, states.size() - 1))
                && holds(states, properties, values, states.size() - 1);
    }

    private static boolean holds(List<IBlockState> states, IProperty<?>[] properties, Comparable<?>[][] values,
            int index) {
        ImmutableMap<IProperty<?>, Comparable<?>> held = states.get(index).getProperties();
        if (held.size() != properties.length) {
            return false;
        }
        int i = properties.length;
        for (Entry<IProperty<?>, Comparable<?>> entry : held.entrySet().asList().reverse()) {
            i--;
            if (entry.getKey() != properties[i] || !entry.getValue().equals(values[i][index % values[i].length])) {
                return false;
            }
            index /= values[i].length;
        }
        return true;
    }

    private static <T extends Comparable<T>> String[] parts(IProperty<T> property, Comparable<?>[] values) {
        String[] parts = new String[values.length];
        for (int i = 0; i < values.length; i++) {
            parts[i] = property.getName() + '=' + name(property, values[i]);
        }
        return parts;
    }

    @SuppressWarnings("unchecked")
    private static <T extends Comparable<T>> String name(IProperty<T> property, Comparable<?> value) {
        return property.getName((T) value);
    }

}
