/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.test.legacy;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.init.Bootstrap;
import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;
import net.minecraft.stats.StatCrafting;
import net.minecraft.util.text.TextComponentTranslation;

import static org.assertj.core.api.Assertions.assertThat;

public class StatCraftingTest {

    @BeforeAll
    static void bootstrap() {
        Bootstrap.register();
    }

    @Test
    void namesMatchEagerNames() {
        StatCrafting eager = new StatCrafting("test.eager.", "stick", new TextComponentTranslation("stat.craftItem",
                        new ItemStack(Items.STICK).getTextComponent()),
                Items.STICK);
        StatCrafting lazy = new StatCrafting("test.lazy.", "stick", "stat.craftItem", Items.STICK);
        assertThat(lazy.getStatName()).isEqualTo(eager.getStatName());
        assertThat(lazy.getStatName()).isNotSameAs(lazy.getStatName());
    }

}
