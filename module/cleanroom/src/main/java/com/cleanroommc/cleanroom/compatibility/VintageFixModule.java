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
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import java.util.Map;

/**
 * Turns off VintageFix's options that overlap Strata's asset loading, and its model deduplication, reporting each one
 * that was on.
 * <p>
 * Its transformer cache unwraps {@code ASMTransformerWrapper.TransformerWrapper} by reflecting on {@code parent}.
 * Cleanroom registers coremod transformers unwrapped, so the lookup is dropped and each read returns the transformer.
 */
@Boot
@PatchModule(classes = VintageFixModule.TARGET)
public final class VintageFixModule extends CompatibilityTransformer {

    static final String TARGET = "org/embeddedt/vintagefix/core/MixinConfigPlugin";
    private static final String TRANSFORMER_CACHE = "org/embeddedt/vintagefix/transformercache/TransformerCache";
    // The compatibility step routes Field.get here before this transform runs
    private static final String PREFIX = "org.embeddedt.vintagefix.";
    private static final Map<String, String> TURNED_OFF = Map.of("mixin.allocation_rate.MixinBiome",
            "resets the Forge event phase through an incompatible setter", "mixin.dynamic_resources",
            "overlaps Strata's asset loading", "mixin.textures", "overlaps Strata's asset loading",
            "mixin.resourcepacks", "overlaps Strata's asset loading", "mixin.blockstates",
            "overlaps Cleanroom's block state table", "mixin.model_optimizations.simpler_perspective_wrapper",
            "overlaps Strata's model baking",
            // Each takes one lock for every model, so parallel baking waits on it
            "mixin.model_optimizations.dedup_baked_quad",
            "serializes model baking", "mixin.model_optimizations.dedup_multipart", "serializes model baking",
            "mixin.model_optimizations.location_canon", "serializes model baking");
    private static final ObjSet<String> reported = ObjSet.concurrent();
    private static final String HOOKS = "com/cleanroommc/cleanroom/compatibility/VintageFixModule";
    private static final String NAME_CHECK = Descriptor.method(Descriptor.BOOLEAN, Descriptor.STRING);

    public VintageFixModule() {
        super("cleanroom:vintagefix", TARGET, TRANSFORMER_CACHE);
    }

    /**
     * @param name a VintageFix mixin, with or without its package prefix
     */
    public static boolean overlaps(String name) {
        String unprefixed = name.startsWith(PREFIX) ? name.substring(PREFIX.length()) : name;
        for (Map.Entry<String, String> option : TURNED_OFF.entrySet()) {
            if (unprefixed.equals(option.getKey()) || unprefixed.startsWith(option.getKey() + ".")) {
                if (reported.add(option.getKey())) {
                    CleanroomLog.compatibility()
                            .warn("VintageFix's {} {}, so Cleanroom turns it off", option.getKey(), option.getValue());
                }
                return true;
            }
        }
        return false;
    }

    @Override
    public void transform(ClassTarget target, ClassEditor editor) {
        if (TRANSFORMER_CACHE.equals(target.name())) {
            editor.allMethods()
                    .on(InstructionMatch.callNamed("org/embeddedt/vintagefix/util/Reflector", "findField"))
                    .replaceWith(code -> code.pop2().pushNull())
                    .on(InstructionMatch.callNamed("java/lang/reflect/Field", "get")
                                    .or(InstructionMatch.callNamed(COMPATIBILITY_HOOKS, "get")))
                    .replaceWith(code -> code.swap().pop());
            return;
        }
        editor.method("isMixinClassApplied", NAME_CHECK)
                .guardEntry(code -> code.aload(0).invokeStatic(HOOKS, "overlaps", NAME_CHECK), Op.IFEQ,
                        overlaps -> overlaps.pushInt(0).ireturn());
    }

}
