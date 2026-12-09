/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.test.world;

import org.junit.jupiter.api.Test;

import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.datafix.DataFixer;
import net.minecraft.util.datafix.FixTypes;
import net.minecraft.util.datafix.IFixableData;
import net.minecraftforge.common.util.CompoundDataFixer;

import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class CompoundDataFixerTest {

    private static final int DEPTH = 6;

    private final CompoundDataFixer fixer = new CompoundDataFixer(new DataFixer(1343));
    private final AtomicInteger walks = new AtomicInteger();

    private static IFixableData count(String key) {
        return new IFixableData() {

            @Override
            public int getFixVersion() {
                return 1;
            }

            @Override
            public NBTTagCompound fixTagCompound(NBTTagCompound compound) {
                compound.setInteger(key, compound.getInteger(key) + 1);
                return compound;
            }

        };
    }

    @Test
    void everyOutdatedModFixesEachLevelOnce() {
        fixer.init("one", 1).registerFix(FixTypes.ITEM_INSTANCE, count("one"));
        fixer.init("two", 1).registerFix(FixTypes.ITEM_INSTANCE, count("two"));

        NBTTagCompound level = process();

        for (int i = 0; i < DEPTH; i++) {
            assertThat(level.getInteger("one")).isEqualTo(1);
            assertThat(level.getInteger("two")).isEqualTo(1);
            level = level.getCompoundTag("in");
        }
        assertThat(walks).hasValue(DEPTH);
    }

    private NBTTagCompound process() {
        fixer.registerVanillaWalker(FixTypes.ITEM_INSTANCE, (walker, compound, version) -> {
            walks.incrementAndGet();
            if (compound.hasKey("in")) {
                compound.setTag("in", walker.process(FixTypes.ITEM_INSTANCE, compound.getCompoundTag("in"), version));
            }
            return compound;
        });
        NBTTagCompound nbt = new NBTTagCompound();
        for (int i = 1; i < DEPTH; i++) {
            NBTTagCompound outer = new NBTTagCompound();
            outer.setTag("in", nbt);
            nbt = outer;
        }
        return fixer.process(FixTypes.ITEM_INSTANCE, nbt);
    }

}
