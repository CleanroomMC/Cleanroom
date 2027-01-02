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
import com.cleanroommc.cleanroom.boot.util.Boot;

import java.util.List;
import java.util.Objects;

/**
 * EXCore's quad helper, which Ender Compass and Ender's Magic copy, looks up {@code UnpackedBakedQuad.unpackedData} in
 * its static init. That field is gone, so the lookup goes too, and {@code unpack} asks
 * {@link ModClientHooks#unpackedData} for the vertices.
 */
@Boot
@PatchModule(classes = {
                "code/elix_x/excore/utils/client/render/model/UnpackedBakedQuad",
                "hohserg/endercompass/util/render/elix_x/baked/UnpackedBakedQuad",
                "ru/mousecray/endmagic/util/render/elix_x/baked/UnpackedBakedQuad"
        },
        config = "exCore")
public final class EXCoreModule extends CompatibilityTransformer {

    public static final List<String> TARGETS = List.of("code/elix_x/excore/utils/client/render/model/UnpackedBakedQuad",
            "hohserg/endercompass/util/render/elix_x/baked/UnpackedBakedQuad",
            "ru/mousecray/endmagic/util/render/elix_x/baked/UnpackedBakedQuad");
    private static final String QUAD = "net/minecraft/client/renderer/block/model/BakedQuad";
    private static final String FORGE_QUAD = "net/minecraftforge/client/model/pipeline/UnpackedBakedQuad";
    private static final String UNPACKED_DATA = Descriptor.method(Descriptor.arrayOf(Descriptor.FLOAT, 3), QUAD);

    public EXCoreModule() {
        super("cleanroom:excore", TARGETS);
    }

    @Override
    public void transform(ClassTarget target, ClassEditor editor) {
        String unpack = Descriptor.method(target.name(), FORGE_QUAD);
        editor.staticInitializer().returnVoid();
        // Turns unpackedData.get(quad).get() into ModClientHooks.unpackedData(quad)
        editor.method("unpack", unpack)
                .on(InstructionMatch.fieldNamed("unpackedData"))
                .remove()
                .on(InstructionMatch.callNamed("get"))
                .replaceWith((invoke, code) -> {
                    if (Descriptor.parameterCount(Objects.requireNonNull(invoke.memberDescriptor())) == 1) {
                        code.invokeStatic(CLIENT_HOOKS, "unpackedData", UNPACKED_DATA);
                    }
                });
    }

}
