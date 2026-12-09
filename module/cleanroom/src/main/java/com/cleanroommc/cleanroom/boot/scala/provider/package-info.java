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
 * Fetches Scala's runtimes and rewrites the jars written against an older Scala. A boot package, so it links against the JDK and the boot libraries only.
 */
@NullMarked package com.cleanroommc.cleanroom.boot.scala.provider;

import org.jspecify.annotations.NullMarked;
