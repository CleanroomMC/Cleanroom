/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.transform;

import com.cleanroommc.cleanroom.boot.GameLoader;
import com.cleanroommc.cleanroom.boot.bedrock.Bedrock;
import com.cleanroommc.cleanroom.boot.bedrock.SourceIndex;
import com.cleanroommc.cleanroom.boot.crash.Crash;
import com.cleanroommc.cleanroom.boot.crash.CrashDigest;
import com.cleanroommc.cleanroom.boot.crash.Crashes;
import com.cleanroommc.cleanroom.boot.scala.provider.ScalaProvider;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan;
import com.cleanroommc.cleanroom.boot.transform.internal.TransformEngine;
import com.cleanroommc.cleanroom.boot.transform.internal.TransformHistory;
import com.cleanroommc.test.strata.BedrockTest;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.classfile.Annotation;
import java.lang.classfile.AnnotationElement;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class TransformApiEnhancementsTest {

    private static final ClassDesc SAMPLE = ClassDesc.of("sample.Target");
    private static final ClassDesc OLD_ANN = ClassDesc.of("sample.OldAnn");
    private static final ClassDesc NEW_ANN = ClassDesc.of("sample.NewAnn");
    private static final ClassDesc IFACE_A = ClassDesc.of("sample.IfaceA");

    @TempDir Path dir;

    private static byte[] sampleClass() {
        return ClassFile.of().build(SAMPLE, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC);
            cb.withInterfaceSymbols(IFACE_A);
            cb.withField("count", ConstantDescs.CD_int, ClassFile.ACC_PRIVATE);
            cb.withMethodBody(ConstantDescs.INIT_NAME, ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC,
                    code -> code.aload(0)
                            .invokespecial(ConstantDescs.CD_Object, ConstantDescs.INIT_NAME, ConstantDescs.MTD_void)
                            .return_());
            cb.withMethodBody("value", MethodTypeDesc.of(ConstantDescs.CD_int), ClassFile.ACC_PUBLIC,
                    code -> code.iconst_1().ireturn());
        });
    }

    private static byte[] annotatedClass() {
        return ClassFile.of().build(SAMPLE, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC);
            cb.with(RuntimeVisibleAnnotationsAttribute.of(Annotation.of(OLD_ANN, AnnotationElement.ofString("value",
                            "hello"))));
        });
    }

    private static List<ConstantDesc> constants(MethodModel method) {
        return method.code()
                .orElseThrow()
                .elementStream()
                .filter(ConstantInstruction.class::isInstance)
                .map(element -> ((ConstantInstruction) element).constantValue())
                .toList();
    }

    @AfterEach
    void cleanup() {
        TransformHistory.clear();
    }

    @Test
    void replaceAndPutEditFieldsInterfacesAnnotationsAndMethods() {
        byte[] input = sampleClass();
        ClassFile cf = ClassFile.of();
        TransformEngine asmEngine = new TransformEngine(cf, (_, _) -> "java/lang/Object", TransformEngine.Mode.ASM);

        CompiledPlan fieldAndIface = TransformPlan.build(e -> e
                .replaceInterface("sample/IfaceA", "sample/IfaceB")
                .replaceField("count", Descriptor.INT, Descriptor.LONG, Access.PUBLIC)
                .putField("added", Descriptor.STRING, Access.PUBLIC | Access.FINAL))
                .unwrap();
        byte[] out = asmEngine.apply(fieldAndIface, input);
        ClassModel model = cf.parse(out);
        assertThat(model.interfaces()).extracting(c -> c.asInternalName()).containsExactly("sample/IfaceB");
        assertThat(model.fields())
                .extracting(f -> f.fieldName().stringValue(), f -> f.fieldType().stringValue(),
                        f -> f.flags().flagsMask())
                .containsExactlyInAnyOrder(tuple("count", "J", Access.PUBLIC), tuple("added", "Ljava/lang/String;",
                                Access.PUBLIC | Access.FINAL));

        byte[] annInput = annotatedClass();
        CompiledPlan annReplace = TransformPlan.build(e -> e.annotations(a -> a.replace(OLD_ANN.descriptorString(),
                NEW_ANN.descriptorString())))
                .unwrap();
        byte[] annOut = asmEngine.apply(annReplace, annInput);
        var rva = cf.parse(annOut).findAttribute(Attributes.runtimeVisibleAnnotations()).orElseThrow();
        assertThat(rva.annotations()).hasSize(1);
        assertThat(rva.annotations().getFirst().className().stringValue()).isEqualTo(NEW_ANN.descriptorString());
        assertThat(rva.annotations().getFirst().elements().getFirst().value().toString()).contains("hello");

        CompiledPlan replaceAndPutMethod = TransformPlan.build(e -> e
                .replaceMethod("value", "()I", Access.PUBLIC, c -> c.pushInt(42).ireturn())
                .putMethod("extra", "()I", Access.PUBLIC, c -> c.pushInt(7).ireturn()))
                .unwrap();
        byte[] methodOut = asmEngine.apply(replaceAndPutMethod, input);
        assertThat(cf.verify(methodOut)).isEmpty();
        assertThat(cf.parse(methodOut).methods())
                .extracting(m -> m.methodName().stringValue(), m -> constants(m))
                .containsExactlyInAnyOrder(tuple("<init>", List.of()), tuple("value", List.of(42)), tuple("extra",
                                List.of(7)));
    }

    @Test
    void replayIdentifiesExactVerifierCulpritAndReportsInCrash() throws Exception {
        String target = "sample/Broken";
        byte[] valid = ClassFile.of()
                .build(ClassDesc.ofInternalName(target), cb -> cb
                                .withFlags(ClassFile.ACC_PUBLIC)
                                .withMethodBody(ConstantDescs.INIT_NAME, ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC,
                                        code -> code.aload(0)
                                                .invokespecial(ConstantDescs.CD_Object, ConstantDescs.INIT_NAME,
                                                        ConstantDescs.MTD_void)
                                                .return_())
                                .withMethodBody("get", MethodTypeDesc.of(ConstantDescs.CD_int), ClassFile.ACC_PUBLIC,
                                        code -> code.iconst_0().ireturn()));
        Path jar = dir.resolve("broken.jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar))) {
            out.putNextEntry(new JarEntry(target + ".class"));
            out.write(valid);
            out.closeEntry();
        }
        SourceIndex index = Bedrock.scan(BedrockTest.launch(dir), List.of(jar), ScalaProvider::provide);
        GameLoader loader = new GameLoader(index, dir, Set.of(), getClass().getClassLoader(),
                name -> !name.startsWith("sample/"));
        loader.register(ClassTransformer.named("test:good").targets(target).edit(e -> e.addFlags(Access.SYNTHETIC)));
        loader.register(ClassTransformer.named("test:bad")
                        .targets(target)
                        .after("test:good")
                        .edit(e -> e.method("get", "()I").replaceBody(c -> c.pushNull().ireturn())));

        VerifyError caught = null;
        try {
            Class<?> broken = Class.forName("sample.Broken", true, loader);
            broken.getDeclaredConstructor().newInstance();
        } catch (VerifyError e) {
            caught = e;
        }
        assertThat(caught).isInstanceOf(VerifyError.class);

        Crash crash = new Crash(caught, "Loading", null, true, false);
        CrashDigest digest = Crashes.digest(crash);
        assertThat(digest.headline()).contains("test:bad").contains("sample.Broken");

        TransformHistory.ClassRecord record = TransformHistory.get(target);
        assertThat(record).isNotNull();
        assertThat(record.steps()).extracting(TransformHistory.AppliedStep::id).contains("test:good", "test:bad");
        assertThat(record.failureReplay()).isNotNull();
        assertThat(record.failureReplay().culprit()).isNotNull();
        assertThat(record.failureReplay().culprit().id()).isEqualTo("test:bad");

        Throwable traceWithBroken = new RuntimeException("boom");
        traceWithBroken.setStackTrace(new StackTraceElement[] {
                        new StackTraceElement("sample.Broken", "get", "Broken.java", 1)
                });
        assertThat(Crashes.transformedInStackTrace(traceWithBroken))
                .contains("sample.Broken")
                .contains("test:good")
                .contains("test:bad")
                .contains("CULPRIT");
    }

}
