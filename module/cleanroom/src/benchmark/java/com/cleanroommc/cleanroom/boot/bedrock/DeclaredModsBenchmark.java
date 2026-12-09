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

import java.io.IOException;
import java.lang.classfile.Annotation;
import java.lang.classfile.AnnotationElement;
import java.lang.classfile.ClassFile;
import java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute;
import java.lang.constant.ClassDesc;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Building the declared mod list at freeze, from a finished scan: descriptors, checks and the load order.
 * Pass {@code -p pack=<instance dir>} to use a real instance's {@code mods/}, otherwise 300 Forge mods with
 * {@code required-after}, {@code after} and {@code before} rules on each other stand in. It runs on one thread, so
 * the first iteration is what an old machine sees at launch.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.SingleShotTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 0)
@Measurement(iterations = 1)
@Fork(5)
public class DeclaredModsBenchmark {

    @Param({ "" }) public String pack;

    private Path gameDir;
    private boolean generated;
    private List<SourceScan> scans;

    private static byte[] mod(String id, String dependencies) {
        return ClassFile.of()
                .build(ClassDesc.ofInternalName("com/example/" + id + "/Mod"),
                        builder -> builder.with(RuntimeVisibleAnnotationsAttribute.of(Annotation.of(
                                ClassDesc.ofDescriptor("Lnet/minecraftforge/fml/common/Mod;"),
                                AnnotationElement.ofString("modid", id), AnnotationElement.ofString("name", id),
                                AnnotationElement.ofString("version", "1.0"), AnnotationElement.ofString("dependencies",
                                        dependencies)))));
    }

    @Setup
    public void setUp() throws IOException {
        System.setProperty("cleanroom.bedrock.cache", "false");
        CleanroomLog.bedrock().isDebugEnabled();
        if (pack.isEmpty()) {
            generated = true;
            gameDir = Files.createTempDirectory("declared-mods-benchmark");
            Path mods = Files.createDirectories(gameDir.resolve("mods"));
            Random random = new Random(1);
            for (int mod = 0; mod < 300; mod++) {
                StringBuilder rules = new StringBuilder();
                for (int rule = 0; mod > 0 && rule < 3; rule++) {
                    String target = "mod" + random.nextInt(mod);
                    rules.append(switch (rule) {
                        case 0 -> "required-after:" + target + "@[1.0,)";
                        case 1 -> "after:" + target;
                        default -> "before:mod" + (mod + 1 + random.nextInt(300 - mod));
                    }).append(';');
                }
                try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(mods.resolve("mod" + mod
                                + ".jar")))) {
                    out.putNextEntry(new ZipEntry("com/example/mod" + mod + "/Mod.class"));
                    out.write(mod("mod" + mod, rules.toString()));
                }
            }
        } else {
            gameDir = Path.of(pack);
        }
        scans = Bedrock.scan(LaunchContext.parse("--gameDir", gameDir.toString()), List.of(), ScalaProvider::provide)
                .sources();
    }

    @TearDown
    public void tearDown() throws IOException {
        if (generated) {
            MoreFiles.deleteRecursively(gameDir, RecursiveDeleteOption.ALLOW_INSECURE);
        }
    }

    @Benchmark
    public DeclaredMods declare() {
        return DeclaredMods.of(scans, gameDir, true, false, new ArrayList<>());
    }

}
