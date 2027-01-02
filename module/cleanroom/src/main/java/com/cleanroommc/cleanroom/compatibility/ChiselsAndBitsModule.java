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

import com.cleanroommc.cleanroom.boot.transform.Access;
import com.cleanroommc.cleanroom.boot.transform.Descriptor;
import com.cleanroommc.cleanroom.boot.transform.InstructionMatch;
import com.cleanroommc.cleanroom.boot.transform.Op;
import com.cleanroommc.cleanroom.boot.util.Boot;

/**
 * Chisels &amp; Bits' {@code VoxelBlob} asks every block state which render layers it draws in, in its static init and on
 * each {@code clearCache}. A mod's recipe can initialise it during init, so the client thread waits for the first model
 * load, since CTM's {@code canRenderInLayer} hook reads models. The patch marks the cache stale there instead, and
 * {@code filter}, its only reader, rebuilds it first.
 */
@Boot
@PatchModule(classes = ChiselsAndBitsModule.TARGET)
public final class ChiselsAndBitsModule extends CompatibilityTransformer {

    static final String TARGET = "mod/chiselsandbits/chiseledblock/data/VoxelBlob";

    private static final String OWNER = TARGET;
    private static final String VOID = Descriptor.VOID_METHOD;
    private static final String FILTER = Descriptor.method(Descriptor.BOOLEAN, "net/minecraft/util/BlockRenderLayer");
    private static final String STALE = "cleanroom$stale";
    private static final String LAYERS = "cleanroom$layers";
    private static final String UPDATE = "updateCacheClient";

    public ChiselsAndBitsModule() {
        super("cleanroom:chiselsandbits",
                editor -> {
                    editor.method("clearCache", VOID)
                            .on(InstructionMatch.call(null, OWNER, UPDATE, VOID, null))
                            .replaceWith(code -> code.pushBoolean(true).putStatic(OWNER, STALE, Descriptor.BOOLEAN));
                    editor.method("filter", FILTER)
                            .atEntry(code -> code.getStatic(OWNER, STALE, Descriptor.BOOLEAN)
                                    .ifThen(Op.IFNE, then -> then.invokeStatic(OWNER, LAYERS, VOID)));
                    editor.addField(STALE, Descriptor.BOOLEAN,
                            Access.PRIVATE | Access.STATIC | Access.VOLATILE | Access.SYNTHETIC);
                    editor.addMethod(LAYERS, VOID,
                            Access.PRIVATE | Access.STATIC | Access.SYNCHRONIZED | Access.SYNTHETIC,
                            code -> code.getStatic(OWNER, STALE, Descriptor.BOOLEAN)
                                    .ifThen(Op.IFNE, then -> then
                                                    .invokeStatic(OWNER, UPDATE, VOID)
                                                    .pushBoolean(false)
                                                    .putStatic(OWNER, STALE, Descriptor.BOOLEAN))
                                    .returnVoid());
                },
                TARGET);
    }

}
