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

/**
 * The manifest attributes and values Bedrock and the legacy module both read.
 */
public final class ManifestKeys {

    public static final String CORE_PLUGIN = "FMLCorePlugin";
    public static final String TWEAK_CLASS = "TweakClass";
    public static final String BANSOUKOU = "Bansoukou";
    public static final String CORE_PLUGIN_HOLDS_MOD = "FMLCorePluginContainsFMLMod";
    public static final String NON_MOD_DEPS = "NonModDeps";
    public static final String FORGE_MOD_TYPE = "FML";
    public static final String MIXIN_TWEAKER = "org.spongepowered.asm.launch.MixinTweaker";
    public static final String FILE_DIRECTOR_TWEAKER = "net.jan.moddirector.launchwrapper.ModDirectorTweaker";
    static final String MOD_TYPE = "ModType";
    static final String FORCE_LOAD_AS_MOD = "ForceLoadAsMod";
    static final String MIXIN_CONFIGS = "MixinConfigs";
    static final String CRL_MOD_TYPE = "CRL";

    private ManifestKeys() { }

}
