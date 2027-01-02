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

import com.cleanroommc.cleanroom.util.Named;

import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * A class an {@link IndexQuery} found, not loaded until {@link #load} or {@link #construct} asks for it.
 */
public final class ClassMatch implements Named {

    private final SourceIndex index;
    private final SourceIndex.Held held;
    private final int at;
    private final String stored;

    private @Nullable ClassInfo info;

    ClassMatch(SourceIndex index, SourceIndex.Held held, int at, String stored) {
        this.index = index;
        this.held = held;
        this.at = at;
        this.stored = stored;
    }

    public SourceScan source() {
        return held.scan();
    }

    /**
     * The mods the source declares, see {@link DeclaredMods#of}.
     */
    public List<ModDescriptor> mods() {
        return index.mods().of(held.scan().source());
    }

    /**
     * The binary name the class loads under, such as {@code com.example.Foo$Bar}.
     */
    @Override
    public String name() {
        return internalName().replace('/', '.');
    }

    /**
     * The internal name the class loads under, such as {@code com/example/Foo$Bar}.
     */
    public String internalName() {
        return index.named(stored);
    }

    /**
     * The internal name the source holds the class under, which production obfuscates for Minecraft's own classes. The
     * names inside {@link #header}, {@link #info} and {@link #uses} are the source's too.
     */
    public String storedName() {
        return stored;
    }

    /**
     * Null when the class could not be read.
     */
    public ClassInfo.@Nullable Header header() {
        return held.code().header(at);
    }

    /**
     * Null when the class could not be read.
     */
    public @Nullable ClassInfo info() {
        if (info == null) {
            info = held.code().info(at);
        }
        return info;
    }

    /**
     * What the class's code uses, see {@link SourceIndex#uses(SourceScan)}.
     */
    public ClassUses uses() {
        return index.uses(held).uses(at);
    }

    /**
     * Whether this copy of the class is the one that loads.
     */
    public boolean loads() {
        return index.loads(held, at, stored);
    }

    /**
     * Loads the class through the game loader, without initializing it.
     *
     * @throws TypeNotPresentException when it can't be found, as for a class {@code @SideOnly} strips
     * @throws IllegalStateException   before the game loader exists
     */
    public Class<?> load() {
        try {
            return Class.forName(name(), false, index.gameLoader());
        } catch (ClassNotFoundException e) {
            throw new TypeNotPresentException(name(), e);
        }
    }

    /**
     * Loads the class and calls its public constructor without parameters.
     *
     * @throws ClassCastException    when the class isn't a {@code type}
     * @throws IllegalStateException when it can't be constructed, naming the class and its source
     */
    public <T> T construct(Class<T> type) {
        Class<? extends T> loaded = load().asSubclass(type);
        try {
            return loaded.getConstructor().newInstance();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Could not construct " + name() + " from " + held.scan().source(), e);
        }
    }

    @Override
    public String toString() {
        return name() + " in " + held.scan().source();
    }

    SourceIndex index() {
        return index;
    }

}
