/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.test.entity;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.entity.item.EntityItem;
import net.minecraft.init.Bootstrap;
import net.minecraftforge.fml.common.registry.ForgeTestRunner;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Spawn packets send 0 for an entity without a thrower, so no entity can have that id.
 */
// Ids count up from the first entity of the JVM
@ForgeTestRunner.Isolated
public class EntityIdTest {

    @BeforeAll
    static void bootstrap() {
        Bootstrap.register();
    }

    @Test
    void theFirstEntityDoesNotGetIdZero() {
        assertThat(new EntityItem(null).getEntityId()).isEqualTo(1);
    }

}
