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

import com.cleanroommc.cleanroom.boot.bedrock.ClassInfo;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.net.URI;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class ShapesTest {

    /**
     * The JDK's {@code java.base} holds nests, inner, local and anonymous classes, records and interfaces.
     */
    @Test
    void skeletonsReadAsTheParsedShape() throws IOException {
        Path base = FileSystems.getFileSystem(URI.create("jrt:/")).getPath("/modules/java.base/java");
        try (Stream<Path> files = Files.walk(base)) {
            for (Path file : (Iterable<Path>) files.filter(path -> path.toString().endsWith(".class"))::iterator) {
                byte[] bytes = Files.readAllBytes(file);
                assertThat(Shapes.read(Shapes.skeleton(bytes)))
                        .as(file.toString())
                        .isEqualTo(ClassInfo.shape(ClassFile.of().parse(bytes)));
            }
        }
    }

}
