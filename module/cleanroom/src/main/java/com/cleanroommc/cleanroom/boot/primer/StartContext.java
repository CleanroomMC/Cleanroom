/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.primer;

import com.cleanroommc.cleanroom.boot.args.Arguments;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor;
import com.cleanroommc.cleanroom.boot.bedrock.SourceIndex;
import com.cleanroommc.cleanroom.boot.transform.ClassTransformer;

/**
 * What a primer reads and registers while it starts.
 * <p>
 * Valid only while {@link Primer#start} runs. Calls after it exits throw {@link IllegalStateException}.
 */
public interface StartContext {

    /**
     * Every source with its mods, versions, classes and annotations.
     */
    SourceIndex index();

    /**
     * The original parsed launch arguments.
     */
    Arguments arguments();

    /**
     * The descriptor of the mod that declared this primer.
     */
    ModDescriptor descriptor();

    /**
     * Registers a class transformer. Classes loaded before this call miss it.
     *
     * @param transformer the transformer to register
     * @throws IllegalStateException on a duplicate id or an ordering cycle
     */
    void transformer(ClassTransformer transformer);

    /**
     * Adds a Mixin config. Classes loaded before this call miss its mixins.
     *
     * @param config the config's resource name, such as {@code mixins.example.json}
     */
    void mixinConfig(String config);

    /**
     * Stops a Forge coremod. From the early stage it is never constructed. From the legacy stage it is already
     * constructed, and its step in the legacy pass is skipped.
     * <p>
     * A name that matches no scheduled coremod is logged after the legacy pass.
     *
     * @param plugin the {@code IFMLLoadingPlugin} class name, with dots or slashes
     * @throws IllegalArgumentException for an empty name and for Forge's own plugins
     * @throws IllegalStateException    once the plugin's step has run, and from the late stage
     */
    void cancelCoremod(String plugin);

}
