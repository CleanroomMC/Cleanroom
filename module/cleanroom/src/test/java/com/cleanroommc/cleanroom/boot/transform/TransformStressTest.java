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

import com.cleanroommc.cleanroom.boot.transform.internal.TransformEngine;

import org.junit.jupiter.api.Test;

import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

class TransformStressTest {

    @Test
    void concurrentTransformAndReentrantRecorderStayDeterministicWithoutStateBleed() throws Exception {
        ClassFile cf = ClassFile.of();
        byte[] sampleA = cf.build(ClassDesc.of("com.example.StressA"),
                cb -> cb
                        .withFlags(ClassFile.ACC_PUBLIC)
                        .withMethodBody("val", MethodTypeDesc.of(ConstantDescs.CD_int),
                                ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, code -> code.iconst_0().ireturn()));
        byte[] sampleB = cf.build(ClassDesc.of("com.example.StressB"),
                cb -> cb
                        .withFlags(ClassFile.ACC_PUBLIC)
                        .withMethodBody("val", MethodTypeDesc.of(ConstantDescs.CD_int),
                                ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, code -> code.iconst_0().ireturn()));

        ClassTransformer inner = ClassTransformer.named("stress:inner")
                .edit(editor -> editor.addField("innerField", Descriptor.INT, Access.PUBLIC));
        ClassTransformer outer = ClassTransformer.named("stress:outer").edit((_, editor) -> {
            byte[] nested = ClassTransformer.apply(inner, sampleB);
            assertThat(ClassView.of(nested).hasField("innerField")).isTrue();
            editor.methodsNamed("val").on(InstructionMatch.opcode(Op.ICONST_0)).replaceWithOp(Op.ICONST_1);
        });

        TransformEngine engine = new TransformEngine(cf, (_, _) -> "java/lang/Object", TransformEngine.Mode.AUTO);
        byte[] expected = engine.apply(outer, null, sampleA);
        assertThat(cf.verify(expected)).isEmpty();
        assertThat(ClassView.of(expected).hasField("innerField")).isFalse();

        for (int threads : new int[] { 8, 16 }) {
            try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
                List<Callable<Boolean>> tasks = new ArrayList<>(threads * 25);
                for (int i = 0; i < threads * 25; i++) {
                    tasks.add(() -> {
                        byte[] out = engine.apply(outer, null, sampleA);
                        return java.util.Arrays.equals(out, expected) && !ClassView.of(out).hasField("innerField");
                    });
                }
                for (Future<Boolean> f : pool.invokeAll(tasks)) {
                    assertThat(f.get()).isTrue();
                }
            }
        }
    }

}
