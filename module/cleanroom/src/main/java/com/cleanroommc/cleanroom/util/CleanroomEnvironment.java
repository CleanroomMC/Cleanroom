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

import org.jspecify.annotations.Nullable;

import net.minecraft.launchwrapper.Launch;
import net.minecraftforge.fml.relauncher.Side;

import java.nio.file.Path;

public final class CleanroomEnvironment {

    private static final int MIN_JAVA_VERSION = Integer.parseInt("@{MIN_JAVA_VERSION}");
    private static final int MAX_JAVA_VERSION = Integer.parseInt("@{MAX_JAVA_VERSION}");

    private static @Nullable Path gameDirectory;
    private static @Nullable Side side;
    private static boolean deobfuscated;
    private static boolean development;

    private CleanroomEnvironment() { }

    /**
     * {@code Boot} calls this before any participant starts.
     */
    public static void setup(Path gameDirectory, boolean client, boolean deobfuscated, boolean development) {
        CleanroomEnvironment.gameDirectory = gameDirectory.toAbsolutePath().normalize();
        setup(client, deobfuscated, development);
    }

    /**
     * Sets the side and environment flags without overriding {@link #gameDirectory()}.
     */
    public static void setup(boolean client, boolean deobfuscated, boolean development) {
        CleanroomEnvironment.side = client ? Side.CLIENT : Side.SERVER;
        CleanroomEnvironment.deobfuscated = deobfuscated;
        CleanroomEnvironment.development = development;
    }

    /**
     * The minimum Java feature version Cleanroom requires.
     * Also set as the {@code cleanroom.java.min} system property at boot.
     */
    public static int minimumJavaVersion() {
        return MIN_JAVA_VERSION;
    }

    /**
     * The highest Java feature version Cleanroom currently supports.
     * Also set as the {@code cleanroom.java.max} system property at boot.
     */
    public static int maximumJavaVersion() {
        return MAX_JAVA_VERSION;
    }

    /**
     * Whether the game runs on MCP names, so SRG names in mods' data need mapping.
     */
    public static boolean isDeobfuscated() {
        return deobfuscated;
    }

    /**
     * Whether this is a dev workspace. Independent of names, so a production run on MCP names is not one.
     */
    public static boolean isDevelopment() {
        return development;
    }

    /**
     * The game directory as an absolute, normalized path.
     * Falls back to {@link Launch#minecraftHome} if {@code setup} has not provided one.
     *
     * @throws IllegalStateException if neither is set
     */
    public static Path gameDirectory() {
        Path dir = gameDirectory;
        if (dir != null) {
            return dir;
        }
        if (Launch.minecraftHome != null) {
            return Launch.minecraftHome.toPath().toAbsolutePath().normalize();
        }
        throw new IllegalStateException("Game directory not yet set.");
    }

    /**
     * The {@code config} directory inside {@link #gameDirectory()}. It is not guaranteed to exist.
     *
     * @throws IllegalStateException if the game directory is not set
     */
    public static Path configDirectory() {
        return gameDirectory().resolve("config");
    }

    /**
     * The {@code mods} directory inside {@link #gameDirectory()}. It is not guaranteed to exist.
     *
     * @throws IllegalStateException if the game directory is not set
     */
    public static Path modsDirectory() {
        return gameDirectory().resolve("mods");
    }

    /**
     * The physical side the game runs on. An integrated server still reports {@link Side#CLIENT}.
     *
     * @throws IllegalStateException if called before {@code setup}
     */
    public static Side side() {
        if (side == null) {
            throw new IllegalStateException("Side not yet set.");
        }
        return side;
    }

}
