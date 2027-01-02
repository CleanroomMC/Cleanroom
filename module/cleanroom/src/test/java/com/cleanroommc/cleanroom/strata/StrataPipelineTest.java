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

import com.cleanroommc.cleanroom.event.EventSubscription;
import com.cleanroommc.cleanroom.event.Events;
import com.cleanroommc.cleanroom.strata.event.VeinChangedEvent;
import com.cleanroommc.cleanroom.strata.merge.Deposit;
import com.cleanroommc.cleanroom.strata.source.Stratum;
import com.cleanroommc.cleanroom.strata.source.StratumIndex;
import com.cleanroommc.cleanroom.strata.source.StratumProvider;
import com.cleanroommc.cleanroom.util.FileSchema;
import com.cleanroommc.cleanroom.util.Identifier;

import com.google.common.util.concurrent.Uninterruptibles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import net.minecraft.util.JsonUtils;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.common.crafting.CraftingHelper;
import net.minecraftforge.common.crafting.IConditionFactory;
import net.minecraftforge.fml.common.thread.SidedThreadGroups;
import net.minecraftforge.fml.relauncher.Side;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;

import static com.cleanroommc.cleanroom.strata.StrataFixture.VALUE;
import static com.cleanroommc.cleanroom.strata.StrataFixture.basin;
import static com.cleanroommc.cleanroom.strata.StrataFixture.block;
import static com.cleanroommc.cleanroom.strata.StrataFixture.folder;
import static com.cleanroommc.cleanroom.strata.StrataFixture.get;
import static com.cleanroommc.cleanroom.strata.StrataFixture.list;
import static com.cleanroommc.cleanroom.strata.StrataFixture.load;
import static com.cleanroommc.cleanroom.strata.StrataFixture.pipeline;
import static com.cleanroommc.cleanroom.strata.StrataFixture.submit;
import static com.cleanroommc.cleanroom.strata.StrataFixture.zip;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Timeout(30)
class StrataPipelineTest {

    @TempDir Path dir;

    private static Vein.Builder<String, Integer, Integer> counter(String name, Basin basin, AtomicInteger runs) {
        return Vein.server(name, VALUE).merge(_ -> runs.incrementAndGet()).empty(0).basin(basin);
    }

    private static <T> T fail(String message) {
        throw new IllegalStateException(message);
    }

    private static List<String> layers(Vein<?, List<Deposit<String>>> vein) {
        return vein.live(Side.SERVER)
                .stream()
                .map(deposit -> deposit.id().path() + "=" + deposit.value() + "@" + deposit.source().name())
                .toList();
    }

