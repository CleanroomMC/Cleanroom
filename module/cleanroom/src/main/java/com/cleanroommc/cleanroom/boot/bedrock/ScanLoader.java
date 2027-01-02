/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.bedrock;

import java.util.List;
import java.util.Set;

/**
 * The loader for jars that provide scan services, or the library loader when none do.
 *
 * @param packages the packages its jars hold, which the game loader leaves to it
 * @param readers  the built-in readers and every provided one, in order
 */
public record ScanLoader(ClassLoader loader, Set<String> packages, List<SourceDigestService> readers) { }
