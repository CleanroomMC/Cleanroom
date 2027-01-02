/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.mod;

import java.util.Map;

/**
 * The other end of a connection, for {@link ModSetup#networkCheck}.
 *
 * @param mods   the peer's mod ids and versions
 * @param client whether the peer is the client
 */
public record Peer(Map<String, String> mods, boolean client) { }