    @Test
    void layersApplyInOrderWithConditionsAndRemovals() throws Exception {
        Path low = zip(dir.resolve("low.zip"), Map.of("test/ns/cat/a.json", "{\"v\": \"low\"}", "test/ns/cat/off.json",
                        "{\"conditions\": [{\"type\": \"forge:false\"}], \"v\": \"off\"}"));
        Path high = pack("high", "test/ns/cat/a.json", "{'conditions': [], 'v': 'high'}", "test/ns/cat/b.json",
                "{'remove': true}", "test/ns/cat/c.json", "{'remove': true, 'v': 'kept'}", "test/ns/cat/d.json",
                "{'v': 'text after the document'}}");
        Basin basin = basin(high, low);
        Vein<?, List<Deposit<String>>> vein = list("cat", basin)
                .entries(out -> out.add("ns:a", "code").add("ns:off", "code"))
                .edits(out -> out.remove("ns:off"))
                .build();
        StrataPipeline.Generation generation = load(pipeline(vein), basin);

        assertThat(layers(vein)).containsExactly("a=code@test (code)", "off=code@test (code)", "a=low@low",
                "a=high@high", "b=null@high", "c=kept@high", "d=text after the document@high", "off=null@test (edits)");
        assertThat(generation.applied()).containsExactly(vein);
        assertThat(generation.malformed()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = { "{'v': 1", "{'conditions': [{'type': 'false'}], 'v': 'x'}" })
    void aMalformedFileLeavesTheLayerBelow(String content) throws Exception {
        Basin basin = basin(pack("high", "test/ns/cat/a.json", content), pack("low", "test/ns/cat/a.json",
                        "{'v': 'low'}"));
        Vein<?, List<Deposit<String>>> vein = list("cat", basin).build();
        assertThat(load(pipeline(vein), basin).malformed()).isEqualTo(1);
        assertThat(layers(vein)).containsExactly("a=low@low");
    }

    @Test
    void aFileOfANewerSchemaFailsTheReload() throws Exception {
        Path pack = pack("pack", "test/ns/cat/a.json", "{'schema': 1, 'v': 'old'}");
        Basin basin = basin(pack);
        Vein<?, List<Deposit<String>>> vein = Vein.server("cat", Decoder.json(FileSchema.FIRST,
                        json -> JsonUtils.getString(json.getAsJsonObject(), "v")))
                .merge(List::copyOf)
                .empty(List.<Deposit<String>>of())
                .basin(basin)
                .build();
        StrataPipeline pipeline = pipeline(vein);
        load(pipeline, basin);

        pack("pack", "test/ns/cat/a.json", "{'schema': 2, 'v': 'new'}");
        assertThatThrownBy(() -> load(pipeline, basin)).hasMessageContaining("a.json").hasMessageContaining("schema 2");
        assertThat(layers(vein)).containsExactly("a=old@pack");
    }

    @Test
    void legacyFilesRunForgesFactoriesOnTheGameThread() throws Exception {
        AtomicReference<Thread> parsed = new AtomicReference<>();
        CraftingHelper.register(new ResourceLocation("ns:on"), (IConditionFactory) (_, _) -> {
                    parsed.set(Thread.currentThread());
                    return () -> true;
                });
        Basin basin = basin(Side.SERVER, false, pack("legacy", "assets/ns/cat/unprefixed.json",
                        "{'conditions': [{'type': 'on'}], 'v': 'kept'}", "assets/ns/cat/off.json",
                        "{'conditions': [{'type': 'forge:false'}], 'v': 'off'}", "assets/ns/cat/unknown.json",
                        "{'conditions': [{'type': 'absent'}], 'v': 'x'}"));
        Vein<?, List<Deposit<String>>> vein = list("cat", basin).legacyAssets().build();
        StrataPipeline.Generation generation = get(block(pipeline(vein), basin));

        assertThat(layers(vein)).containsExactly("unprefixed=kept@legacy");
        assertThat(generation.malformed()).isEqualTo(1);
        assertThat(parsed.get()).isSameAs(Thread.currentThread());
    }

    @Test
    void entriesTakeWritesFromTheirCallbacksThreadAlone() throws Exception {
        Basin basin = basin();
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        Vein<?, List<Deposit<String>>> vein = list("cat", basin)
                .entries(out -> CompletableFuture.runAsync(() -> out.add("ns:a", "other")).exceptionally(e -> {
                    thrown.set(e.getCause());
                    return null;
                }).join())
                .build();
        load(pipeline(vein), basin);
        assertThat(thrown.get()).isInstanceOf(IllegalStateException.class).hasMessageContaining("callback's thread");
        assertThat(vein.live(Side.SERVER)).isEmpty();
    }

    @ParameterizedTest
    @EnumSource
    void aFailedCategoryKeepsItsStateAndSparesTheOthers(Stage stage) throws Exception {
        Basin basin = basin();
        AtomicBoolean broken = new AtomicBoolean();
        Function<Stage, Integer> at = here -> here == stage && broken.get() ? fail("broken") : 1;
        AtomicInteger runs = new AtomicInteger();
        Vein<?, Integer> base = Vein.server("base", VALUE)
                .merge(_ -> at.apply(Stage.MERGE) + runs.getAndIncrement())
                .<Integer>finish(value -> at.apply(Stage.FINISH) * value)
                .empty(0)
                .basin(basin)
                .entries(_ -> at.apply(Stage.ENTRIES))
                .onApply(Side.SERVER, _ -> at.apply(Stage.APPLY))
                .build();
        Vein<?, Integer> other = counter("other", basin, new AtomicInteger()).build();
        StrataPipeline pipeline = pipeline(base, other);
        load(pipeline, basin);
        broken.set(true);
        StrataPipeline.Generation generation = load(pipeline, basin);

        assertThat(generation.failed()).containsExactly(base);
        assertThat(generation.applied()).containsExactly(other);
        assertThat(base.live(Side.SERVER)).isEqualTo(1);
        assertThat(base.applied()).isEqualTo(1);
        assertThat(other.live(Side.SERVER)).isEqualTo(2);
    }

    @Test
    void onlyDependentsThatReadAMissingResultFailWithIt() throws Exception {
        Basin basin = basin();
        AtomicBoolean broken = new AtomicBoolean(true);
        Vein<?, Integer> base = Vein.server("base", VALUE)
                .merge(_ -> broken.get() ? fail("broken") : 9)
                .empty(0)
                .basin(basin)
                .build();
        Vein<?, Integer> reader = Vein.server("reader", VALUE)
                .merge(_ -> base.prepared() + 1)
                .empty(0)
                .basin(basin)
                .after(base)
                .build();
        Vein<?, Integer> ordered = Vein.server("ordered", VALUE)
                .merge(_ -> 1)
                .empty(0)
                .basin(basin)
                .after(base)
                .build();
        StrataPipeline pipeline = pipeline(base, reader, ordered);
        assertThat(load(pipeline, basin).applied()).containsExactly(ordered);
        assertThat(List.of(base, reader)).allSatisfy(vein -> assertThat(vein.applied()).isNull());

        broken.set(false);
        load(pipeline, basin);
        assertThat(reader.live(Side.SERVER)).isEqualTo(10);

        // With a result applied once, a dependent reads that one
        broken.set(true);
        assertThat(load(pipeline, basin).applied()).containsExactlyInAnyOrder(reader, ordered);
        assertThat(reader.live(Side.SERVER)).isEqualTo(10);
    }

    @Test
    void aReloadTakesItsDependentsAndDependenciesThatHoldNothing() throws Exception {
        Basin basin = basin();
        Basin far = new Basin("far", "far", Side.SERVER, () -> List::of);
        AtomicInteger bases = new AtomicInteger();
        Vein<?, Integer> base = counter("base", basin, bases).build();
        Vein<?, Integer> middle = counter("middle", basin, new AtomicInteger()).after(base).build();
        Vein<?, Integer> top = counter("top", far, new AtomicInteger()).after(middle).build();
        Vein<?, Integer> sibling = counter("sibling", basin, new AtomicInteger()).after(base).build();
        StrataPipeline pipeline = pipeline(top, sibling, middle, base);

        StrataPipeline.Generation first = get(pipeline.reload(List.of(middle), Runnable::run));
        assertThat(first.applied()).containsExactlyInAnyOrder(base, middle, top, sibling);
        assertThat(first.basins()).containsExactlyInAnyOrder(basin, far);
        StrataPipeline.Generation second = get(pipeline.reload(List.of(middle), Runnable::run));
        assertThat(second.applied()).containsExactlyInAnyOrder(middle, top);
        assertThat(second.attempted(base)).isFalse();
        assertThat(bases).hasValue(1);
    }

    @Test
    void reloadsDuringAReloadShareOneRerunThatReadsItsResults() throws Exception {
        Basin basin = basin();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Vein<?, Integer> base = Vein.server("base", VALUE).merge(_ -> {
            entered.countDown();
            Uninterruptibles.awaitUninterruptibly(release, 10, TimeUnit.SECONDS);
            return 5;
        }).empty(0).basin(basin).build();
        Vein<?, Integer> top = Vein.server("top", VALUE)
                .merge(_ -> base.prepared() + 1)
                .empty(0)
                .basin(basin)
                .after(base)
                .build();
        Vein<?, Integer> first = counter("first", basin, new AtomicInteger()).build();
        Vein<?, Integer> second = counter("second", basin, new AtomicInteger()).build();
        StrataPipeline pipeline = pipeline(base, top, first, second);
        // A continuation may queue another reload and wait for it on the reload's own thread
        CompletableFuture<StrataPipeline.Generation> running = pipeline.reload(List.of(base), Runnable::run);
        CompletableFuture<StrataPipeline.Generation> chained = running.thenApply(_ -> pipeline.reload(List.of(second),
                Runnable::run)
                .join());
        assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
        CompletableFuture<StrataPipeline.Generation> queued = pipeline.reload(List.of(top), Runnable::run);
        assertThat(pipeline.reload(List.of(first), Runnable::run)).isSameAs(queued);
        assertThat(pipeline.reload(List.of(), Runnable::run)).isCompletedWithValue(StrataPipeline.Generation.EMPTY);
        release.countDown();

        assertThat(get(queued).applied()).contains(top, first).doesNotContain(base);
        get(chained);
        assertThat(top.live(Side.SERVER)).isEqualTo(6);
        assertThat(second.live(Side.SERVER)).isEqualTo(1);
    }

    @Test
    void aBlockedGameThreadRunsWhatNeedsItAndNothingElse() throws Exception {
        StratumProvider files = basin(pack("pack", "test/ns/cat/a.json",
                "{'conditions': [{'type': 'ns:native'}, {'type': 'ns:forge'}], 'v': 'a'}")).provider();
        Map<String, Thread> threads = new ConcurrentHashMap<>();
        Basin basin = new Basin("test", "test", Side.SERVER, () -> {
            threads.put("capture", Thread.currentThread());
            Supplier<List<Stratum>> sources = files.capture();
            return () -> {
                threads.put("open", Thread.currentThread());
                return sources.get();
            };
        });
        Vein<?, List<Deposit<String>>> vein = list("cat", basin)
                .onApply(Side.SERVER, _ -> threads.put("apply", Thread.currentThread()))
                .build();
        StrataRegistry registry = new StrataRegistry().open();
        registry.registerBasin(basin);
        registry.register("test", vein);
        registry.conditions().register(Identifier.parse("ns:native"), (_, _) -> {
            threads.put("native", Thread.currentThread());
            return true;
        });
        registry.conditions().legacyBridge().registerForge(Identifier.parse("ns:forge"), (_, _) -> {
            threads.put("forge", Thread.currentThread());
            return () -> true;
        });
        registry.freeze();
        AtomicReference<Thread> posted = new AtomicReference<>();
        var done = block(new StrataPipeline(registry, _ -> posted.set(Thread.currentThread())), basin);

        assertThat(done).isCompleted();
        assertThat(vein.live(Side.SERVER)).hasSize(1);
        assertThat(threads).allSatisfy((name, thread) -> assertThat(thread == Thread.currentThread())
                .as(name)
                .isEqualTo(Set.of("capture", "forge", "apply").contains(name)));
        assertThat(threads).hasSize(5);
        assertThat(posted.get()).isSameAs(Thread.currentThread());
    }

    @Test
    void aBrokenProviderFailsTheReloadClosesTheRestAndFreesThePipeline() throws Exception {
        List<StratumIndex> opened = new ArrayList<>();
        Path zip = zip(dir.resolve("low.zip"), Map.of("test/ns/cat/a.json", "{}"));
        Basin low = basin(zip);
        Basin basin = new Basin("test", "test", Side.SERVER, () -> {
            Supplier<List<Stratum>> sources = low.provider().capture();
            return () -> {
                List<Stratum> strata = sources.get();
                opened.add(strata.getFirst().source());
                return strata;
            };
        });
        Basin broken = new Basin("broken", "broken", Side.SERVER, () -> () -> fail("broken"));
        Vein<?, ?> vein = list("cat", basin).build();
        StrataPipeline pipeline = pipeline(vein, list("cat", broken).before(vein).build());
        for (int run = 1; run <= 2; run++) {
            assertThat(block(pipeline, broken)).isCompletedExceptionally();
            assertThat(opened)
                    .hasSize(run)
                    .allSatisfy(source -> assertThatIllegalStateException().isThrownBy(() -> source.read("test/ns/cat/a.json")));
        }
    }

    @Test
    void stoppingDropsWhatNoServerWillApply() throws Exception {
        Basin basin = basin();
        AtomicInteger runs = new AtomicInteger();
        Vein<?, Integer> vein = counter("cat", basin, runs).build();
        StrataPipeline pipeline = pipeline(vein);
        load(pipeline, basin);

        LinkedBlockingQueue<Runnable> gameThread = new LinkedBlockingQueue<>();
        var stale = submit(pipeline, basin, gameThread::add);
        gameThread.poll(10, TimeUnit.SECONDS).run();
        assertThat(gameThread.poll(10, TimeUnit.SECONDS)).as("the apply").isNotNull();
        pipeline.stop();

        assertThatExceptionOfType(CancellationException.class).isThrownBy(() -> get(stale));
        assertThat(vein.live(Side.SERVER)).isZero();
        assertThatExceptionOfType(CancellationException.class).isThrownBy(() -> load(pipeline, basin));
        assertThat(runs).hasValue(2);
    }

    @Test
    void startupValuesStayLiveOutsideTheServer() throws Exception {
        Basin basin = basin();
        Vein<?, Integer> base = counter("base", basin, new AtomicInteger(1000)).build();
        Vein<?, Integer> top = Vein.server("top", VALUE)
                .merge(_ -> base.prepared() * 2)
                .empty(0)
                .basin(basin)
                .after(base)
                .build();
        StrataPipeline pipeline = pipeline(top, base);
        List<List<Integer>> changes = Collections.synchronizedList(new ArrayList<>());
        EventSubscription listener = Events.on(VeinChangedEvent.class).listen(event -> {
            if (event.vein() == base) {
                changes.add(List.of(event.stale(base, value -> value), event.live(base)));
            }
        });

        assertThat(pipeline.prepareNow(top)).isEqualTo(2002);
        assertThat(base.live()).isEqualTo(1001);
        assertThat(base.applied()).isNull();
        FutureTask<Integer> server = new FutureTask<>(() -> {
            get(block(pipeline, basin));
            return base.live();
        });
        new Thread(SidedThreadGroups.SERVER, server).start();
        assertThat(server.get(10, TimeUnit.SECONDS)).isEqualTo(1002);
        assertThat(base.live()).isEqualTo(1001);
        pipeline.stop();
        listener.close();
        assertThat(changes).containsExactly(List.of(0, 1001), List.of(1001, 1002), List.of(1002, 1001));
    }

    @Test
    void aCheckReportsProblemsAndChangesNothing() throws Exception {
        Basin basin = basin(pack("mod", "test/ns/good/a.json", "{'v': 'a'}", "test/ns/good/bad.json", "{'v': 1"));
        Basin far = new Basin("far", "far", Side.SERVER, () -> List::of);
        Vein<?, List<Deposit<String>>> good = list("good", basin).build();
        Vein<?, Integer> broken = Vein.server("broken", VALUE)
                .<Integer>merge(_ -> fail("broken merge"))
                .empty(0)
                .basin(basin)
                .build();
        Vein<?, Integer> hidden = Vein.server("hidden", VALUE)
                .merge(_ -> 1)
                .<Integer>finish(_ -> fail("ran"))
                .empty(0)
                .basin(basin)
                .build();
        Vein<?, Integer> reader = counter("reader", far, new AtomicInteger()).after(good).check((value, problems) -> {
            problems.add("read " + good.checked().size());
            // What a mod's class with a missing dependency throws
            throw new NoClassDefFoundError("missing/Dependency");
        }).build();
        Vein<?, Integer> unrelated = counter("unrelated", far, new AtomicInteger()).build();
        StrataPipeline pipeline = pipeline(good, broken, hidden, reader, unrelated);
        Map<Vein<?, ?>, StrataPipeline.CategoryCheck> checks = new HashMap<>();
        get(pipeline.check(Set.of(basin), Runnable::run))
                .categories()
                .forEach(check -> checks.put(check.vein(), check));

        assertThat(checks).containsOnlyKeys(good, broken, hidden, reader);
        assertThat(checks.get(good).files()).isEqualTo(2);
        assertThat(checks.get(good).problems()).singleElement().asString().contains("test/ns/good/bad.json", "'mod'");
        assertThat(checks.get(broken).baked()).isFalse();
        assertThat(checks.get(broken).problems()).singleElement().asString().contains("broken merge");
        assertThat(checks.get(hidden).finishChecked()).isFalse();
        assertThat(checks.get(reader).problems()).hasSize(2).first().asString().contains("read 1");
        assertThat(checks.get(reader).problems()).last().asString().contains("missing/Dependency");
        assertThat(good.live(Side.SERVER)).isEmpty();
        assertThat(pipeline.generation().basins()).isEmpty();
        assertThatIllegalStateException().isThrownBy(good::checked);
    }

    private Path pack(String name, String... files) throws IOException {
        Map<String, String> content = new LinkedHashMap<>();
        for (int i = 0; i < files.length; i += 2) {
            content.put(files[i], files[i + 1].replace('\'', '"'));
        }
        return folder(dir.resolve(name), content);
    }

    /**
     * Which stage of a category breaks on its second load.
     */
    enum Stage {

        ENTRIES,
        MERGE,
        FINISH,
        APPLY

    }

}
