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

import com.cleanroommc.cleanroom.boot.args.LaunchContext;
import com.cleanroommc.cleanroom.boot.scala.provider.ScalaProvider;
import com.cleanroommc.cleanroom.util.CleanroomLog;

import com.google.common.io.MoreFiles;
import com.google.common.io.RecursiveDeleteOption;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.classfile.Annotation;
import java.lang.classfile.AnnotationElement;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * One cold {@link Bedrock#scan} per fresh JVM. A separate JVM generates the pack and seeds the persisted index.
 * Pass {@code -p pack=<instance dir>} to scan a real instance's {@code mods/}, otherwise a generated pack of
 * 88 jars and 21,000 classes stands in, the size of the surveyed pack. {@code index} is the code index's
 * {@code cleanroom.bedrock.index}, with {@code default} for its defaults.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.SingleShotTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 0)
@Measurement(iterations = 1)
@Fork(5)
public class BedrockBenchmark {

    @Param({ "" }) public String pack;
    @Param({ "1", "2", "4" }) public int threads;
    @Param({ "default", "all" }) public String index;
    /**
     * Whether the scan loads the index a previous launch persisted
     */
    @Param({ "false", "true" }) public boolean persisted;
    /**
     * Jar-in-Jar libraries each generated mod nests, from a shared set of keys at three versions
     */
    @Param({ "0", "4" }) public int nested;

    private Path gameDir;
    private boolean generated;

    public static void main(String[] args) throws IOException {
        Path gameDir = Path.of(args[0]);
        if (args.length > 1) {
            generate(gameDir, Integer.parseInt(args[1]));
        }
        if (Boolean.getBoolean("cleanroom.bedrock.cache")) {
            Bedrock.scan(LaunchContext.parse("--gameDir", gameDir.toString()), List.of(), ScalaProvider::provide);
            Bedrock.persisted().join();
        }
    }

    /**
     * A class with a few fields and methods. One class in ten is annotated.
     */
    private static byte[] type(String name, boolean annotated) {
        ClassDesc annotation = ClassDesc.of("com.example.Marker");
        return ClassFile.of().build(ClassDesc.ofInternalName(name), builder -> {
            builder.withInterfaceSymbols(ClassDesc.of("java.lang.Runnable"));
            if (annotated) {
                builder.with(RuntimeVisibleAnnotationsAttribute.of(Annotation.of(annotation, AnnotationElement.ofString(
                                "value", name))));
            }
            for (int field = 0; field < 4; field++) {
                builder.withField("field" + field, ConstantDescs.CD_int, ClassFile.ACC_PRIVATE);
            }
            for (int method = 0; method < 8; method++) {
                builder.withMethod("method" + method, MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_String),
                        ClassFile.ACC_PUBLIC, body -> body.withCode(CodeBuilder::return_));
            }
        });
    }

    /**
     * 40 classes, each version with its own bytes.
     */
    private static byte[] library(int key, String version) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream out = new ZipOutputStream(bytes)) {
            for (int cls = 0; cls < 40; cls++) {
                String name = "com/example/lib" + key + "/Class" + cls;
                out.putNextEntry(new ZipEntry(name + ".class"));
                out.write(type(name, false));
            }
            out.putNextEntry(new ZipEntry("version.txt"));
            out.write(version.getBytes());
        }
        return bytes.toByteArray();
    }

    private static void generate(Path gameDir, int nested) throws IOException {
        Path mods = Files.createDirectories(gameDir.resolve("mods"));
        Random random = new Random(1);
        byte[] bytes = new byte[2048];
        random.nextBytes(bytes);
        for (int jar = 0; jar < 88; jar++) {
            try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(mods.resolve("mod" + jar + ".jar")))) {
                out.putNextEntry(new ZipEntry("META-INF/MANIFEST.MF"));
                out.write("Manifest-Version: 1.0\n\n".getBytes());
                for (int lib = 0; lib < nested; lib++) {
                    int key = (jar + lib) % 16;
                    String version = (jar % 3 + 1) + ".0";
                    String path = "META-INF/jij/com.example/lib" + key + "-" + version + ".jar";
                    out.putNextEntry(new ZipEntry(path));
                    out.write(library(key, version));
                    out.putNextEntry(new ZipEntry(path + ".meta"));
                    out.write(("Manifest-Version: 1.0\nMaven-Artifact: com.example:lib" + key + ":" + version
                                    + "\nVersion-Range: [1.0,)\nRequired-By: com.example:mod" + jar
                                    + "\n\n").getBytes());
                }
                for (int cls = 0; cls < 240; cls++) {
                    String name = "com/example/mod" + jar + "/pkg" + cls % 12 + "/Class" + cls;
                    out.putNextEntry(new ZipEntry(name + ".class"));
                    out.write(type(name, cls % 10 == 0));
                }
                for (int res = 0; res < 260; res++) {
                    out.putNextEntry(new ZipEntry("assets/mod" + jar + "/textures/item" + res + ".png"));
                    out.write(bytes, 0, 512);
                }
            }
        }
    }

    @Setup
    public void setUp() throws IOException, InterruptedException {
        System.setProperty("cleanroom.threads", Integer.toString(threads));
        if (!index.equals("default")) {
            System.setProperty(IndexPart.PROPERTY, index);
        }

        // Starts logging before the scan, so its startup stays out of the score
        CleanroomLog.bedrock().isDebugEnabled();

        System.setProperty("cleanroom.bedrock.cache", Boolean.toString(persisted));

        generated = pack.isEmpty();
        gameDir = generated ? Files.createTempDirectory("bedrock-benchmark") : Path.of(pack);
        if (generated) {
            System.setProperty("cleanroom.cache.root.global", gameDir.resolve("global").toString());
        }
        if (generated || persisted) {
            ProcessBuilder prepare = new ProcessBuilder(ProcessHandle.current().info().command().orElse("java"), "-cp",
                    System.getProperty("java.class.path"));
            for (String key : List.of("cleanroom.threads", IndexPart.PROPERTY, "cleanroom.bedrock.cache",
                    "cleanroom.cache.root.global", "cleanroom.cache.root.instance")) {
                String value = System.getProperty(key);
                if (value != null) {
                    prepare.command().add("-D" + key + "=" + value);
                }
            }
            prepare.command().addAll(List.of(BedrockBenchmark.class.getName(), gameDir.toString()));
            if (generated) {
                prepare.command().add(Integer.toString(nested));
            }
            if (prepare.inheritIO().start().waitFor() != 0) {
                throw new IllegalStateException("Failed to prepare Bedrock benchmark in " + gameDir);
            }
        }
    }

    @TearDown
    public void tearDown() throws IOException {
        Bedrock.persisted().join();
        if (generated) {
            MoreFiles.deleteRecursively(gameDir, RecursiveDeleteOption.ALLOW_INSECURE);
        }
    }

    @Benchmark
    public SourceIndex scan() {
        return Bedrock.scan(LaunchContext.parse("--gameDir", gameDir.toString()), List.of(), ScalaProvider::provide);
    }

}
