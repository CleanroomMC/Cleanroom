/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.common.registry;

import com.cleanroommc.cleanroom.event.Event;

/**
 * Posted when the ids of registered objects may have changed, which is on world open, on joining a server and on
 * leaving either. It is also posted when they turn out the same. Anything kept by id should be rebuilt from the
 * objects or their names.
 *
 * @param reverted whether the ids are back to those the game launched with
 */
public record RegistryIdsChangedEvent(boolean reverted) implements Event { }
