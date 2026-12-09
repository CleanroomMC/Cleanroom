/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata.condition;

/**
 * Evaluates one {@link Condition}. Registered through
 * {@link com.cleanroommc.cleanroom.strata.event.StrataSetupEvent#condition}.
 */
@FunctionalInterface
public interface ConditionType {

    boolean test(Condition condition, ConditionContext context);

}
