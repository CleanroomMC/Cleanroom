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

import com.cleanroommc.cleanroom.boot.transform.Descriptor;
import com.cleanroommc.cleanroom.boot.util.Boot;

import java.util.List;

/**
 * Rewrites the {@code ObfMapping$ObfRemapper} of CodeChickenLib, ChickenASM and the copies other mods ship to look
 * members up through {@link CompatibilityHooks#obfuscatedMemberName}. Their constructors copy every srg name out of
 * {@code FMLDeobfuscatingRemapper}'s {@code rawFieldMaps} and {@code rawMethodMaps}, which the remapper doesn't keep,
 * and only {@code mapFieldName} and {@code mapMethodName} read the copies.
 */
@Boot
@PatchModule(classes = {
                "codechicken/lib/reflect/ObfMapping$ObfRemapper", "codechicken/asm/ObfMapping$ObfRemapper",
                "gregtech/common/asm/util/ObfMapping$ObfRemapper", "gregtech/asm/util/ObfMapping$ObfRemapper",
                "com/cleanroommc/multiblocked/core/asm/util/ObfMapping$ObfRemapper",
                "com/nomiceu/nomilabs/core/ObfMapping$ObfRemapper", "gtr/common/asm/util/ObfMapping$ObfRemapper",
                "me/objects/blocks/work_tables/basic_armor_table/ObfMapping$ObfRemapper",
                "com/dooberjaz/mooresmod/util/recipe/CodeChickenLibWorkaround/ObfMapping$ObfRemapper"
        })
public final class CodeChickenLibModule extends CompatibilityTransformer {

    public static final List<String> TARGETS = List.of("codechicken/lib/reflect/ObfMapping$ObfRemapper",
            "codechicken/asm/ObfMapping$ObfRemapper", "gregtech/common/asm/util/ObfMapping$ObfRemapper",
            "gregtech/asm/util/ObfMapping$ObfRemapper",
            "com/cleanroommc/multiblocked/core/asm/util/ObfMapping$ObfRemapper",
            "com/nomiceu/nomilabs/core/ObfMapping$ObfRemapper", "gtr/common/asm/util/ObfMapping$ObfRemapper",
            "me/objects/blocks/work_tables/basic_armor_table/ObfMapping$ObfRemapper",
            "com/dooberjaz/mooresmod/util/recipe/CodeChickenLibWorkaround/ObfMapping$ObfRemapper");
    private static final String REMAPPER = "org/objectweb/asm/commons/Remapper";
    private static final String MAP_MEMBER = Descriptor.method(Descriptor.STRING, Descriptor.STRING, Descriptor.STRING,
            Descriptor.STRING);
    private static final String OBF_NAME = Descriptor.method(Descriptor.STRING, Descriptor.STRING, Descriptor.STRING,
            Descriptor.BOOLEAN);

    public CodeChickenLibModule() {
        super("cleanroom:codechickenlib", TARGETS, editor -> {
            editor.constructors()
                    .replaceBody(code -> code.loadThis()
                            .invokeConstructor(REMAPPER, Descriptor.VOID_METHOD)
                            .returnVoid());
            editor.method("mapFieldName", MAP_MEMBER)
                    .replaceBody(code -> code
                            .aload(1)
                            .aload(2)
                            .pushBoolean(false)
                            .invokeStatic(COMPATIBILITY_HOOKS, "obfuscatedMemberName", OBF_NAME)
                            .areturn());
            editor.method("mapMethodName", MAP_MEMBER)
                    .replaceBody(code -> code
                            .aload(1)
                            .aload(2)
                            .pushBoolean(true)
                            .invokeStatic(COMPATIBILITY_HOOKS, "obfuscatedMemberName", OBF_NAME)
                            .areturn());
        });
    }

}
