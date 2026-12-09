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

import net.minecraftforge.fml.common.DummyModContainer;

import java.io.File;
import java.util.List;

/**
 * A library as Forge sees it, either a nested jar or a {@code kind} {@code library} descriptor without a lifecycle
 * entrypoint. It takes no event bus, so it stays out of the active list, the lifecycle and the FML handshake. The mod
 * list shows it under its requesters. One keyed by Maven key stays out of the mod ids too, and
 * {@link ModLoading#library} finds it.
 */
public final class LibraryContainer extends DummyModContainer {

    private final ModDescriptor descriptor;
    private final File source;
    private final List<String> requesters;

    /**
     * @param requesters mod ids and library keys, the first one becoming the parent
     */
    public LibraryContainer(ModDescriptor descriptor, File source, List<String> requesters) {
        super(CleanroomModContainer.metadata(descriptor));
        this.descriptor = descriptor;
        this.source = source;
        this.requesters = List.copyOf(requesters);
        if (!requesters.isEmpty()) {
            getMetadata().parent = requesters.getFirst();
        }
    }

    /**
     * Whether the descriptor's code makes it a mod, which keeps a {@link CleanroomModContainer}.
     */
    public static boolean library(ModDescriptor descriptor) {
        ModDescriptor.Entrypoints entrypoints = descriptor.code().entrypoints();
        return descriptor.kind() == ModDescriptor.Kind.LIBRARY
                && entrypoints.mod() == null
                && entrypoints.client() == null
                && entrypoints.server() == null;
    }

    public ModDescriptor descriptor() {
        return descriptor;
    }

    public List<String> requesters() {
        return requesters;
    }

    @Override
    public File getSource() {
        return source;
    }

}
