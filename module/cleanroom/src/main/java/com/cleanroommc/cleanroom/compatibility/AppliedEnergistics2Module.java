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
import com.cleanroommc.cleanroom.boot.transform.Descriptor;
import com.cleanroommc.cleanroom.boot.transform.InstructionMatch;
import com.cleanroommc.cleanroom.boot.transform.Op;
import com.cleanroommc.cleanroom.boot.util.Boot;

/**
 * AE2 Unofficial Extended Life's {@code BlockRendering} wraps a block's baked model in an {@code AutoRotatingModel} on every model bake, and
 * adds each wrapper to a list it never clears, so that a resource reload empties the wrapper's quad cache. Each old
 * wrapper keeps its {@code ModelLoader} and that loader's whole model registry alive, about 600 MB per reload in large
 * packs. A bake makes fresh wrappers with empty caches, so the wrappers are no longer listed.
 * <p>
 * {@code DummyFluidItemModel} lives from startup on and keeps the base model of its first bake, which holds the startup
 * {@code ModelLoader} and ignores the base model a later resource pack brings. It reads the base model on every bake.
 */
@Boot
@PatchModule(classes = AppliedEnergistics2Module.TARGET, config = "appliedEnergistics2")
public final class AppliedEnergistics2Module extends CompatibilityTransformer {

    static final String TARGET = "appeng/bootstrap/BlockRendering";
    static final String FLUID = "appeng/client/render/DummyFluidItemModel";
    private static final String ROTATING = "appeng/client/render/model/AutoRotatingModel";
    private static final String BAKED = "net/minecraft/client/renderer/block/model/IBakedModel";
    private static final String CUSTOMIZER = Descriptor.method(BAKED,
            "net/minecraft/client/renderer/block/model/ModelResourceLocation", BAKED);

    public AppliedEnergistics2Module() {
        super("cleanroom:appliedenergistics2", TARGET, FLUID);
    }

    @Override
    public void transform(ClassTarget target, ClassEditor editor) {
        if (FLUID.equals(target.name())) {
            // Cache check falls through to the registry read
            editor.methodsNamed("getBaseModel").on(InstructionMatch.opcode(Op.IFNONNULL)).replaceWithOp(Op.POP);
            return;
        }
        // Static lambda belongs to a build that lists no wrappers
        editor.methods(m -> !m.isStatic() && m.name().startsWith("lambda$apply$") && m.descriptor().equals(CUSTOMIZER))
                .replaceBody(code -> code.newObject(ROTATING)
                        .dup()
                        .aload(2)
                        .invokeConstructor(ROTATING, Descriptor.method(Descriptor.VOID, BAKED))
                        .areturn());
    }

}
