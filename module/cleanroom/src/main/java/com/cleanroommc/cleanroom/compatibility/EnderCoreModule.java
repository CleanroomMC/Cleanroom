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
import com.cleanroommc.cleanroom.boot.transform.InstructionMatch;
import com.cleanroommc.cleanroom.boot.util.Boot;

/**
 * EnderCore writes its {@code isElytraFlying} method on a {@code ClassWriter} that never had {@code visit} called, so
 * ASM 9 sees class version 0 and rejects its frames. The writer is visited right after it is stored.
 */
@Boot
@PatchModule(classes = EnderCoreModule.TARGET, config = "enderCore")
public final class EnderCoreModule extends CompatibilityTransformer {

    static final String TARGET = "com/enderio/core/common/transform/EnderCoreTransformer";
    private static final String CLASS_WRITER = "org/objectweb/asm/ClassWriter";
    private static final String TRANSFORM = Descriptor.method("[B", Descriptor.STRING, Descriptor.STRING, "[B");
    private static final String WRITER_INIT = Descriptor.method(Descriptor.VOID, "org/objectweb/asm/ClassReader",
            Descriptor.INT);
    private static final String VISIT = Descriptor.method(Descriptor.VOID, Descriptor.INT, Descriptor.INT,
            Descriptor.STRING, Descriptor.STRING, Descriptor.STRING, "[Ljava/lang/String;");

    public EnderCoreModule() {
        super("cleanroom:endercore", editor -> editor
                        .method("transform", TRANSFORM)
                        .after(InstructionMatch.constructorCall(CLASS_WRITER, WRITER_INIT))
                        .nextMatching(InstructionMatch.anyStore())
                        .insertAfter((store, code) -> code.aload(store.varSlot())
                                .bipush(52)
                                .pushInt(1)
                                .pushConstant("net/minecraft/entity/player/EntityPlayer")
                                .pushNull()
                                .pushConstant("net/minecraft/entity/EntityLivingBase")
                                .pushNull()
                                .invokeVirtual(CLASS_WRITER, "visit", VISIT)),
                TARGET);
    }

}
