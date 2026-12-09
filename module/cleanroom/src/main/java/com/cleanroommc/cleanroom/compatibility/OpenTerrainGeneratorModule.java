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

import com.cleanroommc.cleanroom.boot.transform.ClassEditor;
import com.cleanroommc.cleanroom.boot.transform.ClassTarget;
import com.cleanroommc.cleanroom.boot.transform.CodeEmitter;
import com.cleanroommc.cleanroom.boot.transform.Descriptor;
import com.cleanroommc.cleanroom.boot.transform.InstructionMatch;
import com.cleanroommc.cleanroom.boot.util.Boot;

/**
 * Open Terrain Generator reads Forge's private fields by reflection.
 * <ul>
 * <li>{@code ForgeBiomeRegistryManager} types its biomes when a world loads, after mods loaded, when
 * {@code BiomeDictionary} refuses writes. Its {@code addTypes} calls go to
 * {@link ModHooks#openTerrainGeneratorTypes}, which {@link ModHooks#openTerrainGeneratorLabels} writes on each
 * bake.</li>
 * <li>{@code WorldLoader.clearBiomeDictionary} casts the maps of {@code BiomeDictionary}'s fields to {@code HashMap},
 * clears them and adds back the types of biomes still registered. Its {@code getDeclaredFields} calls go to
 * {@link ModHooks#openTerrainGeneratorFields}, which drops the types of unregistered biomes and finds no fields, and
 * its {@code addTypes} calls go away.</li>
 * </ul>
 */
@Boot
@PatchModule(classes = OpenTerrainGeneratorModule.TARGET, config = "openTerrainGenerator")
public final class OpenTerrainGeneratorModule extends CompatibilityTransformer {

    static final String TARGET = "com/pg85/otg/forge/world/WorldLoader";
    static final String REGISTRY_MANAGER = "com/pg85/otg/forge/biomes/ForgeBiomeRegistryManager";
    private static final String FIELDS = "[Ljava/lang/reflect/Field;";
    private static final String BIOME_DICTIONARY = "net/minecraftforge/common/BiomeDictionary";
    private static final String ADD_TYPES = Descriptor.method(Descriptor.VOID, "net/minecraft/world/biome/Biome",
            "[Lnet/minecraftforge/common/BiomeDictionary$Type;");

    public OpenTerrainGeneratorModule() {
        super("cleanroom:openterraingenerator", TARGET, REGISTRY_MANAGER);
    }

    @Override
    public void transform(ClassTarget target, ClassEditor editor) {
        if (REGISTRY_MANAGER.equals(target.name())) {
            editor.allMethods()
                    .on(InstructionMatch.callNamed(BIOME_DICTIONARY, "addTypes"))
                    .redirectToStatic(MOD_HOOKS, "openTerrainGeneratorTypes", ADD_TYPES);
            return;
        }
        editor.methodsNamed("clearBiomeDictionary")
                .on(InstructionMatch.callNamed(Descriptor.CLASS, "getDeclaredFields"))
                .redirectToStatic(MOD_HOOKS, "openTerrainGeneratorFields", Descriptor.method(FIELDS, Descriptor.CLASS))
                .on(InstructionMatch.callNamed(BIOME_DICTIONARY, "addTypes"))
                .replaceWith(CodeEmitter::pop2);
    }

}
