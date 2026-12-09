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

import com.cleanroommc.cleanroom.mod.forge.ForgeLifecycle;
import zone.rong.imaginebreaker.Index;
import zone.rong.imaginebreaker.api.ImagineBreaker;

import com.google.common.util.concurrent.Uninterruptibles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ItemMeshDefinition;
import net.minecraft.client.renderer.block.model.ModelBakery;
import net.minecraft.client.renderer.block.model.ModelManager;
import net.minecraft.client.renderer.block.model.ModelResourceLocation;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.client.resources.SimpleReloadableResourceManager;
import net.minecraft.client.resources.data.MetadataSerializer;
import net.minecraft.init.Bootstrap;
import net.minecraft.init.Items;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.registry.RegistrySimple;
import net.minecraftforge.client.ItemModelMesherForge;
import net.minecraftforge.client.model.ICustomModelLoader;
import net.minecraftforge.client.model.ModelLoader;
import net.minecraftforge.client.model.ModelLoaderRegistry;
import net.minecraftforge.client.model.b3d.B3DLoader;
import net.minecraftforge.client.model.obj.OBJLoader;
import net.minecraftforge.fml.client.FMLClientHandler;
import net.minecraftforge.registries.IRegistryDelegate;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.mockito.Mockito.mock;

class AsyncModelLoadTest {

    private final List<String> ran = new CopyOnWriteArrayList<>();
    private final CountDownLatch release = new CountDownLatch(1);

    /**
     * {@code ModelLoaderRegistry}'s static init registers Forge's loaders with the game's resource manager.
     */
    static void initModelLoaders() {
        Bootstrap.register();
        ImagineBreaker breaker = Index.get();
        Minecraft minecraft = breaker.allocate(Minecraft.class);
        breaker.set(minecraft, breaker.declaredField(Minecraft.class, "resourceManager"),
                new SimpleReloadableResourceManager(new MetadataSerializer()));
        Field instance = breaker.declaredField(Minecraft.class, "instance");
        Object before = breaker.get(null, instance);
        breaker.set(null, instance, minecraft);
        try {
            breaker.ensureInitialized(ModelLoaderRegistry.class);
        } finally {
            breaker.set(null, instance, before);
        }
    }

    private static void start(Runnable load) {
        AsyncModelLoad.start(load, null);
    }

    private static void await(CountDownLatch latch) {
        assertThat(Uninterruptibles.awaitUninterruptibly(latch, 5, TimeUnit.SECONDS)).isTrue();
    }

    private static ModelResourceLocation model(String name) {
        return new ModelResourceLocation("mod:" + name, "inventory");
    }

    private static void apple(int meta, String name) {
        ModelLoader.setCustomModelResourceLocation(Items.APPLE, meta, model(name));
    }

    @AfterEach
    void reset() {
        AsyncModelLoad.reset();
        ForgeLifecycle.beforeEachUnit(null);
    }

    @Test
    void stepsRunOnTheClientThreadInOrder() {
        Runnable pre = step("pre");
        Runnable bake = step("bake");
        start(() -> {
            ran.add("load");
            AsyncModelLoad.onClient(pre);
            ran.add("stitch");
            AsyncModelLoad.onClient(bake);
        });
        assertThat(AsyncModelLoad.pending()).isTrue();
        AsyncModelLoad.join();
        assertThat(AsyncModelLoad.pending()).isFalse();
        // Nothing loads now, so a step runs at once
        AsyncModelLoad.onClient(step("late"));
        assertThat(ran).containsExactly("load", "pre", "stitch", "bake", "late");
    }

