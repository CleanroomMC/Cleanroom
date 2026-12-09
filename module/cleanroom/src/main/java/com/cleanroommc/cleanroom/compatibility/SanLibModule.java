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
import com.cleanroommc.cleanroom.boot.transform.CodeSlice;
import com.cleanroommc.cleanroom.boot.transform.InstructionMatch;
import com.cleanroommc.cleanroom.boot.transform.MemberView;
import com.cleanroommc.cleanroom.boot.util.Boot;

/**
 * SanLib's {@code GuiUtils.getTooltipWithoutShift} clears the shift keys in LWJGL 2's {@code Keyboard.keyDownBuffer}
 * around {@code ItemStack.getTooltip}, and LWJGLY has no such buffer. The method keeps only the tooltip call, as
 * RenderLib drops its own {@code keyDownBuffer} use on Cleanroom.
 */
@Boot
@PatchModule(classes = SanLibModule.TARGET)
public final class SanLibModule extends CompatibilityTransformer {

    static final String TARGET = "de/sanandrew/mods/sanlib/lib/client/util/GuiUtils";

    private static final InstructionMatch MINECRAFT_CALL = InstructionMatch.callOn("net/minecraft/client/Minecraft");
    private static final InstructionMatch ITEM_STACK_CALL = InstructionMatch.callOn("net/minecraft/item/ItemStack");

    public SanLibModule() {
        super("cleanroom:sanlib", TARGET);
    }

    @Override
    public void transform(ClassTarget target, ClassEditor editor) {
        for (MemberView.MethodView method : editor.view().methods()) {
            if (!method.name().equals("getTooltipWithoutShift")) {
                continue;
            }
            CodeSlice call = method.code().slice(MINECRAFT_CALL, ITEM_STACK_CALL);
            if (!call.isEmpty()) {
                editor.method(method.name(), method.descriptor())
                        .replaceBody(code -> code.aload(0).emitSlice(call).areturn());
            }
        }
    }

}
