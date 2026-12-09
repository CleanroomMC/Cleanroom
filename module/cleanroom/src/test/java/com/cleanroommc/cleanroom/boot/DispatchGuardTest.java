/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot;

import org.junit.jupiter.api.Test;

import net.minecraftforge.fml.common.eventhandler.ASMEventHandler;
import net.minecraftforge.fml.common.eventhandler.Event;
import net.minecraftforge.fml.common.eventhandler.EventBus;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;

import static com.cleanroommc.test.TestZips.bytes;
import static org.assertj.core.api.Assertions.assertThat;

class DispatchGuardTest {

    @Test
    void detectsUnmarkedInjectionsAndAllowsAccessors() throws IOException {
        var file = ClassFile.of(ClassFile.ConstantPoolSharingOption.NEW_POOL);
        for (var type : new Class<?>[] {
                Event.class, EventBus.class, ASMEventHandler.class, ASMEventHandler.Handler.class
        }) {
            byte[] original = bytes(type);
            var model = file.parse(original);
            byte[] accessor = file.transformClass(model, ClassTransform.endHandler(builder -> builder.withMethodBody(
                            "mod$getId", MethodTypeDesc.of(ConstantDescs.CD_int), ClassFile.ACC_PUBLIC,
                            code -> code.iconst_0().ireturn())));
            assertThat(GameLoader.dispatchEdited(original, accessor)).as(type.getName()).isFalse();

            String target = type == Event.class ? "getListenerList" : type == EventBus.class ? "post" : "invoke";
            byte[] injected = file.transformClass(model, ClassTransform.transformingMethodBodies(
                            method -> method.methodName().equalsString(target), (code, element) -> {
                                if (element instanceof ReturnInstruction) {
                                    code.nop();
                                }
                                code.with(element);
                            }));
            assertThat(GameLoader.dispatchEdited(original, injected)).as(type.getName()).isTrue();
        }
    }

}
