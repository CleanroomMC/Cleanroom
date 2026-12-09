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
import com.cleanroommc.cleanroom.boot.transform.Op;
import com.cleanroommc.cleanroom.boot.util.Boot;

import java.util.Objects;

/**
 * IC2 spreads UU values through its recipe graph on a background thread, and each time a value drops it looks up every
 * input of every recipe the item feeds by stack equality, NBT included. That kept a core busy for minutes in large
 * packs. Lookups go through {@link ModHooks#ic2Nodes}, which finds each input's nodes once per calculation.
 */
@Boot
@PatchModule(classes = IndustrialCraft2Module.GRAPH, config = "industrialCraft2")
public final class IndustrialCraft2Module extends CompatibilityTransformer {

    static final String GRAPH = "ic2/core/uu/UuGraph";
    static final String NODE = "ic2/core/uu/UuGraph$Node";
    private static final String COLLECTION = "java/util/Collection";
    private static final String NODES = Descriptor.method(COLLECTION, Descriptor.OBJECT);

    public IndustrialCraft2Module() {
        super("cleanroom:ic2", GRAPH, NODE);
    }

    private static void forget(CodeEmitter code) {
        code.invokeStatic(MOD_HOOKS, "ic2ForgetNodes", Descriptor.VOID_METHOD);
    }

    @Override
    public void transform(ClassTarget target, ClassEditor editor) {
        if (NODE.equals(target.name())) {
            editor.methodsNamed("updateValue")
                    .on(insn -> insn.op() == Op.INVOKESTATIC
                            && GRAPH.equals(insn.owner())
                            && Descriptor.type(COLLECTION)
                                    .equals(Descriptor.returnType(Objects.requireNonNull(insn.memberDescriptor()))))
                    .redirectToStatic(MOD_HOOKS, "ic2Nodes", NODES);
            return;
        }
        editor.methodsNamed("processRecipes")
                .atEntry(IndustrialCraft2Module::forget)
                .beforeReturns(IndustrialCraft2Module::forget);
    }

}
