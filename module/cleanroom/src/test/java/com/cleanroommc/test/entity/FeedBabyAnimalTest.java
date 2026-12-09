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

import org.junit.jupiter.api.Test;

import net.minecraft.entity.EntityAgeable;
import net.minecraft.world.World;

import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class FeedBabyAnimalTest {

    private static Calf aged(int age) {
        Calf calf = mock(Calf.class);
        int[] current = { age };
        when(calf.getGrowingAge()).thenAnswer(_ -> current[0]);
        doAnswer(call -> {
            current[0] = call.getArgument(0);
            return null;
        }).when(calf).setGrowingAge(anyInt());
        doCallRealMethod().when(calf).ageUp(anyInt(), anyBoolean());
        return calf;
    }

    @Test
    void foodThatFinishesTheGrowthMakesAnAdult() {
        Calf calf = aged(-30);
        calf.ageUp(2, true);
        verify(calf).onGrowingAdult();
        // The ticks that food took off the growth delay the next breeding
        verify(calf).setGrowingAge(30);
    }

    abstract static class Calf extends EntityAgeable {

        Calf(World world) {
            super(world);
        }

        @Override
        public abstract void onGrowingAdult();

    }

}
