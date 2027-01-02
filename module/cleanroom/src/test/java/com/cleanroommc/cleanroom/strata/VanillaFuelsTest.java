/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata;

import com.cleanroommc.cleanroom.label.Labels;
import com.cleanroommc.cleanroom.strata.merge.Deposit;
import com.cleanroommc.cleanroom.strata.source.Stratum;
import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.cleanroom.util.Namespaced;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.init.Bootstrap;
import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;
import net.minecraftforge.event.furnace.FurnaceFuelBurnTimeEvent;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class VanillaFuelsTest {

    private static final Stratum LOW = Stratum.pack(Stratum.Band.STRATA_PACKS, "low", null, false, 0);
    private static final Stratum HIGH = Stratum.pack(Stratum.Band.STRATA_PACKS, "high", null, false, 1);

    @BeforeAll
    static void bootstrap() {
        Bootstrap.register();
    }

    private static JsonObject decode(String json) {
        return VanillaFuels.decode(JsonParser.parseString(json));
    }

    @Test
    void laterRulesWinAndZeroDisablesFuel() {
        Namespaced a = new Identifier("a", "fuels");
        Namespaced b = new Identifier("b", "fuels");
        VanillaFuels.Fuels merged = VanillaFuels.merge(List.of(new Deposit<>(a, LOW,
                                decode("{\"values\": {\"minecraft:coal\": 1600, \"minecraft:coal:1\": 0, "
                                                + "\"minecraft:stick\": 200}}")),
                        new Deposit<>(b, HIGH, decode("{\"values\": {\"minecraft:coal\": 800}}"))),
                Labels.ITEM.vein().empty());

        assertThat(merged.ids()).containsExactly(a, b);
        assertThat(merged.burnTime(new ItemStack(Items.COAL, 1, 0))).isEqualTo(800);
        // Later wildcard rule overrides earlier exact-meta rule
        assertThat(merged.burnTime(new ItemStack(Items.COAL, 1, 1))).isEqualTo(800);
        assertThat(merged.burnTime(new ItemStack(Items.STICK))).isEqualTo(200);
        assertThat(merged.burnTime(new ItemStack(Items.IRON_INGOT))).isEqualTo(-1);

        VanillaFuels.Fuels replaced = VanillaFuels.merge(List.of(new Deposit<>(a, LOW,
                                decode("{\"values\": {\"minecraft:stick\": 200}}")),
                        new Deposit<>(b, HIGH, decode("{\"replace\": true, \"values\": {\"minecraft:coal\": 500}}"))),
                Labels.ITEM.vein().empty());
        // `replace: true` only clears lower layers of the same namespace id, leaving other namespaces intact
        assertThat(replaced.burnTime(new ItemStack(Items.STICK))).isEqualTo(200);
        assertThat(replaced.burnTime(new ItemStack(Items.COAL))).isEqualTo(500);

        VanillaFuels.Fuels replacedSame = VanillaFuels.merge(List.of(new Deposit<>(a, LOW,
                                decode("{\"values\": {\"minecraft:stick\": 200}}")),
                        new Deposit<>(b, LOW, decode("{\"values\": {\"minecraft:blaze_rod\": 2400}}")), new Deposit<>(a,
                                HIGH, decode("{\"replace\": true, \"values\": {\"minecraft:coal\": 400}}"))),
                Labels.ITEM.vein().empty());
        assertThat(replacedSame.burnTime(new ItemStack(Items.STICK))).isEqualTo(-1);
        assertThat(replacedSame.burnTime(new ItemStack(Items.BLAZE_ROD))).isEqualTo(2400);
        assertThat(replacedSame.burnTime(new ItemStack(Items.COAL))).isEqualTo(400);

        VanillaFuels.Fuels layered = VanillaFuels.merge(List.of(new Deposit<>(a, LOW,
                                decode("{\"values\": {\"minecraft:stick\": 200}}")),
                        new Deposit<>(a, HIGH, decode("{\"values\": {\"minecraft:coal\": 1600}}"))),
                Labels.ITEM.vein().empty());
        assertThat(layered.burnTime(new ItemStack(Items.STICK))).isEqualTo(200);
        assertThat(layered.burnTime(new ItemStack(Items.COAL))).isEqualTo(1600);

        VanillaFuels.Fuels removed = VanillaFuels.merge(List.of(new Deposit<>(a, LOW,
                                decode("{\"values\": {\"minecraft:stick\": 200}}")),
                        new Deposit<>(b, LOW, decode("{\"values\": {\"minecraft:coal\": 1600}}")), Deposit.removal(a,
                                HIGH)),
                Labels.ITEM.vein().empty());
        assertThat(removed.ids()).containsExactly(b);
        assertThat(removed.burnTime(new ItemStack(Items.STICK))).isEqualTo(-1);
        assertThat(removed.burnTime(new ItemStack(Items.COAL))).isEqualTo(1600);
    }

    @Test
    void burnTimeListenerLeavesUnmatchedStacksUncanceled() {
        FurnaceFuelBurnTimeEvent event = new FurnaceFuelBurnTimeEvent(new ItemStack(Items.COAL), 1600);
        VanillaFuels.onBurnTime(event);
        assertThat(event.isCanceled()).isFalse();
        assertThat(event.getBurnTime()).isEqualTo(1600);
    }

}
