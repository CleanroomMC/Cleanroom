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
import com.cleanroommc.cleanroom.boot.transform.ClassEditor;
import com.cleanroommc.cleanroom.boot.transform.ClassTarget;
import com.cleanroommc.cleanroom.boot.transform.CodeCapture;
import com.cleanroommc.cleanroom.boot.transform.Descriptor;
import com.cleanroommc.cleanroom.boot.transform.InstructionMatch;
import com.cleanroommc.cleanroom.boot.transform.LabelRef;
import com.cleanroommc.cleanroom.boot.util.Boot;

/**
 * Industrial Foregoing bakes its contributors' cat ears model in its client proxy's init, which reads the blocks
 * atlas, so the client thread waits for the first model load there. The patch moves the bake into a method its only
 * reader calls on the first render.
 */
@Boot
@PatchModule(classes = IndustrialForegoingModule.PROXY)
public final class IndustrialForegoingModule extends CompatibilityTransformer {

    static final String PROXY = "com/buuz135/industrial/proxy/client/ClientProxy";
    static final String RENDER = "com/buuz135/industrial/proxy/client/render/ContributorsCatEarsRender";

    private static final String OWNER = PROXY;
    private static final String BAKED = "net/minecraft/client/renderer/block/model/IBakedModel";
    private static final String MODEL = "net/minecraftforge/client/model/IModel";
    private static final String EXCEPTION = "java/lang/Exception";
    private static final String EARS_TYPE = Descriptor.method(BAKED);
    private static final String EARS = "cleanroom$ears";
    private static final String EARS_BAKED = "ears_baked";
    private static final String EARS_MODEL = "ears_model";

    public IndustrialForegoingModule() {
        super("cleanroom:industrialforegoing", PROXY, RENDER);
    }

    /**
     * Lifts {@code init}'s instructions from reading {@code ears_model} to writing {@code ears_baked} into
     * {@code cleanroom$ears}, which runs them once.
     */
    @Override
    public void transform(ClassTarget target, ClassEditor editor) {
        if (PROXY.equals(target.name())) {
            CodeCapture bake = new CodeCapture();
            editor.method("init", Descriptor.VOID_METHOD)
                    .between(InstructionMatch.staticFieldRead(OWNER, EARS_MODEL, MODEL),
                            InstructionMatch.staticFieldWrite(OWNER, EARS_BAKED, BAKED))
                    .liftTo(bake, true);
            editor.addMethodIfCaptured(bake, EARS, EARS_TYPE, Access.PUBLIC | Access.STATIC | Access.SYNTHETIC,
                    code -> {
                        LabelRef done = code.newLabel();
                        code.getStatic(OWNER, EARS_BAKED, BAKED)
                                .ifNonNull(done)
                                .getStatic(OWNER, EARS_MODEL, MODEL)
                                .ifNull(done)
                                .tryCatch(EXCEPTION, attempt -> attempt.emitCapture(bake),
                                        caught -> caught.invokeVirtual(EXCEPTION, "printStackTrace",
                                                Descriptor.VOID_METHOD)
                                                .pushNull()
                                                .putStatic(OWNER, EARS_MODEL, MODEL))
                                .bind(done)
                                .getStatic(OWNER, EARS_BAKED, BAKED)
                                .areturn();
                    });
            return;
        }
        editor.allMethods()
                .on(InstructionMatch.staticFieldRead(OWNER, EARS_BAKED, BAKED))
                .replaceWith(code -> code.invokeStatic(OWNER, EARS, EARS_TYPE));
    }

}
