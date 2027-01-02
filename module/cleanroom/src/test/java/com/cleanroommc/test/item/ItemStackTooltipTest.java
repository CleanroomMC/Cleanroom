/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.test.item;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.client.util.ITooltipFlag;
import net.minecraft.entity.SharedMonsterAttributes;
import net.minecraft.entity.ai.attributes.AttributeModifier;
import net.minecraft.init.Bootstrap;
import net.minecraft.init.Items;
import net.minecraft.inventory.EntityEquipmentSlot;
import net.minecraft.item.ItemStack;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ItemStackTooltipTest {

    @BeforeAll
    static void bootstrap() {
        Bootstrap.register();
    }

    private static List<String> tooltip(double armor) {
        ItemStack stack = new ItemStack(Items.STICK);
        stack.addAttributeModifier(SharedMonsterAttributes.ARMOR.getName(), new AttributeModifier("test", armor, 0),
                EntityEquipmentSlot.MAINHAND);
        return stack.getTooltip(null, ITooltipFlag.TooltipFlags.NORMAL);
    }

    @Test
    void aNegativeModifierShowsOneLineAsAPositiveOneDoes() {
        assertThat(tooltip(-2)).hasSameSizeAs(tooltip(2)).hasSizeGreaterThan(tooltip(0).size());
    }

}