    @Test
    void listenersAndReloadsAskedForMeanwhileRunAfterTheLoad() throws Exception {
        start(() -> {
            await(release);
            AsyncModelLoad.onClient(() -> assertThat(AsyncModelLoad.reload(() -> ran.add("reload"))).isTrue());
            ran.add("load");
        });
        assertThat(AsyncModelLoad.register(_ -> ran.add("first"), null)).isTrue();
        assertThat(AsyncModelLoad.register(_ -> ran.add("second"), null)).isTrue();
        assertThat(CompletableFuture.supplyAsync(() -> AsyncModelLoad.register(_ -> { }, null)).get())
                .as("from another thread")
                .isFalse();
        // Only the client thread waits for what it reads
        CompletableFuture.runAsync(() -> AsyncModelLoad.read("getModel", "stone")).get(5, TimeUnit.SECONDS);
        release.countDown();
        AsyncModelLoad.join();
        assertThat(ran).containsExactly("load", "first", "second", "reload");
        assertThat(AsyncModelLoad.reload(() -> { })).isFalse();
    }

    @Test
    void failuresReachTheThreadThatWaits() {
        start(() -> {
            try {
                AsyncModelLoad.onClient(() -> {
                    throw new IllegalArgumentException("bad event handler");
                });
            } catch (IllegalArgumentException e) {
                ran.add(e.getMessage());
            }
            throw new IllegalStateException("broken model");
        });
        assertThatIllegalStateException()
                .isThrownBy(AsyncModelLoad::join)
                .withMessageContaining("cleanroom-strata-model-load-0")
                .havingRootCause()
                .withMessage("broken model");
        assertThat(ran).containsExactly("bad event handler");
        assertThat(AsyncModelLoad.pending()).isFalse();
    }

    @RepeatedTest(100)
    void aStepHandedOverAsTheLoadEndsStillRuns() throws Exception {
        start(release::countDown);
        CompletableFuture<Void> straggler = CompletableFuture.runAsync(() -> {
            await(release);
            AsyncModelLoad.onClient(() -> ran.add("step"));
        });
        AsyncModelLoad.join();
        straggler.get(5, TimeUnit.SECONDS);
        assertThat(ran).containsExactly("step");
    }

    /**
     * The workers {@code ModelLoadPlan}, {@code StrataAtlas} and {@code ModelBake} start from the load thread. Asking
     * GL without a context crashes the JVM.
     */
    @ParameterizedTest
    @ValueSource(strings = { "cleanroom-strata-models-", "cleanroom-strata-atlas-", "cleanroom-strata-bake-" })
    void aLoadsWorkersNeverAskGlThemselves(String name) {
        Runnable step = step("step");
        Set<Object> seen = ConcurrentHashMap.newKeySet();
        start(() -> {
            try (ExecutorService workers = Executors.newFixedThreadPool(4, Thread.ofPlatform()
                            .name(name, 0)
                            .daemon()
                            .factory())) {
                for (int i = 0; i < 64; i++) {
                    workers.execute(() -> {
                        seen.add(AsyncModelLoad.onLoader());
                        seen.add(AsyncModelLoad.maxTextureSize());
                        FMLClientHandler.instance().processWindowMessages();
                        AsyncModelLoad.onClient(step);
                    });
                }
            }
        });
        AsyncModelLoad.join();
        // No load registered a size here
        assertThat(seen).containsExactlyInAnyOrder(true, 0);
        assertThat(ran).hasSize(64).containsOnly("step");
        assertThat(AsyncModelLoad.onLoader()).isFalse();
    }

