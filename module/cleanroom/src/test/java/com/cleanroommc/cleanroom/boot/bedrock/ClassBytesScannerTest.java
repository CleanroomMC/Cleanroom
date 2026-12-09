/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.bedrock;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Map;

import static com.cleanroommc.test.TestZips.bytes;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class ClassBytesScannerTest {

    @Test
    void recordsTheMembersTheJdkReads() throws IOException {
        byte[] bytes = bytes(CodeIndex.class);
        ClassModel model = ClassFile.of().parse(bytes);

        ClassInfo info = CodeIndexes.info(bytes);

        assertThat(info.fields())
                .extracting(ClassInfo.Member::name, ClassInfo.Member::descriptor)
                .containsExactlyElementsOf(model.fields()
                                .stream()
                                .map(f -> tuple(f.fieldName().stringValue(), f.fieldType().stringValue()))
                                .toList());
        assertThat(info.methods())
                .extracting(ClassInfo.Member::name, ClassInfo.Member::descriptor)
                .containsExactlyElementsOf(model.methods()
                                .stream()
                                .map(m -> tuple(m.methodName().stringValue(), m.methodType().stringValue()))
                                .toList());
    }

    /**
     * The index leaves such a class out, or keeps only its header. Any other exception would end the scan.
     */
    @Test
    void neverRecordsMembersOfATruncatedClass() throws IOException {
        byte[] bytes = bytes(CodeIndex.class);
        for (int length = 0; length < bytes.length; length++) {
            ClassInfo info;
            try {
                info = CodeIndex.of(EnumSet.allOf(IndexPart.class), Map.of("Fixture", Arrays.copyOf(bytes, length)))
                        .info("Fixture");
            } catch (IllegalArgumentException unreadable) {
                continue;
            }
            assertThat(info).isNotNull();
            assertThat(info.methods()).isEmpty();
        }
    }

}
