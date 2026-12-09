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

import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor;
import com.cleanroommc.cleanroom.boot.bedrock.SourceScan;
import com.cleanroommc.cleanroom.mod.forge.ForgeLifecycle;

import org.jspecify.annotations.Nullable;

import net.minecraftforge.fml.common.LoaderState.ModState;
import net.minecraftforge.fml.common.ModContainer;
import net.minecraftforge.fml.common.ModMetadata;

import java.util.List;
import java.util.Objects;

/**
 * A loaded mod. A Cleanroom mod or stratum gets this, every other mod a {@link LegacyModHandle}.
 */
public sealed class ModHandle permits LegacyModHandle {

    final ModContainer container;

    ModHandle(ModContainer container) {
        this.container = container;
    }

    public ModDescriptor descriptor() {
        return Mods.descriptor(container);
    }

    /**
     * A built-in mod answers with Cleanroom's own source.
     */
    public @Nullable SourceScan source() {
        return Mods.source(container.getModId());
    }

    /**
     * A Cleanroom mod's {@link Mod} or side entrypoint, or a Forge mod's {@code @Mod} object.
     *
     * @return null before the mod is constructed, and for a mod with no entrypoint
     */
    public @Nullable Object instance() {
        Object mod = container.getMod();
        return mod == container ? null : mod;
    }

    /**
     * The mod that nests this one, else the one its {@code mcmod.info} names as {@code parent}.
     */
    public @Nullable ModHandle parent() {
        ModMetadata meta = container.getMetadata();
        return meta == null || meta.parentMod == null ? null : Mods.handle(meta.parentMod);
    }

    public List<ModHandle> children() {
        ModMetadata meta = container.getMetadata();
        return meta == null
                ? List.of()
                : meta.childMods.stream().filter(Objects::nonNull).distinct().map(Mods::handle).toList();
    }

    /**
     * Whether the milestone was reached at least once this launch and this mod has not failed.
     */
    public boolean reached(Milestone<?> milestone) {
        return Mods.reached(milestone) && !errored();
    }

    public boolean errored() {
        ForgeLifecycle lifecycle = ForgeLifecycle.current();
        return lifecycle != null && lifecycle.state(container) == ModState.ERRORED;
    }

    @Override
    public String toString() {
        return container.getModId();
    }

}
