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

import com.cleanroommc.cleanroom.compatibility.CompatibilityHooks;
import com.cleanroommc.cleanroom.compatibility.JavaCompatibilityModule;

import org.junit.jupiter.api.Test;

import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.Instruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;

public class RemovedApiRedirectTest {

    private static final ClassDesc HOOKS = ClassDesc.of("com.cleanroommc.cleanroom.compatibility.CompatibilityHooks");
    private static final ClassDesc THREAD = ClassDesc.of("java.lang.Thread");

    /**
     * The calls of a one-method class whose body {@code code} writes, after the transformer.
     */
    private static List<InvokeInstruction> calls(Consumer<CodeBuilder> code) {
        byte[] bytes = ClassFile.of().build(ClassDesc.of("mod.Caller"), clazz -> clazz.withMethodBody("call",
                        MethodTypeDesc.of(ConstantDescs.CD_void), ClassFile.ACC_STATIC,
                        body -> {
                            code.accept(body);
                            body.return_();
                        }));
        return ClassFile.of()
                .parse(JavaCompatibilityModule.transform("mod.Caller", bytes))
                .methods()
                .getFirst()
                .code()
                .orElseThrow()
                .elementStream()
                .filter(InvokeInstruction.class::isInstance)
                .map(InvokeInstruction.class::cast)
                .toList();
    }

    private static String describe(Instruction instruction) {
        InvokeInstruction invoke = (InvokeInstruction) instruction;
        return invoke.owner().asInternalName() + "." + invoke.name().stringValue()
                + invoke.typeSymbol().descriptorString();
    }

    @Test
    void modifiersLookupGoesThroughTheHook() {
        List<InvokeInstruction> calls = calls(code -> code.ldc(ClassDesc.of("java.lang.reflect.Field"))
                .ldc("modifiers")
                .invokevirtual(ConstantDescs.CD_Class, "getDeclaredField", MethodTypeDesc.of(
                                ClassDesc.of("java.lang.reflect.Field"), ConstantDescs.CD_String))
                .pop());
        assertThat(calls)
                .map(RemovedApiRedirectTest::describe)
                .containsExactly("com/cleanroommc/cleanroom/compatibility/CompatibilityHooks.getDeclaredField"
                                + "(Ljava/lang/Class;Ljava/lang/String;)Ljava/lang/reflect/Field;");
    }

    @Test
    void aSuperCallToComputeIfAbsentStaysOne() {
        ClassDesc map = ClassDesc.of("java.util.HashMap");
        MethodTypeDesc type = MethodTypeDesc.of(ConstantDescs.CD_Object, ConstantDescs.CD_Object,
                ClassDesc.of("java.util.function.Function"));
        assertThat(calls(code -> code.aconst_null()
                .aconst_null()
                .aconst_null()
                .invokespecial(map, "computeIfAbsent", type)
                .pop()))
                .map(RemovedApiRedirectTest::describe)
                .allMatch(call -> call.startsWith("java/util/HashMap."));
        assertThat(calls(code -> code.aconst_null()
                .aconst_null()
                .aconst_null()
                .invokevirtual(map, "computeIfAbsent", type)
                .pop()))
                .map(RemovedApiRedirectTest::describe)
                .noneMatch(call -> call.startsWith("java/util/"));
    }

    @Test
    void modifiersStandInTakesWrites() throws ReflectiveOperationException {
        Field target = String.class.getDeclaredField("value");
        Field modifiers = CompatibilityHooks.getDeclaredField(Field.class, "modifiers");
        modifiers.setInt(target, target.getModifiers() & ~Modifier.FINAL);
        assertThat(target.getModifiers() & Modifier.FINAL).isNotZero();
    }

    @Test
    void threadStopInterrupts() {
        List<InvokeInstruction> calls = calls(code -> code.invokestatic(THREAD, "currentThread",
                MethodTypeDesc.of(THREAD))
                .invokevirtual(THREAD, "stop", MethodTypeDesc.of(ConstantDescs.CD_void)));
        assertThat(calls.getLast().owner().asSymbol()).isEqualTo(HOOKS);
        assertThat(calls.getLast().name().stringValue()).isEqualTo("stop");
    }

}
