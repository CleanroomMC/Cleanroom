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

import java.lang.classfile.ClassFile;
import java.util.EnumSet;
import java.util.Map;

/**
 * Code index records of classes no test has to scan.
 */
public final class CodeIndexes {

    private CodeIndexes() { }

    /**
     * The class as a scan with the default parts records it.
     */
    public static ClassInfo info(byte[] bytes) {
        String name = ClassFile.of().parse(bytes).thisClass().asInternalName();
        return CodeIndex.of(EnumSet.of(IndexPart.MEMBERS, IndexPart.ANNOTATIONS, IndexPart.TYPE_ANNOTATIONS,
                        IndexPart.NEST, IndexPart.SIGNATURES),
                Map.of(name, bytes))
                .info(name);
    }

}
