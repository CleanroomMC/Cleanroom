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

import java.util.function.Predicate;

/**
 * What a {@link ConditionType} knows about the entry or file it gates.
 *
 * @param modId     the entry's namespace
 * @param evaluator evaluates nested conditions against the same registry
 */
public record ConditionContext(String modId, Predicate<Condition> evaluator) implements Predicate<Condition> {

    /**
     * Tests a nested condition against the same registry.
     */
    @Override
    public boolean test(Condition condition) {
        return evaluator.test(condition);
    }

}
