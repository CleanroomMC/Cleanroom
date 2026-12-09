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

import java.util.Objects;
import java.util.Set;

/**
 * Cleanroom registers coremod transformers unwrapped and has no {@code ASMTransformerWrapper}. In these classes a
 * {@code TransformerWrapper} check, cast or class literal names {@code IClassTransformer} instead, and its calls go to
 * the transformer. Reads of its {@code parent} are each mod's own, see {@link TickCentralModule},
 * {@link VintageFixModule} and {@link KpanModule}.
 * <p>
 * Most of these classes sit in their coremod's transformer exclusions, so only the ClassFile stage sees them.
 */
@Boot
@PatchModule(classes = {
                "com/github/terminatornl/tickcentral/asm/Compatibility$OrderedArrayList",
                "org/embeddedt/vintagefix/transformercache/TransformerCache",
                "com/cleanroommc/groovyscript/sandbox/transformer/AsmDecompileHelper",
                "kpan/better_fc/asm/core/ASMTransformer", "kpan/better_fc/asm/hook/HK_Loader",
                "kpan/b_water_mesh/asm/core/AsmTransformer", "kpan/heavy_fallings/asm/core/AsmTransformer"
        })
public final class TransformerWrapperModule extends CompatibilityTransformer {

    public static final Set<String> TARGETS = Set.of(
            "com/github/terminatornl/tickcentral/asm/Compatibility$OrderedArrayList",
            "org/embeddedt/vintagefix/transformercache/TransformerCache",
            "com/cleanroommc/groovyscript/sandbox/transformer/AsmDecompileHelper",
            "kpan/better_fc/asm/core/ASMTransformer", "kpan/better_fc/asm/hook/HK_Loader",
            "kpan/b_water_mesh/asm/core/AsmTransformer", "kpan/heavy_fallings/asm/core/AsmTransformer");
    private static final String TRANSFORMER_WRAPPER = "net/minecraftforge/fml/common/asm/ASMTransformerWrapper$TransformerWrapper";
    private static final String CLASS_TRANSFORMER = "net/minecraft/launchwrapper/IClassTransformer";

    public TransformerWrapperModule() {
        super("cleanroom:transformer_wrapper", TARGETS,
                editor -> editor.allMethods()
                        .on(InstructionMatch.checkCast(TRANSFORMER_WRAPPER))
                        .replaceWith(code -> code.checkCast(CLASS_TRANSFORMER))
                        .on(InstructionMatch.instanceOf(TRANSFORMER_WRAPPER))
                        .replaceWith(code -> code.instanceOf(CLASS_TRANSFORMER))
                        .on(InstructionMatch.classConstant(TRANSFORMER_WRAPPER))
                        .replaceWith(code -> code.pushClass(CLASS_TRANSFORMER))
                        .on(InstructionMatch.callOn(TRANSFORMER_WRAPPER))
                        .replaceWith((insn, code) -> {
                            String type = Objects.requireNonNull(insn.memberDescriptor());
                            if ("transform".equals(insn.memberName())) {
                                code.invokeInterface(CLASS_TRANSFORMER, "transform", type);
                            } else {
                                code.invokeVirtual(Descriptor.OBJECT, Objects.requireNonNull(insn.memberName()), type);
                            }
                        }));
    }

}
