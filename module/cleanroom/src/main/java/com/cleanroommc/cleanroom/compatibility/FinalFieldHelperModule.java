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
import com.cleanroommc.cleanroom.boot.transform.Descriptor;
import com.cleanroommc.cleanroom.boot.util.Boot;

import java.util.HashSet;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Zeitheron's mods share a {@code FinalFieldHelper} that writes final fields through {@code sun.reflect} accessors,
 * which are gone. Every write funnels through {@code setFinalField}, which now goes through
 * {@link CompatibilityHooks#set}.
 */
@Boot
@PatchModule(classes = {
                "com/zeitheron/hammercore/utils/FinalFieldHelper", "com/zeitheron/hammercore/utils/ReflectionUtil",
                "com/zeitheron/baublesb/BaubleShulkerBoxes$FinalFieldHelper",
                "tk/zeitheron/solarflux/SolarFlux$FinalFieldHelper", "org/zeith/darktheme/internal/FinalFieldHelper"
        })
public final class FinalFieldHelperModule extends CompatibilityTransformer implements PatchInstaller {

    public static final Set<String> HAMMER_LIB = Set.of("com/zeitheron/hammercore/utils/FinalFieldHelper",
            "com/zeitheron/hammercore/utils/ReflectionUtil");
    public static final Set<String> BAUBLE_SHULKER_BOXES = Set.of("com/zeitheron/baublesb/BaubleShulkerBoxes$FinalFieldHelper");
    public static final Set<String> SOLAR_FLUX = Set.of("tk/zeitheron/solarflux/SolarFlux$FinalFieldHelper");
    public static final Set<String> DARK_THEME = Set.of("org/zeith/darktheme/internal/FinalFieldHelper");
    private static final String FIELD = "java/lang/reflect/Field";
    private static final String SET_FINAL_FIELD = Descriptor.method(Descriptor.BOOLEAN, FIELD, Descriptor.OBJECT,
            Descriptor.OBJECT);
    private static final String SET = Descriptor.method(Descriptor.VOID, FIELD, Descriptor.OBJECT, Descriptor.OBJECT);

    public FinalFieldHelperModule() {
        this(Set.of());
    }

    public FinalFieldHelperModule(Set<String> targets) {
        super("cleanroom:final_field_helper", targets, editor -> editor.method("setFinalField", SET_FINAL_FIELD)
                        .replaceBody(code -> code.aload(0)
                                .aload(1)
                                .aload(2)
                                .invokeStatic(COMPATIBILITY_HOOKS, "set", SET)
                                .pushBoolean(true)
                                .ireturn()));
    }

    @Override
    public void install(GameLoader loader, Predicate<String> enabled) {
        Set<String> active = new HashSet<>();
        if (enabled.test("hammerLib")) {
            active.addAll(HAMMER_LIB);
        }
        if (enabled.test("baubleShulkerBoxes")) {
            active.addAll(BAUBLE_SHULKER_BOXES);
        }
        if (enabled.test("solarFlux")) {
            active.addAll(SOLAR_FLUX);
        }
        if (enabled.test("darkTheme")) {
            active.addAll(DARK_THEME);
        }
        if (active.stream().anyMatch(name -> loader.index().source(name) != null)) {
            loader.register(new FinalFieldHelperModule(active));
        }
    }

}
