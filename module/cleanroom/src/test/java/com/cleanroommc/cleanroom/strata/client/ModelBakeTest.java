/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata.client;

import org.apache.commons.lang3.function.FailableFunction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import net.minecraft.client.renderer.block.model.IBakedModel;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.vertex.VertexFormat;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.client.model.IModel;
import net.minecraftforge.common.model.IModelState;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

import static com.cleanroommc.cleanroom.strata.StrataFixture.bake;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

class ModelBakeTest {

    private static final int MODELS = 5_000;

    private final Thread caller = Thread.currentThread();
    private final IModel[] models = new IModel[MODELS];
    private final int[] steps = new int[MODELS];

    private static int id(IModel model) {
        return ((Numbered) model).id();
    }

    private static Collection<IModel> children(IModel model) {
        return model instanceof Node node ? node.children : List.of();
    }

    private static boolean racy(IModel model) {
        return model instanceof Racy || children(model).stream().anyMatch(Racy.class::isInstance);
    }

    /**
     * A baked model that equals another one of the same id.
     */
    private static IBakedModel baked(IModel model) {
        Integer id = id(model);
        return (IBakedModel) Proxy.newProxyInstance(IBakedModel.class.getClassLoader(),
                new Class<?>[] { IBakedModel.class }, (_, method, args) -> switch (method.getName()) {
                    case "equals" -> ("baked " + id).equals(String.valueOf(args[0]));
                    case "hashCode" -> id;
                    default -> "baked " + id;
                });
    }

    private static AutoCloseable enter(AtomicInteger inside, AtomicInteger most) {
        most.accumulateAndGet(inside.incrementAndGet(), Math::max);
        LockSupport.parkNanos(10_000);
        return inside::decrementAndGet;
    }

    @BeforeEach
    void models() {
        Racy shared = new Racy(-1);
        for (int i = 0; i < MODELS; i++) {
            models[i] = switch (i % 50) {
                case 0 -> new Racy(i);
                // Reaches the racy model only through its children, as a blockstate variant would
                case 1 -> new Node(i, List.of(new Node(-i, List.of()), shared));
                default -> new Node(i, List.of());
            };
        }
    }

    @ParameterizedTest
    @ValueSource(ints = { 1, 8 })
    @Timeout(30)
    void eachModelBakesIntoItsPlaceAndOnlyItsOwnFailureShows(int threads) {
        ModelBake.Baked baked = bakes(ModelBake.Lane.LOCKED, model -> {
            if (id(model) % 7 == 3) {
                throw new IllegalStateException("bake " + id(model));
            }
            return baked(model);
        }, model -> {
            if (id(model) % 11 == 5 && threads > 1) {
                throw new IllegalStateException("children " + id(model));
            }
            return children(model);
        }).run(threads, this::step, () -> { });
        assertThat(steps).containsOnly(1);
        for (int i = 0; i < MODELS; i++) {
            if (i % 11 == 5 && threads > 1) {
                assertThat(baked.failures()[i]).hasMessage("children " + i);
            } else if (i % 7 == 3) {
                assertThat(baked.failures()[i]).hasMessage("bake " + i);
                assertThat(baked.models()[i]).isNull();
            } else {
                assertThat(baked.models()[i]).hasToString("baked " + i);
                assertThat(baked.failures()[i]).isNull();
            }
        }
    }

    @ParameterizedTest
    @ValueSource(ints = { 1, 8 })
    void anErrorReachesTheCaller(int threads) {
        assertThatExceptionOfType(NoClassDefFoundError.class).isThrownBy(() -> bake(threads,
                model -> {
                    if (id(model) == 4_321) {
                        throw new NoClassDefFoundError("missing");
                    }
                    return baked(model);
                },
                () -> false));
    }

    @RepeatedTest(5)
    void lockedModelsBakeOneAtATime() {
        AtomicInteger inside = new AtomicInteger();
        AtomicInteger most = new AtomicInteger();
        bake(8,
                model -> {
                    if (racy(model)) {
                        try (var _ = enter(inside, most)) {
                            return baked(model);
                        }
                    }
                    return baked(model);
                },
                () -> false);
        assertThat(most).hasValue(1);
    }

