/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.event.legacy;

import com.cleanroommc.cleanroom.boot.bedrock.ClassInfo;
import com.cleanroommc.cleanroom.boot.bedrock.SourceIndex;
import com.cleanroommc.cleanroom.boot.transform.Access;
import com.cleanroommc.cleanroom.boot.transform.ClassTarget;
import com.cleanroommc.cleanroom.boot.transform.ClassTransformer;
import com.cleanroommc.cleanroom.boot.transform.PoolFilter;
import com.cleanroommc.cleanroom.boot.util.Boot;

import org.jspecify.annotations.Nullable;

/**
 * A mod event annotated with {@code @Cancelable} or {@code @HasResult} under an ancestor that overrides the getter
 * gets its own getter returning true so the annotation wins over the override as it did on Forge.
 * <p>
 * Every other event keeps reading its properties from base {@code Event}.
 */
@Boot
public final class EventGetters {

    private static final String CANCELABLE = "Lnet/minecraftforge/fml/common/eventhandler/Cancelable;";
    private static final String HAS_RESULT = "Lnet/minecraftforge/fml/common/eventhandler/Event$HasResult;";
    private static final String EVENT = "net/minecraftforge/fml/common/eventhandler/Event";

    public static final ClassTransformer TRANSFORMER = ClassTransformer.named("cleanroom:event_getters")
            .beforeLast()
            .signature("1")
            .when(ClassTarget::isLegacyModClass)
            .requirePool(PoolFilter.containsAnyUtf8(CANCELABLE, HAS_RESULT))
            .edit((target, editor) -> {
                var view = editor.view();
                boolean cancelable = false;
                boolean hasResult = false;
                for (var annotation : view.annotations()) {
                    if (!annotation.visible()) {
                        continue;
                    }
                    switch (annotation.descriptor()) {
                        case CANCELABLE -> cancelable = true;
                        case HAS_RESULT -> hasResult = true;
                        default -> { }
                    }
                }
                if (cancelable
                        && !view.hasMethod("isCancelable", "()Z")
                        && overridden(target.index(), view.superName(), "isCancelable")) {
                    editor.preserveFrames()
                            .addMethodIfAbsent("isCancelable", "()Z", Access.PUBLIC,
                                    code -> code.pushBoolean(true).ireturn());
                }
                if (hasResult
                        && !view.hasMethod("hasResult", "()Z")
                        && overridden(target.index(), view.superName(), "hasResult")) {
                    editor.preserveFrames()
                            .addMethodIfAbsent("hasResult", "()Z", Access.PUBLIC,
                                    code -> code.pushBoolean(true).ireturn());
                }
            });

    private EventGetters() { }

    private static boolean overridden(SourceIndex index, @Nullable String superName, String getter) {
        for (String at = superName; at != null && !at.equals(EVENT);) {
            ClassInfo info = index.holdsShape(at) ? index.info(at) : null;
            if (info == null) {
                return true;
            }
            for (ClassInfo.Member method : info.methods()) {
                if (method.name().equals(getter)
                        && method.descriptor().equals("()Z")
                        && (method.access() & Access.STATIC) == 0) {
                    return true;
                }
            }
            at = info.header().superName();
        }
        return false;
    }

}
