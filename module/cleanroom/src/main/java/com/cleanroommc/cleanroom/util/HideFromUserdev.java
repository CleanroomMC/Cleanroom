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

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a legacy pathway, which stays at runtime for Forge mods and which mods with a {@code mod.json} can't use. It is
 * left out of the jar they compile against, and a mod that uses it anyway doesn't load. Internal code isn't marked.
 * <p>
 * On a package it covers every package below it too. The nearest mark decides, so {@link ExposeToUserdev} brings back
 * part of what this hides. Put it on Cleanroom's and Forge's own code, and on whole classes of Minecraft's.
 */
@Retention(RetentionPolicy.CLASS)
@Target({ ElementType.PACKAGE, ElementType.TYPE, ElementType.FIELD, ElementType.METHOD, ElementType.CONSTRUCTOR })
public @interface HideFromUserdev {

    /**
     * What to use instead, as the player and the developer read it. Empty for what nobody should need.
     */
    String replacement() default "";

}
