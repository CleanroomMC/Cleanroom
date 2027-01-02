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

import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;

import com.google.common.collect.Grid;

import net.minecraft.block.properties.IProperty;
import net.minecraft.block.state.BlockStateContainer;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Builds vanilla's {@code Table<Property, Value, State>} with the container.
 * <p>
 * Other states find their neighbours through their {@link Grid.Position}, and only build that table
 * when {@link BlockStateContainer.StateImplementation#getPropertyValueTable()} asks for it.
 */
public final class LegacyStates {

    /**
     * IC2 finds neighbours through its own map, and clears each table as soon as the container is built
     */
    private static final Set<String> KNOWN_LAZY = Set.of(
            "net.minecraftforge.common.property.ExtendedBlockState$ExtendedStateImplementation",
            "ic2.core.block.state.Ic2BlockState$Ic2BlockStateInstance");
    private static final List<String> TABLE_NAMES = List.of("ropertyValueTable", "field_177238_c", "func_177235_a");
    private static final ClassValue<Boolean> USES_TABLE = new ClassValue<>() {

        @Override
        protected Boolean computeValue(Class<?> type) {
            for (Class<?> c = type; c != BlockStateContainer.StateImplementation.class; c = c.getSuperclass()) {
                if (!KNOWN_LAZY.contains(c.getName()) && namesTable(c)) {
                    return true;
                }
            }
            return false;
        }

    };

    private LegacyStates() { }

    /**
     * Builds the tables of the states whose class, or one between it and
     * {@link BlockStateContainer.StateImplementation}, names the table.
     * A class whose bytes can't be read counts as naming it.
     *
     * @param states all of a container's states
     */
    public static void buildTables(List<BlockStateContainer.StateImplementation> states) {
        Map<Map<IProperty<?>, Comparable<?>>, BlockStateContainer.StateImplementation> byProperties = null;
        for (BlockStateContainer.StateImplementation state : states) {
            if (USES_TABLE.get(state.getClass())) {
                if (byProperties == null) {
                    byProperties = Obj2ObjMap.<Map<IProperty<?>, Comparable<?>>, BlockStateContainer.StateImplementation>create(states.size())
                            .asMap();
                    for (BlockStateContainer.StateImplementation each : states) {
                        byProperties.put(each.getProperties(), each);
                    }
                }
                state.buildPropertyValueTable(byProperties);
            }
        }
    }

    private static boolean namesTable(Class<?> type) {
        try (InputStream in = type.getResourceAsStream(type.getName().substring(type.getName().lastIndexOf('.') + 1)
                        + ".class")) {
            if (in == null) {
                return true;
            }
            String constants = new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
            return TABLE_NAMES.stream().anyMatch(constants::contains);
        } catch (IOException e) {
            return true;
        }
    }

}
