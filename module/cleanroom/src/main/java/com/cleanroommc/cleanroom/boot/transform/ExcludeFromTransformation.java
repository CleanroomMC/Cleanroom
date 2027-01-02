/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.transform;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Keeps the designated classes out of the byte stage, so no {@link ByteTransformer} or legacy transformer sees them.
 * {@link ClassTransformer}s still run on them.
 * <p>
 * On a {@code package-info} it covers the package and its subpackages.
 * <p>
 * On a top-level class it covers the class and its nested classes.
 */
@Documented
@Retention(RetentionPolicy.CLASS)
@Target({ ElementType.PACKAGE, ElementType.TYPE })
public @interface ExcludeFromTransformation { }
