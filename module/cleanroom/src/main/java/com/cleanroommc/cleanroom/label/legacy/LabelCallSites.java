/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.label.legacy;

import com.cleanroommc.cleanroom.boot.transform.ClassTarget;
import com.cleanroommc.cleanroom.boot.transform.ClassTransformer;
import com.cleanroommc.cleanroom.boot.transform.Descriptor;
import com.cleanroommc.cleanroom.boot.transform.InstructionMatch;
import com.cleanroommc.cleanroom.boot.transform.PoolFilter;
import com.cleanroommc.cleanroom.boot.util.Boot;

import java.lang.classfile.ClassFile;

/**
 * Links a mod's {@code OreDictionary.getOreID} and {@code getOres} calls with a constant name once, through
 * {@code invokedynamic}, so they skip the name lookup on every later call. Only Forge mods' Java 8 classes are rewritten.
 */
@Boot
public final class LabelCallSites {

    private static final String OREDICT = "net/minecraftforge/oredict/OreDictionary";
    private static final String LABELS = "com/cleanroommc/cleanroom/label/legacy/OreLabels";
    private static final String BOOTSTRAP = "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;"
            + "Ljava/lang/invoke/MethodType;Ljava/lang/String;)Ljava/lang/invoke/CallSite;";
    private static final Descriptor.MethodHandle ID = Descriptor.staticHandle(LABELS, "linkId", BOOTSTRAP);
    private static final Descriptor.MethodHandle ORES = Descriptor.staticHandle(LABELS, "linkOres", BOOTSTRAP);
    private static final InstructionMatch NAME = InstructionMatch.anyStringConstant();
    private static final InstructionMatch GET_ID = InstructionMatch.staticCall(OREDICT, "getOreID",
            "(Ljava/lang/String;)I");
    private static final InstructionMatch GET_ORES = InstructionMatch.staticCall(OREDICT, "getOres",
            "(Ljava/lang/String;)Lnet/minecraft/util/NonNullList;");

    public static final ClassTransformer TRANSFORMER = ClassTransformer.named("cleanroom:label_call_sites")
            .beforeLast()
            .signature("2")
            .when(ClassTarget::isLegacyModClass)
            .requirePool(PoolFilter.majorVersion(ClassFile.JAVA_8_VERSION).and(PoolFilter.containsUtf8(OREDICT)))
            .edit(editor -> editor.preserveFrames()
                    .allMethods()
                    .sequence(NAME, GET_ID)
                    .strictRaw()
                    .replaceBoth((name, code) -> code.invokeDynamic("oreId", "()I", ID, name.constantValue()), _ -> { })
                    .sequence(NAME, GET_ORES)
                    .strictRaw()
                    .replaceBoth((name, code) -> code.invokeDynamic("ores", "()Lnet/minecraft/util/NonNullList;", ORES,
                                    name.constantValue()),
                            _ -> { }));

    private LabelCallSites() { }

}
