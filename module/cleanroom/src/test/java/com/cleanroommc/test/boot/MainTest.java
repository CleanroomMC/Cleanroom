/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.test.boot;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Boots a fresh JVM through {@code Main} on the test classpath and the legacy launch into the game's main class,
 * which stops because no access token is given.
 */
public class MainTest {

    private static final String MAIN = "com.cleanroommc.cleanroom.boot.Main";
    private static final String SYSTEM_LOADER = "-Djava.system.class.loader=com.cleanroommc.cleanroom.bedrock.LibraryLoader";
    private static final String WARNING = "is not set. The game runs the same";

    @TempDir Path gameDir;

    @Test
    void bootsWithoutTheSystemClassLoaderArgument() throws IOException, InterruptedException {
        assertThat(launch(List.of(), MAIN)).contains(WARNING);
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void bootsThroughAWrapperThatAsksItsOwnOrTheSystemClassLoader(boolean system) throws IOException,
            InterruptedException {
        assertThat(launch(List.of(SYSTEM_LOADER, "-Dtest.wrapper.system=" + system),
                WrapperMain.class.getName())).doesNotContain(WARNING);
    }

    @Test
    void theSystemClassLoaderTakesAnAgent() throws IOException, InterruptedException {
        ClassDesc out = ClassDesc.of("java.io.PrintStream");
        byte[] agent = ClassFile.of()
                .build(ClassDesc.of("agent.Agent"), type -> type.withFlags(ClassFile.ACC_PUBLIC)
                                .withMethodBody("premain", MethodTypeDesc.of(ConstantDescs.CD_void,
                                                ConstantDescs.CD_String,
                                                ClassDesc.of("java.lang.instrument.Instrumentation")),
                                        ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, code -> code.getstatic(
                                                ClassDesc.of("java.lang.System"), "out",
                                                out)
                                                .ldc("agent premain ran")
                                                .invokevirtual(out, "println", MethodTypeDesc.of(ConstantDescs.CD_void,
                                                                ConstantDescs.CD_String))
                                                .return_()));
        Path jar = gameDir.resolve("agent.jar");
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().putValue("Premain-Class", "agent.Agent");
        try (OutputStream file = Files.newOutputStream(jar); JarOutputStream zip = new JarOutputStream(file,
                manifest)) {
            zip.putNextEntry(new ZipEntry("agent/Agent.class"));
            zip.write(agent);
        }

        assertThat(launch(List.of(SYSTEM_LOADER, "-javaagent:" + jar), MAIN))
                .contains("agent premain ran")
                .doesNotContain(WARNING);
    }

    /**
     * The client stops at its missing access token, which is past the whole boot.
     */
    private String launch(List<String> jvmArgs, String mainClass, String... args) throws IOException,
            InterruptedException {
        Path log = gameDir.resolve("child.log");
        List<String> command = new ArrayList<>();
        command.add(ProcessHandle.current().info().command().orElse("java"));
        command.addAll(jvmArgs);
        command.addAll(List.of("-cp", System.getProperty("java.class.path"), mainClass, "--gameDir",
                gameDir.toString()));
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        boolean exited = process.waitFor(60, TimeUnit.SECONDS);
        process.destroyForcibly().waitFor();
        String output = new String(Files.readAllBytes(log), UTF_8);
        assertThat(exited).as(output).isTrue();

        assertThat(output)
                .contains("Missing required option(s) [accessToken]")
                .contains("net.minecraft.client.main.Main.main")
                .doesNotContain("StatusLogger");
        assertThat(process.exitValue()).isNotZero();
        return output;
    }

}
