/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.util;

/**
 * Turns one input value into one parsed output value.
 *
 * @param <I> the input type
 * @param <O> the parsed output type
 */
@FunctionalInterface
public interface Parser<I, O> {

    O parse(I input) throws Exception;

}
