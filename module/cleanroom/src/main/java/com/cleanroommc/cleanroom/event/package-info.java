/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

/**
 * Cleanroom's event system. Events are records or classes that implement {@link com.cleanroommc.cleanroom.event.Event}.
 * {@link com.cleanroommc.cleanroom.event.Events} posts them and registers listeners, and
 * {@link com.cleanroommc.cleanroom.event.EventScope} separates routing namespaces.
 * <p>
 * Forge events run on the same routes. A native listener and a Forge {@code @SubscribeEvent} listener on one event
 * share a single ordering.
 */
@NullMarked package com.cleanroommc.cleanroom.event;

import org.jspecify.annotations.NullMarked;
