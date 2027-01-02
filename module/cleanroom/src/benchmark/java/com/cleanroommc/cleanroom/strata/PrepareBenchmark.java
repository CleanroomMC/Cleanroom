/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata;

import com.cleanroommc.cleanroom.strata.merge.Deposit;
import com.cleanroommc.cleanroom.strata.source.Stratum;
import com.cleanroommc.cleanroom.strata.source.StratumIndex;

import com.google.common.io.MoreFiles;
import com.google.common.io.RecursiveDeleteOption;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;

import net.minecraft.util.JsonUtils;
import net.minecraftforge.fml.relauncher.Side;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * One reload of a category over a folder of small files. Run with {@code -prof gc} for allocation, and watch the
 * peak heap at 100,000 files.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.SingleShotTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 3)
@Measurement(iterations = 8)
@Fork(value = 1, jvmArgsAppend = "-Xmx2g")
public class PrepareBenchmark {

    @Param({ "1000", "10000", "100000" }) public int files;

    private Path dir;
    private StratumIndex source;
    private Basin basin;
    private StrataPipeline pipeline;

    @Setup(Level.Trial)
    public void setup() throws IOException {
        dir = Files.createTempDirectory("strata-prepare");
        Path category = Files.createDirectories(dir.resolve("bench/ns/cat"));
        for (int i = 0; i < files; i++) {
            Files.writeString(category.resolve(i + ".json"), "{\"v\": \"" + i + "\"}", StandardCharsets.UTF_8);
        }
        source = StratumIndex.open(dir);
        basin = new Basin("bench", "bench", Side.SERVER, () -> () -> List.of(Stratum.mod("mod", Set.of("mod"), source,
                        false, Set.of())));
        Vein<?, List<Deposit<String>>> vein = Vein.server("cat", Decoder.json(json -> JsonUtils.getString(
                        json.getAsJsonObject(),
                        "v")))
                .merge(List::copyOf)
                .empty(List.<Deposit<String>>of())
                .basin(basin)
                .build();
        StrataRegistry registry = new StrataRegistry().open();
        registry.registerBasin(basin);
        registry.register("bench", vein);
        registry.freeze();
        pipeline = new StrataPipeline(registry, _ -> { });
    }

    @TearDown(Level.Trial)
    public void tearDown() throws IOException {
        source.close();
        MoreFiles.deleteRecursively(dir, RecursiveDeleteOption.ALLOW_INSECURE);
    }

    @Benchmark
    public StrataPipeline.Generation reload() throws Exception {
        var reload = pipeline.reload(pipeline.registry().veins(), Runnable::run);
        pipeline.await(reload);
        return reload.get();
    }

}
