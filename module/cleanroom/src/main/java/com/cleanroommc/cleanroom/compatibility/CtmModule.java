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
import com.cleanroommc.cleanroom.boot.util.Boot;

/**
 * CTM caches texture metadata in a static {@code HashMap}, which models write as they load on several threads. The
 * methods reading and clearing it run one at a time. The cache holds nulls, so it stays a {@code HashMap}.
 * <p>
 * Its {@code ModelBakeEvent} handler runs through {@link com.cleanroommc.cleanroom.compatibility.client.ConnectedTextures},
 * which looks for the models to wrap on several threads.
 */
@Boot
@PatchModule(classes = CtmModule.TARGET)
public final class CtmModule extends CompatibilityTransformer {

    static final String TARGET = "team/chisel/ctm/client/util/ResourceUtil";
    static final String HANDLER = "team/chisel/ctm/client/util/TextureMetadataHandler";
    private static final String BAKE = Descriptor.method(Descriptor.VOID, Descriptor.OBJECT,
            "net/minecraftforge/client/event/ModelBakeEvent");

    public CtmModule() {
        super("cleanroom:ctm", TARGET, HANDLER);
    }

    @Override
    public void transform(ClassTarget target, ClassEditor editor) {
        if (HANDLER.equals(target.name())) {
            editor.methodsNamed("onModelBake")
                    .replaceBody(code -> code.aload(0)
                            .aload(1)
                            .invokeStatic("com/cleanroommc/cleanroom/compatibility/client/ConnectedTextures",
                                    "onModelBake", BAKE)
                            .returnVoid());
            return;
        }
        editor.methods(method -> method.name().equals("invalidateCaches")
                || method.name().equals("getMetadata")
                        && method.descriptor().startsWith("(Lnet/minecraft/util/ResourceLocation;)"))
                .makeSynchronized();
    }

}
