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
import com.cleanroommc.cleanroom.boot.transform.CodeCursor;
import com.cleanroommc.cleanroom.boot.transform.CodeEmitter;
import com.cleanroommc.cleanroom.boot.transform.Descriptor;
import com.cleanroommc.cleanroom.boot.transform.InstructionMatch;
import com.cleanroommc.cleanroom.boot.transform.InstructionView;
import com.cleanroommc.cleanroom.boot.util.Boot;

import java.util.List;

/**
 * SuperMartijn642's Core Lib and Fusion name access transformers whose static init reads {@code AccessTransformer}'s
 * nested {@code Modifier}, which moved to {@code AccessRules}. Each reads the same {@code accesstransformer.cfg} its
 * jar's {@code FMLAT} names, and only renames its rules in a deobfuscated environment, so the coremods name no access
 * transformer.
 * <p>
 * Core Lib's {@code CommonUtils} reads each mod's event bus from {@code LoadController.eventChannels}, which is gone.
 * Its static init no longer looks the fields up, and {@code getEventBus} asks {@link ModHooks#modEventBus}.
 * <p>
 * Core Lib's {@code GameDataMixin} redirects and injects at the {@code EventBus.post} call in
 * {@code GameData.fireRegistryEvents}, which now calls {@code Events.post}. Both now target that call, and the redirect
 * handler takes and returns the event.
 * <p>
 * Fusion finds {@code ModelLoader}'s private {@code VanillaModelWrapper} as the ninth of its nested classes, whose
 * order the class file doesn't fix. The class comes from {@link ModClientHooks#vanillaModelWrapper} instead.
 */
@Boot
@PatchModule(classes = {
                "com/supermartijn642/core/coremod/CoreModPlugin", "com/supermartijn642/fusion/core/CoreMod",
                "com/supermartijn642/core/CommonUtils", "com/supermartijn642/core/mixin/GameDataMixin",
                "com/supermartijn642/fusion/model/FusionBlockModelData"
        },
        config = "superMartijn642")
public final class SuperMartijnModule extends CompatibilityTransformer {

    private static final String COMMON_UTILS = "com/supermartijn642/core/CommonUtils";
    private static final String GAME_DATA_MIXIN = "com/supermartijn642/core/mixin/GameDataMixin";
    private static final String FUSION_MODEL_DATA = "com/supermartijn642/fusion/model/FusionBlockModelData";
    public static final List<String> TARGETS = List.of("com/supermartijn642/core/coremod/CoreModPlugin",
            "com/supermartijn642/fusion/core/CoreMod", COMMON_UTILS, GAME_DATA_MIXIN, FUSION_MODEL_DATA);
    private static final String LEGACY_POST = "Lnet/minecraftforge/fml/common/eventhandler/EventBus;post(Lnet/minecraftforge/fml/common/eventhandler/Event;)Z";
    private static final String POST = "Lcom/cleanroommc/cleanroom/event/Events;post(Lcom/cleanroommc/cleanroom/event/Event;)"
            + "Lcom/cleanroommc/cleanroom/event/Event;";
    private static final String REDIRECT = "fireRegistryEventsRedirectPost";
    private static final String EVENT = "com/cleanroommc/cleanroom/event/Event";
    private static final String REGISTER = "net/minecraftforge/event/RegistryEvent$Register";
    private static final String MOD_EVENT_BUS = Descriptor.method("com/google/common/eventbus/EventBus",
            Descriptor.STRING);

    public SuperMartijnModule() {
        super("cleanroom:supermartijn642", TARGETS);
    }

    @Override
    public void transform(ClassTarget target, ClassEditor editor) {
        if (target.name().equals(GAME_DATA_MIXIN)) {
            String type = Descriptor.method(EVENT, EVENT);
            editor.allMethods().annotations(anns -> anns.replaceStringValue(LEGACY_POST, POST));
            editor.methodsNamed(REDIRECT)
                    .changeDescriptor(type)
                    .replaceBody(code -> code.aload(0)
                            .checkCast(REGISTER)
                            .putStatic(GAME_DATA_MIXIN, "registerEvent", REGISTER)
                            .aload(0)
                            .invokeStatic("com/cleanroommc/cleanroom/event/Events", "post", type)
                            .areturn());
            return;
        }
        if (target.name().equals(COMMON_UTILS)) {
            editor.staticInitializer().returnVoid();
            editor.methodsNamed("getEventBus")
                    .replaceBody(code -> code.aload(0).invokeStatic(MOD_HOOKS, "modEventBus", MOD_EVENT_BUS).areturn());
            return;
        }
        if (target.name().equals(FUSION_MODEL_DATA)) {
            // The lookup is getDeclaredClasses, the index and an array load
            editor.staticInitializer().code(() -> new CodeCursor() {

                private boolean indexing;

                @Override
                public void accept(InstructionView insn, CodeEmitter code) {
                    if (insn.isInvoke() && "getDeclaredClasses".equals(insn.memberName())) {
                        indexing = true;
                        code.pop()
                                .invokeStatic(CLIENT_HOOKS, "vanillaModelWrapper", Descriptor.method(Descriptor.CLASS));
                    } else if (!indexing) {
                        code.emitOriginal(insn);
                    } else if (insn.op().isArrayLoad()) {
                        indexing = false;
                    }
                }

            });
            return;
        }
        editor.methodsNamed("getAccessTransformerClass").on(InstructionMatch.anyLoadConstant()).replaceWithNull();
    }

}
