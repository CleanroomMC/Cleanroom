/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.bedrock.legacy;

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

import net.minecraftforge.fml.common.asm.transformers.deobf.FMLDeobfuscatingRemapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Per-class cost of {@link RenameStep#transform} skipping a class that names no obfuscated class or method, over a
 * directory of mod jars with the production class and method mappings. Field mappings need the game's class loader to
 * resolve, so they are left out, and so are the classes the step renames.
 * Each invocation handles one class and the benchmark cycles through the corpus.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
@Fork(1)
public class RenameStepBenchmark {

    /**
     * The production {@code deobf_data-1.12.2.tsrg}, as the universal jar holds it.
     */
    @Param("") public String mappings;
    /**
     * A directory of jars to read classes from, such as an instance's mods folder.
     */
    @Param("") public String corpus;

    private RenameStep step;
    private String[] names;
    private byte[][] classes;
    private int next;

    @Setup
    public void load() throws IOException {
        if (this.mappings.isEmpty() || this.corpus.isEmpty()) {
            throw new IllegalArgumentException("Pass -p mappings=<tsrg> -p corpus=<directory of jars>");
        }
        Path classesAndMethods = Files.createTempFile("mappings", ".tsrg");
        classesAndMethods.toFile().deleteOnExit();
        try (Stream<String> lines = Files.lines(Path.of(this.mappings))) {
            Files.write(classesAndMethods,
                    (Iterable<String>) lines.filter(line -> !line.startsWith("\t")
                            || line.strip().split(" ").length == 3)::iterator);
        }
        System.setProperty("net.minecraftforge.gradle.GradleStart.srg.srg-mcp", classesAndMethods.toString());
        FMLDeobfuscatingRemapper.INSTANCE.setup(null, null, null, false);
        this.step = new RenameStep(false, List.of());
        List<String> names = new ArrayList<>();
        List<byte[]> all = new ArrayList<>();
        try (Stream<Path> jars = Files.list(Path.of(this.corpus))) {
            for (Path jar : (Iterable<Path>) jars.filter(f -> f.toString().endsWith(".jar")).sorted()::iterator) {
                try (ZipFile zip = new ZipFile(jar.toFile())) {
                    for (ZipEntry entry : Collections.list(zip.entries())) {
                        String name = entry.getName();
                        if (name.endsWith(".class") && !name.endsWith("module-info.class")) {
                            names.add(name.substring(0, name.length() - ".class".length()));
                            all.add(zip.getInputStream(entry).readAllBytes());
                        }
                    }
                }
            }
        }
        List<String> keptNames = new ArrayList<>();
        List<byte[]> kept = new ArrayList<>();
        for (int i = 0; i < all.size(); i++) {
            boolean skipped;
            try {
                skipped = this.step.transform(names.get(i), all.get(i)) == all.get(i);
            } catch (RuntimeException e) {
                // A rename that reaches for the class loader this benchmark doesn't have
                skipped = false;
            }
            if (skipped) {
                keptNames.add(names.get(i));
                kept.add(all.get(i));
            }
        }
        this.names = keptNames.toArray(new String[0]);
        this.classes = kept.toArray(new byte[0][]);
        System.out.printf("%d classes, %d renamed and left out%n", all.size(), all.size() - kept.size());
    }

    @Benchmark
    public byte[] transform() {
        int i = this.next;
        this.next = i + 1 == this.classes.length ? 0 : i + 1;
        return this.step.transform(this.names[i], this.classes[i]);
    }

}
