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
import com.cleanroommc.cleanroom.boot.transform.InstructionMatch;
import com.cleanroommc.cleanroom.boot.transform.Op;
import com.cleanroommc.cleanroom.boot.util.Boot;

import java.util.List;

/**
 * LoliASM and its forks delay item capabilities by replacing {@code ItemStack}'s methods, which leaves Cleanroom's
 * record of built capabilities unset, so saving drops what changed. Their {@code delayItemStackCapabilityInit} option
 * always reads {@code false}, which keeps their {@code ItemStack} transformer and mixins out.
 * {@code packageStringCanonicalization} does too, since it retypes {@code ModCandidate}'s package list.
 * <p>
 * LoliASM's vertex data pool is one set under one lock, which the threads baking models wait on. Its callers share the
 * same arrays through {@link com.cleanroommc.cleanroom.strata.client.VertexPool} instead.
 * <p>
 * {@code JavaFixes} walks the permissions of every jar each time a dimension loads, to share strings it already shared
 * when the game started, so only that first walk is left.
 */
@Boot
@PatchModule(classes = { "zone/rong/loliasm/config/LoliConfig", "mirror/normalasm/config/NormalConfig" })
public final class LoliASMModule extends CompatibilityTransformer {

    public static final List<String> TARGETS = List.of("zone/rong/loliasm/config/LoliConfig",
            "mirror/normalasm/config/NormalConfig", "zone/rong/loliasm/bakedquad/LoliVertexDataPool",
            "zone/rong/loliasm/common/java/JavaFixes", "mirror/normalasm/common/java/JavaFixes");
    private static final String VERTEX_POOL = "zone/rong/loliasm/bakedquad/LoliVertexDataPool";
    private static final String SHARE = "([I)[I";
    private static final String SHARE_QUAD = "([ILnet/minecraft/client/renderer/block/model/BakedQuad;)[I";

    public LoliASMModule() {
        super("cleanroom:loliasm", TARGETS);
    }

    @Override
    public void transform(ClassTarget target, ClassEditor editor) {
        if (VERTEX_POOL.equals(target.name())) {
            editor.method("canonicalize", SHARE).delegateToStatic(CLIENT_HOOKS, "loliVertices", SHARE);
            editor.method("canonicalize", SHARE_QUAD).delegateToStatic(CLIENT_HOOKS, "loliVertices", SHARE_QUAD);
            editor.method("invalidate", "()V")
                    .atEntry(code -> code.invokeStatic(CLIENT_HOOKS, "dropLoliVertices", "()V"));
            return;
        }
        if (target.name().endsWith("/JavaFixes")) {
            editor.methodsNamed("onWorldLoad").returnVoid();
            return;
        }
        for (String option : List.of("delayItemStackCapabilityInit", "packageStringCanonicalization")) {
            editor.allMethods()
                    .on(InstructionMatch.fieldWriteNamed(option).and(InstructionMatch.opcode(Op.PUTFIELD)))
                    .insertBefore(code -> code.pop().pushInt(0));
        }
    }

}
