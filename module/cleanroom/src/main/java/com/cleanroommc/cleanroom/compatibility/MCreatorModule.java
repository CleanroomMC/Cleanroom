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
import com.cleanroommc.cleanroom.boot.transform.ClassTransformer;
import com.cleanroommc.cleanroom.boot.transform.Descriptor;
import com.cleanroommc.cleanroom.boot.transform.InstructionMatch;
import com.cleanroommc.cleanroom.boot.transform.PoolFilter;
import com.cleanroommc.cleanroom.boot.util.Boot;

import static com.cleanroommc.cleanroom.compatibility.CompatibilityTransformer.MOD_HOOKS;

/**
 * MCreator mods register an {@code IFuelHandler} that asks each of their hundreds of elements for a burn time, and a
 * pack with dozens of them spends seconds on every item a furnace lookup lists. {@code getBurnTime} walks only the
 * elements that override {@code addFuel}, through {@link ModHooks#mcreatorFuels}.
 */
@Boot
@PatchModule(config = "mcreator")
public final class MCreatorModule implements ClassTransformer {

    private static final String FUELS = Descriptor.method("java/util/List", "java/util/List");
    private static final String GET_BURN_TIME_DESC = "(Lnet/minecraft/item/ItemStack;)I";
    private static final PoolFilter POOL_FILTER = PoolFilter.containsAllUtf8("getBurnTime", GET_BURN_TIME_DESC);

    @Override
    public String id() {
        return "cleanroom:mcreator";
    }

    @Override
    public String signature() {
        return "1";
    }

    @Override
    public boolean handles(ClassTarget target) {
        if (target.source() != null && target.source().cleanroomMod()) {
            return false;
        }
        String name = target.name();
        return !name.startsWith("net/minecraft/")
                && !name.startsWith("net/minecraftforge/")
                && name.startsWith("Elements", name.lastIndexOf('/') + 1);
    }

    @Override
    public PoolFilter poolFilter() {
        return POOL_FILTER;
    }

    @Override
    public void transform(ClassTarget target, ClassEditor editor) {
        if (!editor.view().hasMethod("getBurnTime", GET_BURN_TIME_DESC)) {
            return;
        }
        editor.method("getBurnTime", GET_BURN_TIME_DESC)
                .on(InstructionMatch.fieldRead(target.name(), "elements", "Ljava/util/List;"))
                .insertAfter(code -> code.invokeStatic(MOD_HOOKS, "mcreatorFuels", FUELS));
    }

}