    /**
     * Mods register from init on the client thread while the load reads the same tables.
     */
    @Test
    void modsRegisterWhileTheLoadReads() throws Exception {
        initModelLoaders();
        ImagineBreaker breaker = Index.get();
        breaker.ensureInitialized(ModelBakery.class);
        @SuppressWarnings("unchecked") Set<ICustomModelLoader> loaders = (Set<ICustomModelLoader>) breaker.get(null,
                breaker.declaredField(ModelLoaderRegistry.class, "loaders"));
        @SuppressWarnings("unchecked")
        Map<IRegistryDelegate<Item>, Set<String>> variants = (Map<IRegistryDelegate<Item>, Set<String>>) breaker.get(
                null, breaker.declaredField(ModelBakery.class, "customVariantNames"));
        Set<ICustomModelLoader> loadersBefore = Set.copyOf(loaders);
        Map<IRegistryDelegate<Item>, Set<String>> variantsBefore = Map.copyOf(variants);
        // An unregistered item has a key of its own
        Item item = new Item();
        AtomicBoolean registered = new AtomicBoolean();
        ResourceLocation obj = new ResourceLocation("mod2999", "models/x.obj");
        ResourceLocation b3d = new ResourceLocation("mod2999", "models/x.b3d");
        start(() -> {
            while (!registered.get()) {
                OBJLoader.INSTANCE.accepts(obj);
                B3DLoader.INSTANCE.accepts(b3d);
                loaders.forEach(Object::hashCode);
                variants.values().forEach(names -> names.forEach(String::length));
                release.countDown();
            }
        });
        try {
            await(release);
            for (int i = 0; i < 3000; i++) {
                OBJLoader.INSTANCE.addDomain("Mod" + i);
                B3DLoader.INSTANCE.addDomain("Mod" + i);
                ModelBakery.registerItemVariants(item, new ResourceLocation("mod", "variant" + i));
                if (i % 100 == 0) {
                    loaders.add(mock(ICustomModelLoader.class));
                }
            }
            registered.set(true);
            AsyncModelLoad.join();
            assertThat(OBJLoader.INSTANCE.accepts(obj) && B3DLoader.INSTANCE.accepts(b3d)).isTrue();
            assertThat(variants.get(item.delegate)).hasSize(3000);
            assertThat(loaders).hasSize(loadersBefore.size() + 30);
        } finally {
            registered.set(true);
            loaders.retainAll(loadersBefore);
            variants.clear();
            variants.putAll(variantsBefore);
        }
    }

    /**
     * {@code RenderItem}'s constructor takes the registrations there are, and its mesher gets those of
     * {@code ModelBakeEvent} handlers once the load ends. The ones a mod's init makes in between come after vanilla built
     * its mesher, so it never gets them.
     */
    @Test
    void aMesherGetsWhatTheLoadRegistersAndNotWhatInitDoes() {
        Bootstrap.register();
        ModelManager manager = new ModelManager(new TextureMap("textures"));
        ImagineBreaker breaker = Index.get();
        breaker.set(manager, breaker.declaredField(ModelManager.class, "modelRegistry"), new RegistrySimple<>());
        ItemModelMesherForge mesher = new ItemModelMesherForge(manager) {

            @Override
            public void register(Item item, int meta, ModelResourceLocation location) {
                ran.add(item.getRegistryName().getPath() + meta + " " + location.getPath());
                super.register(item, meta, location);
            }

            @Override
            public void register(Item item, ItemMeshDefinition definition) {
                ran.add(item.getRegistryName().getPath() + " "
                                + definition.getModelLocation(ItemStack.EMPTY).getPath());
                super.register(item, definition);
            }

        };
        start(() -> {
            await(release);
            AsyncModelLoad.onClient(() -> {
                ran.add("event");
                apple(3, "event");
                ModelLoader.setCustomMeshDefinition(Items.BOW, _ -> model("event"));
            });
        });
        apple(1, "taken");
        ModelLoader.setCustomMeshDefinition(Items.COAL, _ -> model("taken"));
        ModelLoader.onRegisterItems(mesher);
        assertThat(ran).contains("apple1 taken", "coal taken");
        ran.clear();
        apple(1, "init");
        ModelLoader.setCustomMeshDefinition(Items.COAL, _ -> model("init"));
        release.countDown();
        AsyncModelLoad.join();
        assertThat(ran).startsWith("event").containsExactlyInAnyOrder("event", "apple3 event", "bow event");
        assertThat(mesher.getLocation(new ItemStack(Items.APPLE, 1, 1))).isEqualTo(model("taken"));
        assertThat(mesher.getLocation(new ItemStack(Items.COAL))).isEqualTo(model("taken"));
    }

    private Runnable step(String name) {
        Thread client = Thread.currentThread();
        return () -> ran.add(Thread.currentThread() == client ? name : name + " off the client thread");
    }

}
