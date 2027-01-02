/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.test.stats;

import org.junit.jupiter.api.Test;

import net.minecraft.stats.RecipeBook;
import net.minecraft.stats.RecipeBookServer;

import static org.assertj.core.api.Assertions.assertThat;

class RecipeBookServerTest {

    /**
     * A respawned player copies the old player's book, with the recipes of packs that are absent for now.
     */
    @Test
    void aCopyKeepsRecipesNoPackHoldsRightNow() {
        RecipeBookServer old = new RecipeBookServer();
        old.unresolved.add("pack:sword");
        RecipeBookServer respawned = new RecipeBookServer();
        respawned.unresolved.add("pack:stale");

        respawned.copyFrom(old);
        old.unresolved.add("pack:later");

        assertThat(respawned.unresolved).containsExactly("pack:sword");
        respawned.copyFrom(new RecipeBook());
        assertThat(respawned.unresolved).isEmpty();
    }

}
