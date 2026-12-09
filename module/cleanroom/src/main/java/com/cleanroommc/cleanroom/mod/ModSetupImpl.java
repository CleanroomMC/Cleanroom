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
import com.cleanroommc.cleanroom.mod.lifecycle.Zone;
import com.cleanroommc.cleanroom.util.Sided;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import net.minecraftforge.registries.IForgeRegistryEntry;

import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * @param <S> the setup its methods return
 */
class ModSetupImpl<S extends ModSetup> implements ModSetup, AutoCloseable {

    final CleanroomModContainer container;

    private boolean closed;

    ModSetupImpl(CleanroomModContainer container) {
        this.container = container;
    }

    @Override
    public ModDescriptor descriptor() {
        return open().descriptor();
    }

    @Override
    public Logger logger() {
        return LoggerFactory.getLogger(open().getName());
    }

    @Override
    public <T> S lifecycle(Milestone<T> milestone, Consumer<? super T> listener) {
        open().listen(milestone, listener);
        return self();
    }

    @Override
    public S lifecycle(Milestone<Void> milestone, Runnable listener) {
        return lifecycle(milestone, _ -> listener.run());
    }

    @Override
    public S amend(Zone zone, Runnable amender) {
        open().amend(zone, amender);
        return self();
    }

    @Override
    public <T> Milestone.Trigger<T> milestone(String path, Class<T> payloadType) {
        return open().declare(path, payloadType);
    }

    @Override
    public <T extends IForgeRegistryEntry<T>> Supplier<T> register(Class<T> type, String name,
            Supplier<? extends T> object) {
        return open().register(type, name, object);
    }

    @Override
    public S networkCheck(Function<Peer, @Nullable String> check) {
        open().networkCheck(check);
        return self();
    }

    @Override
    public S communicate(Consumer<ModMessage> listener) {
        open().communicate(listener);
        return self();
    }

    @Override
    public S communicate(String mod, String key, Supplier<?> value) {
        open().communicate(mod, key, value);
        return self();
    }

    @Override
    public S onClient(Runnable action) {
        open();
        Sided.onClient(action);
        return self();
    }

    @Override
    public S onServer(Runnable action) {
        open();
        Sided.onServer(action);
        return self();
    }

    @Override
    public void close() {
        closed = true;
    }

    @SuppressWarnings("unchecked")
    S self() {
        return (S) this;
    }

    CleanroomModContainer open() {
        if (closed) {
            throw new IllegalStateException("The ModSetup of mod '" + container.getModId()
                            + "' was used after its setup returned. " + "Register everything inside setup");
        }
        return container;
    }

}
