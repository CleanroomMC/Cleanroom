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

/**
 * A Cleanroom mod's entrypoint on both physical sides.
 * <p>
 * Cleanroom finds the implementor by scanning the mod's source, so {@code mod.json} never names it. The class needs a
 * public no-argument constructor, or it is a Kotlin or Scala {@code object}. It is constructed once, when mods are
 * constructed, and {@link #setup} runs right after.
 * <p>
 * A mod may ship this alone, together with a {@link ClientMod}, a {@link ServerMod} or both, or only the sided ones.
 * <p>
 * <b>A source holds at most one concrete implementor.</b> A second one stops the launch with a report that names both
 * classes. So does a class that implements two of the three entrypoint interfaces, and an implementor in a source with no
 * {@code mod.json}. Abstract classes and interfaces don't count.
 * <p>
 * The name is shared with Forge's {@code @Mod} on purpose. A Cleanroom mod doesn't use the annotation.
 */
public interface Mod {

    /**
     * @param mod valid only until this method returns
     */
    void setup(ModSetup mod);

}
