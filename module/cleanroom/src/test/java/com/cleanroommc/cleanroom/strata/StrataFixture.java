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
import com.cleanroommc.cleanroom.strata.source.Sample;
import com.cleanroommc.cleanroom.strata.source.Stratum;
import com.cleanroommc.cleanroom.strata.source.StratumIndex;
import com.cleanroommc.test.TestZips;
import zone.rong.imaginebreaker.Index;
import zone.rong.imaginebreaker.api.ImagineBreaker;

import org.jspecify.annotations.Nullable;

import net.minecraft.util.JsonUtils;
import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraftforge.fml.common.IFMLSidedHandler;
import net.minecraftforge.fml.relauncher.Side;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

/**
 * Builds packs, basins and pipelines, and reaches the package-private parts of Strata for tests in other packages.
 */
public final class StrataFixture {

    /**
     * Reads the string member {@code v}.
     */
    static final Decoder<String> VALUE = Decoder.json(json -> JsonUtils.getString(json.getAsJsonObject(), "v"));

    private StrataFixture() { }

    public static Path zip(Path path, Map<String, String> files) throws IOException {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        files.forEach((name, content) -> entries.put(name, content.getBytes(StandardCharsets.UTF_8)));
        return Files.write(path, TestZips.zip(entries));
    }

    public static Path folder(Path path, Map<String, String> files) throws IOException {
        for (Map.Entry<String, String> file : files.entrySet()) {
            Path target = path.resolve(file.getKey());
            Files.createDirectories(target.getParent());
            Files.writeString(target, file.getValue());
        }
        return path;
    }

    /**
     * What {@code vein} bakes from {@code deposits}, without applying it.
     */
    public static <E, R> R bake(Vein<E, R> vein, List<Deposit<E>> deposits) {
        return vein.finish(vein.prepare(deposits));
    }

    /**
     * Loads every category of {@code basin} on this thread as the game thread.
     */
    public static StrataPipeline.Generation load(StrataPipeline pipeline, Basin basin) throws Exception {
        CompletableFuture<StrataPipeline.Generation> done = submit(pipeline, basin, Runnable::run);
        pipeline.await(done);
        return get(done);
    }

    /**
     * Decodes one file as the pipeline does, outside a reload.
     */
    public static <E> Deposit<E> decode(Vein<E, ?> vein, Sample file) throws IOException, InterruptedException {
        return new StrataPipeline(new StrataRegistry(), _ -> { })
                .preparation(Runnable::run)
                .decode(vein.decoder(file.name()), file, file.read());
    }

    /**
     * Adds {@code vein} and everything it reads.
     */
    public static void withDependencies(Vein<?, ?> vein, Set<Vein<?, ?>> into) {
        if (into.add(vein)) {
            vein.spec.after.forEach(read -> withDependencies(read, into));
        }
    }

    /**
     * Makes {@code answer} stand in for Forge's client or server handler.
     *
     * @return the handler before it
     */
    public static @Nullable IFMLSidedHandler sidedHandler(InvocationHandler answer) {
        return sidedHandler((IFMLSidedHandler) Proxy.newProxyInstance(IFMLSidedHandler.class.getClassLoader(),
                        new Class<?>[] { IFMLSidedHandler.class }, answer));
    }

    public static @Nullable IFMLSidedHandler sidedHandler(@Nullable IFMLSidedHandler handler) {
        ImagineBreaker breaker = Index.get();
        Field delegate = breaker.declaredField(FMLCommonHandler.class, "sidedDelegate");
        IFMLSidedHandler before = (IFMLSidedHandler) breaker.get(FMLCommonHandler.instance(), delegate);
        breaker.set(FMLCommonHandler.instance(), delegate, handler);
        return before;
    }

    /**
     * Starts the recipes over, as a registry holding {@code installed} from files.
     */
    static void recipes(List<VanillaRecipes.Recipe> installed) {
        VanillaRecipes.state = new VanillaRecipes.State(Map.of(), Map.of(), List.copyOf(installed));
        VanillaRecipes.frozen = null;
    }

    static Basin basin(Path... mods) {
        return basin(Side.SERVER, true, mods);
    }

    /**
     * A basin over the {@code test} directory of {@code mods}, the first one on top.
     *
     * @param aware whether the mods use the new layout
     */
    static Basin basin(Side side, boolean aware, Path... mods) {
        return new Basin("test", "test", side,
                () -> () -> {
                    List<Stratum> strata = new ArrayList<>();
                    for (Path mod : List.of(mods).reversed()) {
                        String name = mod.getFileName().toString().replace(".zip", "");
                        try {
                            strata.add(Stratum.mod(name, Set.of(name), StratumIndex.open(mod), !aware, Set.of()));
                        } catch (IOException e) {
                            throw new UncheckedIOException(e);
                        }
                    }
                    return strata;
                });
    }

    /**
     * A category whose result is its deposits in layer order.
     */
    static Vein.Builder<String, List<Deposit<String>>, List<Deposit<String>>> list(String name, Basin basin) {
        return Vein.server(name, VALUE).basin(basin);
    }

    /**
     * A pipeline over a frozen registry of {@code veins} and the basins they use.
     */
    static StrataPipeline pipeline(Vein<?, ?>... veins) {
        StrataRegistry registry = new StrataRegistry().open();
        for (Vein<?, ?> vein : veins) {
            if (registry.basins().stream().noneMatch(vein.basin()::equals)) {
                registry.registerBasin(vein.basin());
            }
        }
        registry.register("test", veins);
        registry.freeze();
        return new StrataPipeline(registry, _ -> { });
    }

    static <T> T get(CompletableFuture<T> future) throws Exception {
        return future.get(10, TimeUnit.SECONDS);
    }

    static CompletableFuture<StrataPipeline.Generation> submit(StrataPipeline pipeline, Basin basin,
            Executor scheduler) {
        return pipeline.reload(pipeline.registry().veins().stream().filter(vein -> vein.basin() == basin).toList(),
                scheduler);
    }

    /**
     * Reloads {@code basin} while this thread blocks as the game thread, so only the wait itself runs its tasks.
     */
    static CompletableFuture<StrataPipeline.Generation> block(StrataPipeline pipeline, Basin basin) {
        CompletableFuture<StrataPipeline.Generation> done = submit(pipeline, basin, _ -> { });
        pipeline.await(done);
        return done;
    }

}
