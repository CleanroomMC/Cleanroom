/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.label;

import com.cleanroommc.cleanroom.strata.StrataFixture;
import com.cleanroommc.cleanroom.strata.StrataRegistry;
import com.cleanroommc.cleanroom.strata.condition.Condition;
import com.cleanroommc.cleanroom.strata.merge.Deposit;
import com.cleanroommc.cleanroom.strata.source.Stratum;
import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.cleanroom.util.Namespaced;

import com.google.gson.JsonSyntaxException;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.init.Blocks;
import net.minecraft.init.Bootstrap;
import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraftforge.fml.relauncher.Side;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

class LabelQueriesTest {

    @BeforeAll
    static void bootstrap() {
        Bootstrap.register();
        Blocks.STONE.setHarvestLevel("pickaxe", 0);
    }

    @Test
    void labelContainsConditionChecksLiveIndexAndReturnsFalseForMissingElements() {
        StrataRegistry registry = new StrataRegistry().open();
        Labels.register(registry);
        Labels.registered(registry);
        registry.freeze();

        Namespaced testLabel = new Identifier("test", "ingots");
        LabelEntry<ItemStack> entry = LabelEntry.builder(Labels.ITEM).add(new ItemStack(Items.IRON_INGOT)).build();
        LabelIndex<ItemStack> index = StrataFixture.bake(Labels.ITEM.vein(), List.of(new Deposit<>(testLabel,
                        Stratum.code("test", false), entry)));
        Side side = FMLCommonHandler.instance().getEffectiveSide();
        Labels.ITEM.vein().apply(side, index);
        try {
            var conditions = registry.conditions();
            assertThat(conditions.reads()).contains(Labels.ITEM.vein());
            assertThat(conditions.test(Condition.of("cleanroom:label_contains", Map.of("label", "test:ingots", "value",
                                    "minecraft:iron_ingot:0")),
                    "test")).isTrue();
            assertThat(conditions.test(Condition.of("cleanroom:label_contains", Map.of("label", "test:ingots", "value",
                                    "minecraft:gold_ingot:0")),
                    "test")).isFalse();
            assertThat(conditions.test(Condition.of("cleanroom:label_contains", Map.of("label", "test:ingots", "value",
                                    "missingmod:nope")),
                    "test")).isFalse();
            assertThatExceptionOfType(JsonSyntaxException.class).isThrownBy(() -> conditions.test(Condition.of(
                            "cleanroom:label_contains", Map.of("kind", "missing:kind", "label", "test:ingots", "value",
                                    "minecraft:iron_ingot")),
                    "test"));
        } finally {
            Labels.ITEM.vein().reset(side);
        }
    }

}