    @Test
    void clientModelsBakeOnTheCallingThread() {
        Set<Thread> threads = ConcurrentHashMap.newKeySet();
        bakes(ModelBake.Lane.CLIENT,
                model -> {
                    if (racy(model)) {
                        threads.add(Thread.currentThread());
                    }
                    return baked(model);
                },
                ModelBakeTest::children).run(8, _ -> { }, () -> { });
        assertThat(threads).containsExactly(caller);
    }

    @Test
    @Timeout(10)
    void childrenThatLoopStillBake() {
        List<IModel> loop = new ArrayList<>();
        Node a = new Node(1, loop);
        Node b = new Node(2, List.of(a));
        loop.add(b);
        assertThat(new ModelBake(new IModel[] { a, b }, ModelBakeTest::baked, ModelBakeTest::children)
                        .run(4, _ -> { }, () -> { })
                        .models())
                .extracting(Object::toString)
                .containsExactly("baked 1", "baked 2");
    }

    /**
     * Workers wait while the heap is nearly full, and the calling thread bakes on.
     */
    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    @Timeout(30)
    void workersBakeOnlyWhileTheHeapHasRoom(boolean frees) {
        AtomicInteger baked = new AtomicInteger();
        AtomicInteger elsewhere = new AtomicInteger();
        ModelBake.Baked all = bake(8,
                model -> {
                    baked.incrementAndGet();
                    if (Thread.currentThread() != caller) {
                        elsewhere.incrementAndGet();
                    }
                    if (frees) {
                        // Slow enough that waiting workers wake before the calling thread bakes everything
                        LockSupport.parkNanos(100_000);
                    }
                    return baked(model);
                },
                () -> !frees || baked.get() < MODELS / 10);
        assertThat(all.models()).doesNotContainNull();
        assertThat(elsewhere.get() > 0).isEqualTo(frees);
    }

    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    @Timeout(10)
    void aThrowingCallbackStopsWorkersThatWaitForTheHeap(boolean step) {
        Runnable fail = () -> {
            throw new IllegalStateException("callback");
        };
        // The pressure starts once each worker has claimed a batch, and never lifts
        AtomicInteger checks = new AtomicInteger();
        ModelBake bake = new ModelBake(models,
                model -> {
                    // Workers bake slowly, so the caller runs out of batches and idles while they still hold some
                    if (Thread.currentThread() != caller) {
                        LockSupport.parkNanos(1_000_000);
                    }
                    return baked(model);
                },
                ModelBakeTest::children);
        bake.pressured = () -> checks.incrementAndGet() > 3;
        assertThatIllegalStateException().isThrownBy(() -> bake.run(4,
                _ -> {
                    if (step) {
                        fail.run();
                    }
                },
                step ? () -> { } : fail)).withMessage("callback");
    }

    private ModelBake.Baked bake(int threads, FailableFunction<IModel, IBakedModel, Exception> baker,
            BooleanSupplier pressured) {
        ModelBake bake = bakes(ModelBake.Lane.LOCKED, baker, ModelBakeTest::children);
        bake.pressured = pressured;
        return bake.run(threads, this::step, () -> { });
    }

    private ModelBake bakes(ModelBake.Lane racy, FailableFunction<IModel, IBakedModel, Exception> baker,
            Function<IModel, Collection<IModel>> children) {
        ModelBake bake = new ModelBake(models, baker, children);
        bake.lanes = type -> type == Racy.class ? racy : ModelBake.Lane.FREE;
        return bake;
    }

    private void step(int i) {
        assertThat(Thread.currentThread()).isSameAs(caller);
        steps[i]++;
    }

    private interface Numbered extends IModel {

        int id();

        @Override
        default IBakedModel bake(IModelState state, VertexFormat format,
                Function<ResourceLocation, TextureAtlasSprite> sprites) {
            throw new UnsupportedOperationException();
        }

    }

    private record Node(int id, List<IModel> children) implements Numbered { }

    private record Racy(int id) implements Numbered { }

}
