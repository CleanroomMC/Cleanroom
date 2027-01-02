/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.test.legacy;

import com.cleanroommc.cleanroom.compatibility.JavaCompatibilityModule;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.lang.classfile.ClassFile;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Mods written against the JDK's own Nashorn link to the bundled one.
 */
public class NashornRemapTest {

    private static byte[] user(ClassDesc type) {
        return ClassFile.of()
                .build(ClassDesc.of("mod.ScriptUser"), clazz -> clazz.withMethodBody("use", MethodTypeDesc.of(
                                        ConstantDescs.CD_void, type),
                                ClassFile.ACC_STATIC, code -> code.return_()));
    }

    private static String parameter(byte[] bytes) {
        MethodModel method = ClassFile.of().parse(bytes).methods().getFirst();
        return method.methodTypeSymbol().parameterList().getFirst().descriptorString();
    }

    @ParameterizedTest
    @CsvSource({
                    "jdk.nashorn.api.scripting.ScriptObjectMirror, org.openjdk.nashorn.api.scripting.ScriptObjectMirror",
                    "jdk.internal.dynalink.beans.StaticClass, jdk.dynalink.beans.StaticClass"
            })
    void namesMoveToTheBundledNashornAndJdkDynalink(String from, String to) {
        assertThat(parameter(JavaCompatibilityModule.transform("mod.ScriptUser",
                user(ClassDesc.of(from))))).isEqualTo(ClassDesc.of(to).descriptorString());
    }

    @Test
    void dottedNamesMoveToo() {
        byte[] bytes = ClassFile.of()
                .build(ClassDesc.of("mod.ScriptUser"), clazz -> clazz.withMethodBody("name",
                                MethodTypeDesc.of(ConstantDescs.CD_String), ClassFile.ACC_STATIC,
                                code -> code.ldc("jdk.internal.dynalink.beans.StaticClass").areturn()));
        MethodModel method = ClassFile.of()
                .parse(JavaCompatibilityModule.transform("mod.ScriptUser", bytes))
                .methods()
                .getFirst();
        assertThat(method.code()
                        .orElseThrow()
                        .elementStream()).anyMatch(e -> e instanceof ConstantInstruction.LoadConstantInstruction ldc
                && "jdk.dynalink.beans.StaticClass".equals(ldc.constantValue()));
    }

}
