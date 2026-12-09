/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.compatibility;

import com.google.common.collect.ImmutableList;
import com.google.gson.Gson;
import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.StringUtils;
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
import org.openjdk.jmh.annotations.Warmup;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import net.minecraft.block.Block;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import java.util.zip.ZipFile;

/**
 * Per-class cost of {@link JavaCompatibilityModule} over Java 8 library classes by default.
 * Each invocation handles one class and the benchmarks cycle through the corpus.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
@Fork(1)
public class CompatibilityBenchmark {

    private static final String[] FIXES = {
            "reflectFields", "classLoaderUrls", "scriptEngine", "malformedUuid", "jakarta", "sunReflection", "oshi",
            "codeSourceUri", "computeIfAbsent", "futuresAddCallback", "toArrayCast", "awt", "nashorn",
            "unsafeClassInit", "fieldModifiers", "threadStop"
    };

    /**
     * Pass a directory of mod jars, or use {@code main} for the compiled project classes.
     */
    @Param("java8") public String corpus;

    private byte[][] classes;
    private byte[][] hits;
    private int next;

    @Setup
    public void load() throws IOException, URISyntaxException {
        List<byte[]> all = new ArrayList<>();
        if (corpus.equals("main")) {
            Path root = Path.of(Block.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            try (Stream<Path> files = Files.walk(root)) {
                for (Path file : (Iterable<Path>) files.filter(f -> f.toString().endsWith(".class"))
                        .sorted()::iterator) {
                    all.add(Files.readAllBytes(file));
                }
            }
        } else {
            List<Path> jars = new ArrayList<>();
            if (corpus.equals("java8")) {
                for (Class<?> library : List.of(ImmutableList.class, Gson.class, IOUtils.class, StringUtils.class)) {
                    jars.add(Path.of(library.getProtectionDomain().getCodeSource().getLocation().toURI()));
                }
            } else {
                try (Stream<Path> files = Files.list(Path.of(corpus))) {
                    files.filter(path -> path.toString().endsWith(".jar")).sorted().forEach(jars::add);
                }
            }
            for (Path jar : jars) {
                try (ZipFile zip = new ZipFile(jar.toFile())) {
                    for (var entry : zip.stream().filter(e -> e.getName().endsWith(".class")).toList()) {
                        try (var in = zip.getInputStream(entry)) {
                            byte[] bytes = in.readAllBytes();
                            if (!corpus.equals("java8") || Byte.toUnsignedInt(bytes[7]) == ClassFile.JAVA_8_VERSION) {
                                all.add(bytes);
                            }
                        }
                    }
                }
            }
        }
        if (all.isEmpty()) {
            throw new IllegalArgumentException("No classes in corpus " + corpus);
        }

        int[] perFix = new int[FIXES.length];
        List<byte[]> scanned = new ArrayList<>();
        long bytes = 0;
        int java8 = 0;
        int rewritten = 0;
        for (byte[] b : all) {
            bytes += b.length;
            if (Byte.toUnsignedInt(b[7]) <= ClassFile.JAVA_8_VERSION) {
                java8++;
            }
            int fixes = JavaCompatibilityModule.scan(b);
            if (fixes != 0) {
                for (int i = 0; i < perFix.length; i++) {
                    perFix[i] += fixes >>> i & 1;
                }
                scanned.add(b);
                if (JavaCompatibilityModule.transform("benchmark", b) != b) {
                    rewritten++;
                }
            }
        }
        this.classes = all.toArray(new byte[0][]);
        this.hits = scanned.toArray(new byte[0][]);
        System.out.printf(
                "%d classes, %d at Java 8 or older, %d bytes on average, %d pass the prefilter, %d rewritten%n",
                all.size(), java8, bytes / all.size(), scanned.size(), rewritten);
        for (int i = 0; i < perFix.length; i++) {
            System.out.printf("  %s candidates: %d%n", FIXES[i], perFix[i]);
        }
    }

    @Benchmark
    public int prefilter() {
        return JavaCompatibilityModule.scan(next(this.classes));
    }

    @Benchmark
    public byte[] transform() {
        return JavaCompatibilityModule.transform("benchmark", next(this.classes));
    }

    @Benchmark
    public byte[] transformPrefilterHit() {
        return JavaCompatibilityModule.transform("benchmark", next(this.hits));
    }

    /**
     * Visits and writes every class through ASM without applying compatibility fixes.
     */
    @Benchmark
    public byte[] asmRewrite() {
        ClassReader reader = new ClassReader(next(this.classes));
        ClassWriter writer = new ClassWriter(reader, 0);
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {

                    @Override
                    public MethodVisitor visitMethod(int access, String name, String descriptor, String signature,
                            String[] exceptions) {
                        return new MethodVisitor(Opcodes.ASM9, super.visitMethod(access, name, descriptor, signature,
                                        exceptions)) { };
                    }

                },
                0);
        return writer.toByteArray();
    }

    private byte[] next(byte[][] from) {
        if (this.next >= from.length) {
            this.next = 0;
        }
        return from[this.next++];
    }

}
