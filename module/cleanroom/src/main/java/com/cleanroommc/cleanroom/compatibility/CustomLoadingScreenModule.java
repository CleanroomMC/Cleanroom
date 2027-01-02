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
import com.cleanroommc.cleanroom.util.Mapping;

/**
 * Custom Loading Screen rewrites Forge's {@code SplashProgress} and draws from its thread, and Cleanroom's splash has
 * neither. {@link CustomLoadingScreenHooks} takes its place, and the mod only loads its config and draws frames.
 * <p>
 * Frames draw beside the client thread, so they may not touch {@code GlStateManager}'s cache, {@code TextureUtil}'s
 * buffer or the shared {@code Tessellator}.
 */
@Boot
@PatchModule(classes = CustomLoadingScreenModule.TRANSFORMER)
public final class CustomLoadingScreenModule extends CompatibilityTransformer {

    static final String TRANSFORMER = "alexiil/mc/mod/load/coremod/ClsTransformer";
    private static final String MOD = "alexiil/mc/mod/load/CustomLoadingScreen";
    private static final String RENDERER = "alexiil/mc/mod/load/render/MainSplashRenderer";
    private static final String LISTENER = "alexiil/mc/mod/load/ModLoadingListener";
    private static final String PROGRESS = "alexiil/mc/mod/load/progress/SingleProgressBarTracker";
    private static final String TEXTURES = "alexiil/mc/mod/load/render/TextureManagerCLS";
    private static final String TEXTURE_LOADER = "alexiil/mc/mod/load/render/TextureLoader";
    private static final String ANIMATOR = "alexiil/mc/mod/load/render/TextureAnimator";
    private static final String FONT = "alexiil/mc/mod/load/render/FontRendererSeparate";
    private static final String PANORAMA = "alexiil/mc/mod/load/baked/render/BakedPanoramaRender";
    private static final String VARIABLES = "alexiil/mc/mod/load/json/serial/VariableArrayDeserialiser";
    private static final String VARIABLE = "alexiil/mc/mod/load/json/JsonVariable";
    private static final String HOOKS = "com/cleanroommc/cleanroom/compatibility/CustomLoadingScreenHooks";
    private static final String TEXTURE_MANAGER = "net/minecraft/client/renderer/texture/TextureManager";
    private static final String TEXTURE_UTIL = "net/minecraft/client/renderer/texture/TextureUtil";
    private static final String LOCATION = "net/minecraft/util/ResourceLocation";

    public CustomLoadingScreenModule() {
        super("cleanroom:custom_loading_screen", TRANSFORMER, MOD, RENDERER, LISTENER, PROGRESS, TEXTURES, ANIMATOR,
                FONT, PANORAMA, VARIABLES);
    }

    @Override
    public void transform(ClassTarget target, ClassEditor editor) {
        switch (target.name()) {
            // Its edits to FontRenderer stay, which FontRendererSeparate needs
            case TRANSFORMER ->
                    editor.methodsNamed("transformSplashProgress", "transformMainSplashRenderer")
                            .replaceBody(code -> code.aload(0).areturn());
            case MOD ->
                    editor.methodsNamed("construct")
                            .replaceBody(code -> code.invokeStatic(HOOKS, "construct", Descriptor.VOID_METHOD)
                                    .returnVoid());
            case RENDERER -> {
                // Reads SplashProgress's lock and mutex
                editor.methodsNamed("get").returnNull();
                editor.methodsNamed("getTotalTime")
                        .replaceBody(code -> code.invokeStatic(HOOKS, "totalTime", "()J").lreturn());
            }
            // Sleeps 20 ms for every mod and stage
            // The call stays, because StellarCore redirects it
            case LISTENER ->
                    editor.methodsNamed("doProgress")
                            .on(InstructionMatch.longConstant(20))
                            .replaceWith(code -> code.pushLong(0));
            case PROGRESS -> editor.methodsNamed("getProgress").mapReturnValue(HOOKS, "progress", "(I)I");
            case TEXTURES ->
                    editor.methodsNamed(Mapping.name("deleteTexture", "func_147645_c"))
                            .guardEntry(code -> code.aload(0)
                                            .aload(1)
                                            .invokeStatic(HOOKS, "ownsTexture", Descriptor.booleanMethod(
                                                            TEXTURE_MANAGER, LOCATION)),
                                    Op.IFNE, code -> code.returnVoid());
            case ANIMATOR ->
                    editor.methodsNamed("uploadTextureImage")
                            .redirectCallToStatic(InstructionMatch.callNamed(TEXTURE_UTIL, Mapping.name(
                                                    "allocateTexture", "func_110991_a")),
                                    HOOKS, "allocateTexture", "(III)V");
            case FONT -> {
                // The mod frees only one of its fonts, so the hooks free the textures of all
                editor.methodsNamed("bindTexture")
                        .redirectCallToStatic(InstructionMatch.callNamed("glGenTextures"), HOOKS, "fontTexture", "()I");
                editor.methodsNamed("destroy").returnVoid();
                editor.methodsNamed("bindTexture")
                        .on(InstructionMatch.callNamed(TEXTURE_UTIL, Mapping.name("uploadTextureImage",
                                        "func_110987_a")))
                        .replaceWith(code -> code
                                .invokeStatic(ANIMATOR, "uploadTextureImage", "(ILjava/awt/image/BufferedImage;)V")
                                .pushInt(0));
                editor.methodsNamed("doDraw")
                        .redirectCallToStatic(InstructionMatch.callNamed(Mapping.name("getInstance", "func_178181_a")),
                                HOOKS, "tessellator", Descriptor.method("net/minecraft/client/renderer/Tessellator"));
            }
            case PANORAMA ->
                    editor.methodsNamed("drawPanorama")
                            .redirectCallToStatic(InstructionMatch.callNamed(TEXTURES, Mapping.name("bindTexture",
                                                    "func_110577_a")),
                                    TEXTURE_LOADER, "bindTexture", Descriptor.voidMethod(TEXTURE_MANAGER, LOCATION));
            // Gson takes only the array it asked for, and a config's constants ask for JsonConstant[]
            case VARIABLES -> editor.remap(types -> types.type(VARIABLE, VARIABLE + "$JsonConstant"));
            default -> { }
        }
    }

}
