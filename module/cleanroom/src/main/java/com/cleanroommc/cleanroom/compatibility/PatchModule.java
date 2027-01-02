/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.compatibility;

import com.cleanroommc.cleanroom.boot.util.Boot;
import com.cleanroommc.cleanroom.config.CompatibilityConfig;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a compatibility patch indexed at build time by {@link PatchModuleIndexer} and activated by
 * {@link PatchModules} only when one of its {@link #mods()} or {@link #classes()} is present in the environment
 * (or unconditionally when both are empty) and its {@link #config()} toggle is enabled.
 * <p>
 * It goes on a module class, or on a {@code public static void (ClassEditor)} method, which patches its
 * {@link #classes()}.
 */
@Boot
@Documented
@Retention(RetentionPolicy.CLASS)
@Target({ ElementType.TYPE, ElementType.METHOD })
public @interface PatchModule {

    /**
     * The transformer id of a patch method. A module class passes its own.
     */
    String id() default "";

    /**
     * Internal class names whose presence in {@code SourceIndex} activates this patch.
     */
    String[] classes() default {};

    /**
     * Mod IDs whose presence in {@code DeclaredMods} activates this module.
     */
    String[] mods() default {};

    /**
     * Field name on {@link CompatibilityConfig.Mods} toggling this module, or empty when always enabled.
     */
    String config() default "";

}
