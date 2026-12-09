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

import com.cleanroommc.cleanroom.boot.GameLoader;
import com.cleanroommc.cleanroom.boot.transform.ClassEditor;
import com.cleanroommc.cleanroom.boot.transform.ClassTarget;
import com.cleanroommc.cleanroom.boot.transform.Descriptor;
import com.cleanroommc.cleanroom.boot.util.Boot;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * These finalizers free GL objects, but the finalizer thread has no GL context and LWJGL 3 aborts the JVM on a GL call
 * there. Each hands its cleanup method to the client thread instead. Zero CORE's frees a display list inline with no
 * method to hand over, so it does nothing and the list leaks.
 */
@Boot
@PatchModule(classes = { FinalizerModule.ZERO_CORE, FinalizerModule.ARMOURERS_WORKSHOP, FinalizerModule.LITTLE_TILES })
public final class FinalizerModule extends CompatibilityTransformer implements PatchInstaller {

    static final String ZERO_CORE = "it/zerono/mods/zerocore/lib/client/render/DisplayList";
    static final String ARMOURERS_WORKSHOP = "moe/plushie/armourers_workshop/common/skin/data/SkinTexture";
    static final String LITTLE_TILES = "com/creativemd/littletiles/client/render/world/LittleRenderChunkSuppilier";
    private static final Map<String, String> CLEANUP = Map.of(ARMOURERS_WORKSHOP, "deleteTexture", LITTLE_TILES,
            "unloadRenderCache");
    private static final String ON_CLIENT_THREAD = Descriptor.method(Descriptor.VOID, Descriptor.OBJECT,
            Descriptor.CLASS, Descriptor.STRING);

    public FinalizerModule() {
        super("cleanroom:finalizers", Set.of());
    }

    public FinalizerModule(Set<String> targets) {
        super("cleanroom:finalizers", targets);
    }

    @Override
    public void install(GameLoader loader, Predicate<String> enabled) {
        Set<String> active = new HashSet<>();
        if (enabled.test("zeroCore")) {
            active.add(ZERO_CORE);
        }
        if (enabled.test("armourersWorkshop")) {
            active.add(ARMOURERS_WORKSHOP);
        }
        if (enabled.test("littleTiles")) {
            active.add(LITTLE_TILES);
        }
        if (active.stream().anyMatch(name -> loader.index().source(name) != null)) {
            loader.register(new FinalizerModule(active));
        }
    }

    @Override
    public void transform(ClassTarget target, ClassEditor editor) {
        String cleanup = CLEANUP.get(target.name());
        String self = target.name();
        if (cleanup == null) {
            editor.method("finalize", Descriptor.VOID_METHOD).returnVoid();
        } else {
            editor.method("finalize", Descriptor.VOID_METHOD)
                    .replaceBody(code -> code.aload(0)
                            .pushClass(self)
                            .pushConstant(cleanup)
                            .invokeStatic(CLIENT_HOOKS, "onClientThread", ON_CLIENT_THREAD)
                            .returnVoid());
        }
    }

}
