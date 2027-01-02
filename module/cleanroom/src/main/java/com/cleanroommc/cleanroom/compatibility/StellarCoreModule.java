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
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.vectra.api.set.objs.ObjSet;
import zone.rong.imaginebreaker.Index;
import zone.rong.imaginebreaker.api.ImagineBreaker;

import net.minecraft.launchwrapper.Launch;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;

/**
 * Turns off StellarCore's options that overlap Strata's loading or break Cleanroom's threading, reporting each one
 * that was on. Its mixin
 * loaders and its mixins read the same config fields. The fields are cleared before the loaders pick configs, and again
 * in its pre-init, since FML syncs them back from the file once the mod is built.
 */
@Boot
@PatchModule(classes = StellarCoreModule.TARGET)
public final class StellarCoreModule extends CompatibilityTransformer {

    static final String TARGET = "github/kasuminova/stellarcore/mixin/StellarCoreEarlyMixinLoader";
    private static final String MOD = "github/kasuminova/stellarcore/StellarCore";
    private static final String CONFIG = "github.kasuminova.stellarcore.common.config.StellarCoreConfig";
    /**
     * Category of {@code StellarCoreConfig.PERFORMANCE} to the options turned off
     */
    private static final Map<String, List<String>> OVERLAPPING = Map.of("vanilla", List.of("parallelModelLoader",
                    "parallelTextureLoad", "stitcherCache", "resourceExistStateCache", "directoryResourcePackIndex"),
            // `oreDictionary` swaps Forge's concurrent maps for fastutil ones that recipe threads corrupt
            "forge",
            List.of("vanillaModelDiskCache", "oreDictionary"),
            // It writes into TextureMap from workers, which only StellarCore's concurrent TextureMap allowed
            "tConstruct",
            List.of("parallelMaterialTextureGen"));
    private static final ObjSet<String> reported = ObjSet.concurrent();
    private static final String HOOKS = "com/cleanroommc/cleanroom/compatibility/StellarCoreModule";
    private static final String INJECT_DATA = Descriptor.method(Descriptor.VOID, "java/util/Map");
    private static final String PRE_INIT = Descriptor.method(Descriptor.VOID,
            "net/minecraftforge/fml/common/event/FMLPreInitializationEvent");

    public StellarCoreModule() {
        super("cleanroom:stellarcore", TARGET, MOD);
    }

    public static void turnOff() throws ClassNotFoundException {
        ImagineBreaker breaker = Index.get();
        Class<?> config = Class.forName(CONFIG, true, Launch.classLoader);
        Object performance = breaker.get(null, breaker.declaredField(config, "PERFORMANCE"));
        for (Map.Entry<String, List<String>> category : OVERLAPPING.entrySet()) {
            Field categoryField = breaker.declaredField(performance.getClass(), category.getKey());
            if (categoryField == null) {
                continue;
            }
            Object options = breaker.get(performance, categoryField);
            for (String option : category.getValue()) {
                // Older StellarCore versions lack some options
                Field field = breaker.declaredField(options.getClass(), option);
                if (field != null && (boolean) breaker.get(options, field)) {
                    breaker.set(options, field, false);
                    if (reported.add(option)) {
                        CleanroomLog.compatibility()
                                .warn("StellarCore's {} conflicts with Cleanroom's loading, so Cleanroom turns it off",
                                        option);
                    }
                }
            }
        }
    }

    @Override
    public void transform(ClassTarget target, ClassEditor editor) {
        String name = TARGET.equals(target.name()) ? "injectData" : "preInit";
        String type = TARGET.equals(target.name()) ? INJECT_DATA : PRE_INIT;
        editor.method(name, type).atEntry(code -> code.invokeStatic(HOOKS, "turnOff", Descriptor.VOID_METHOD));
    }

}
