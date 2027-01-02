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

import com.cleanroommc.cleanroom.boot.bedrock.Bedrock;
import com.cleanroommc.cleanroom.boot.scala.provider.ScalaProvider;
import com.cleanroommc.test.TestZips;
import com.cleanroommc.test.strata.BedrockTest;
import zone.rong.imaginebreaker.Index;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

import net.minecraftforge.fml.common.asm.transformers.deobf.FMLDeobfuscatingRemapper;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

public class FieldRenameTest {

    private static final String MAPPINGS = "net.minecraftforge.gradle.GradleStart.srg.srg-mcp";

    @TempDir Path dir;

    /**
     * A mod's class and its obfuscated superclass both have a field "b", and code that uses the mod's field is renamed
     * before the class that declares it.
     */
    @Test
    void aModsFieldHidesAnObfuscatedOneBeforeItsClassIsRenamed() throws Throwable {
        ClassWriter button = new ClassWriter(0);
        button.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, "com/example/Button", null, "bir", null);
        button.visitField(Opcodes.ACC_PUBLIC, "b", "Lcom/example/Config;", null, null).visitEnd();
        button.visitEnd();
        Files.createDirectories(dir.resolve("mods"));
        Files.write(dir.resolve("mods/mod.jar"), TestZips.zip(Map.of("mod.json",
                        "{\"id\": \"example\", \"version\": \"1.2.0\"}".getBytes(StandardCharsets.UTF_8),
                        "com/example/Button.class", button.toByteArray())));
        Bedrock.scan(BedrockTest.launch(dir), List.of(), ScalaProvider::provide);

        Path mappings = Files.writeString(dir.resolve("mappings.tsrg"),
                "bir net/minecraft/client/gui/Gui\n\tb field_110325_k\n");
        // Not the shared instance, whose mappings other tests would then see
        FMLDeobfuscatingRemapper remapper = Index.get()
                .newInstance(Index.get().declaredConstructor(FMLDeobfuscatingRemapper.class));
        String before = System.setProperty(MAPPINGS, mappings.toString());
        try {
            remapper.setup(null, null, null, false);
        } finally {
            if (before == null) {
                System.clearProperty(MAPPINGS);
            } else {
                System.setProperty(MAPPINGS, before);
            }
        }

        assertThat(remapper.mapFieldName("com/example/Button", "b", "Lcom/example/Config;")).isEqualTo("b");
        assertThat(remapper.mapFieldName("com/example/Button", "b", "Lnf;")).isEqualTo("field_110325_k");
    }

}
