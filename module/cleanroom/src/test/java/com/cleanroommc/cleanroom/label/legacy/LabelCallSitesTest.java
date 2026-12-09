/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.label.legacy;

import com.cleanroommc.cleanroom.boot.GameLoader;
import com.cleanroommc.cleanroom.boot.bedrock.Bedrock;
import com.cleanroommc.cleanroom.boot.scala.provider.ScalaProvider;
import com.cleanroommc.cleanroom.boot.transform.ByteTransformer;
import com.cleanroommc.cleanroom.boot.transform.ClassTransformer;
import com.cleanroommc.cleanroom.compatibility.JavaCompatibilityModule;
import com.cleanroommc.cleanroom.event.legacy.EventGetters;
import com.cleanroommc.test.TestZips;
import com.cleanroommc.test.strata.BedrockTest;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.lang.classfile.Annotation;
import java.lang.classfile.ClassFile;
import java.lang.classfile.Instruction;
import java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

public class LabelCallSitesTest {

    private static final ClassDesc OREDICT = ClassDesc.of("net.minecraftforge.oredict.OreDictionary");
    private static final MethodTypeDesc BY_NAME = MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_String);

    private static byte[] calling(boolean constant, int major) {
        return ClassFile.of().build(ClassDesc.of("test.Calls"), cls -> cls.withVersion(major, 0)
                        .withSuperclass(ClassDesc.of("net.minecraftforge.client.event.RenderGameOverlayEvent$Post"))
                        .with(RuntimeVisibleAnnotationsAttribute.of(Annotation.of(
                                ClassDesc.of("net.minecraftforge.fml.common.eventhandler.Cancelable"))))
                        .withMethodBody("id", BY_NAME, ClassFile.ACC_STATIC, code -> {
                            if (constant) {
                                var present = code.newLabel();
                                code.aload(0)
                                        .ifnonnull(present)
                                        .iconst_m1()
                                        .ireturn()
                                        .labelBinding(present)
                                        .ldc("jdk.nashorn.example")
                                        .lineNumber(42)
                                        .invokestatic(OREDICT, "getOreID", BY_NAME)
                                        .pop()
                                        .ldc("jdk.nashorn.example")
                                        .invokestatic(OREDICT, "getOres", MethodTypeDesc.of(
                                                        ClassDesc.of("net.minecraft.util.NonNullList"),
                                                        ConstantDescs.CD_String))
                                        .pop()
                                        .ldc("ingotIron");
                            } else {
                                code.aload(0);
                            }
                            code.invokestatic(OREDICT, "getOreID", BY_NAME).ireturn();
                        }));
    }

    @Test
    void linkedOreNamesSurviveJavaCompatibilityRemapping(@TempDir Path dir) throws IOException {
        byte[] bytes = calling(true, ClassFile.JAVA_8_VERSION);
        Path jar = Files.write(dir.resolve("calls.jar"), TestZips.zip(Map.of("test/Calls.class", bytes)));
        var index = Bedrock.scan(BedrockTest.launch(dir), List.of(jar), ScalaProvider::provide);
        GameLoader loader = new GameLoader(index, dir, Set.of(), getClass().getClassLoader(), _ -> false);
        loader.register(JavaCompatibilityModule.STEP, ByteTransformer.Band.LAST, Integer.MAX_VALUE);
        loader.register(EventGetters.TRANSFORMER);
        loader.register(LabelCallSites.TRANSFORMER);

        byte[] output = loader.runTransformers("test.Calls", "test.Calls", bytes);
        assertThat(ClassFile.of().verify(output)).isEmpty();
        var model = ClassFile.of().parse(output);
        assertThat(model.methods())
                .extracting(method -> method.methodName().stringValue())
                .containsExactly("id", "isCancelable");
        var code = model.methods().getFirst().code().orElseThrow();
        assertThat(code.elementStream().filter(Instruction.class::isInstance).map(element -> switch (element) {
                    case ConstantInstruction.LoadConstantInstruction ldc -> "ldc " + ldc.constantValue();
                    case InvokeDynamicInstruction indy ->
                            "indy " + indy.bootstrapMethod().methodName() + " " + indy.bootstrapArgs();
                    default -> ((Instruction) element).opcode().name();
                })).containsExactly("ALOAD_0", "IFNONNULL", "ICONST_M1", "IRETURN", "ldc org.openjdk.nashorn.example",
                "INVOKESTATIC", "POP", "indy linkOres [jdk.nashorn.example]", "POP", "indy linkId [ingotIron]",
                "IRETURN");
    }

    @Test
    void aComputedNameKeepsTheCall() {
        byte[] bytes = calling(false, ClassFile.JAVA_8_VERSION);
        assertThat(ClassTransformer.apply(LabelCallSites.TRANSFORMER, bytes)).isSameAs(bytes);
    }

    @ParameterizedTest
    @ValueSource(ints = { ClassFile.JAVA_6_VERSION, ClassFile.JAVA_7_VERSION, ClassFile.JAVA_11_VERSION, 65 })
    void otherClassVersionsAreLeftAlone(int major) {
        byte[] bytes = calling(true, major);
        assertThat(ClassTransformer.apply(LabelCallSites.TRANSFORMER, bytes)).isSameAs(bytes);
    }

}
