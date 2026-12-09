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

import com.cleanroommc.cleanroom.mod.forge.ForgeLifecycle;
import com.cleanroommc.cleanroom.strata.client.NamespaceFolderPack;
import com.cleanroommc.cleanroom.strata.client.ResourceTypes;
import com.cleanroommc.cleanroom.strata.client.StrataResourceManager;
import com.cleanroommc.cleanroom.strata.client.VanillaSounds;
import com.cleanroommc.cleanroom.strata.source.StratumProvider;
import zone.rong.imaginebreaker.Index;
import zone.rong.imaginebreaker.api.ImagineBreaker;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import net.minecraft.client.Minecraft;
import net.minecraft.client.audio.SoundHandler;
import net.minecraft.client.resources.LanguageManager;
import net.minecraft.client.resources.ResourcePackRepository;
import net.minecraft.client.resources.SimpleReloadableResourceManager;
import net.minecraft.client.resources.data.MetadataSerializer;
import net.minecraft.client.settings.GameSettings;
import net.minecraft.client.util.SearchTreeManager;
import net.minecraft.init.Bootstrap;
import net.minecraft.launchwrapper.Launch;
import net.minecraft.server.integrated.IntegratedServer;
import net.minecraftforge.client.resource.IResourceType;
import net.minecraftforge.client.resource.ReloadRequirements;
import net.minecraftforge.client.resource.SelectiveReloadStateHandler;
import net.minecraftforge.client.resource.VanillaResourceType;
import net.minecraftforge.common.ForgeModContainer;
import net.minecraftforge.fml.client.FMLClientHandler;
import net.minecraftforge.fml.common.registry.ForgeTestRunner;
import net.minecraftforge.fml.relauncher.Side;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

import static com.cleanroommc.cleanroom.strata.StrataFixture.VALUE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Which categories and listeners each kind of client reload runs.
 */
// Replaces the running game's parts
@ForgeTestRunner.Isolated
class SelectiveReloadTest {

    private static final ImagineBreaker BREAKER = Index.get();
    private static final IResourceType OWN = new IResourceType() { };
    private static final Vein<?, ?> LANG = VanillaLang.CLIENT_LANG;
    private static final Vein<?, ?> SOUNDS = VanillaSounds.SOUNDS;
    private static final Vein<?, ?> PLAIN = assets("plain").build();
    private static final Vein<?, ?> BOUND = assets("bound").build();
    /**
     * A selective reload of its type drags the language along
     */
    private static final Vein<?, ?> NAMES = assets("names").before(VanillaLang.CLIENT_LANG).build();
    private static final Vein<?, ?> SERVER = Vein.server("server", VALUE).merge(List::size).empty(0).build();

    @TempDir static Path dir;

    /**
     * Runs each time ASSETS opens its packs, on a worker
     */
    private static volatile Runnable provided = () -> { };

    private final Minecraft minecraft = mock(Minecraft.class, CALLS_REAL_METHODS);
    private final SoundHandler sounds = mock(SoundHandler.class);
    private final SearchTreeManager searches = mock(SearchTreeManager.class);
    private final IntegratedServer server = mock(IntegratedServer.class);
    private final SimpleReloadableResourceManager manager = new SimpleReloadableResourceManager(new MetadataSerializer());
    private final BlockingQueue<Runnable> tasks = new LinkedBlockingQueue<>();
    private final Thread gameThread = Thread.currentThread();
    /**
     * The types each run of the listeners takes
     */
    private final List<Predicate<IResourceType>> listened = new ArrayList<>();

    @BeforeAll
    static void setup() {
        Launch.minecraftHome = dir.toFile();
        Bootstrap.register();
        StrataFixture.sidedHandler((_, method, _) -> method.getName().equals("getSide") ? Side.CLIENT : null);
        ForgeLifecycle lifecycle = mock(ForgeLifecycle.class);
        when(lifecycle.hasReachedState(any())).thenReturn(true);
        BREAKER.set(null, BREAKER.declaredField(ForgeLifecycle.class, "current"), lifecycle);
        StratumProvider provider = () -> () -> {
            provided.run();
            return List.of();
        };
        BREAKER.set(Basin.ASSETS, BREAKER.declaredField(Basin.class, "provider"), provider);
        StrataRegistry registry = StrataSystem.registry().open();
        registry.register("test", LANG, SOUNDS, PLAIN, BOUND, NAMES, SERVER);
        registry.freeze();
        ResourceTypes.bind(PLAIN, OWN);
        ResourceTypes.bind(BOUND, VanillaResourceType.SHADERS);
        ResourceTypes.bind(BOUND, VanillaResourceType.MODELS);
        ResourceTypes.bind(NAMES, VanillaResourceType.TEXTURES);
    }

    private static Vein.Builder<String, Integer, Integer> assets(String name) {
        return Vein.client(name, VALUE).merge(List::size).empty(0);
    }

    /**
     * What a resource reload of {@code types} applied.
     */
    private static Set<Vein<?, ?>> refresh(IResourceType... types) {
        StrataPipeline.Generation before = StrataSystem.clientPipeline().generation();
        FMLClientHandler.instance().refreshResources(types);
        StrataPipeline.Generation after = StrataSystem.clientPipeline().generation();
        return after == before ? Set.of() : after.applied();
    }

    @BeforeEach
    void game() {
        ForgeModContainer.selectiveResourceReloadEnabled = true;
        GameSettings settings = BREAKER.allocate(GameSettings.class);
        settings.language = "en_us";
        settings.resourcePacks = new ArrayList<>();
        settings.incompatibleResourcePacks = new ArrayList<>();
        set("gameSettings", settings);
        set("resourceManager", manager);
        set("defaultResourcePacks", new ArrayList<>());
        set("resourcePackRepository", mock(ResourcePackRepository.class));
        set("languageManager", mock(LanguageManager.class));
        set("integratedServer", server);
        set("gameDir", dir.toFile());
        doAnswer(_ -> Thread.currentThread() == gameThread).when(minecraft).isCallingFromMinecraftThread();
        doAnswer(call -> {
            tasks.add(call.getArgument(0));
            return null;
        }).when(minecraft).addScheduledTask(any(Runnable.class));
        doReturn(sounds).when(minecraft).getSoundHandler();
        doReturn(searches).when(minecraft).getSearchTreeManager();
        BREAKER.set(null, BREAKER.declaredField(Minecraft.class, "instance"), minecraft);
        BREAKER.set(FMLClientHandler.instance(), BREAKER.declaredField(FMLClientHandler.class, "client"), minecraft);
        minecraft.refreshResources();
        manager.registerReloadListener(_ -> listened.add(SelectiveReloadStateHandler.INSTANCE.get()));
        listened.clear();
        clearInvocations(server);
    }

    @AfterEach
    void end() {
        provided = () -> { };
        SelectiveReloadStateHandler.INSTANCE.endReload();
        ForgeModContainer.selectiveResourceReloadEnabled = false;
    }

    @Test
    void eachTypeReloadsItsCategories() {
        assertThat(refresh(VanillaResourceType.LANGUAGES)).containsExactly(LANG);
        assertThat(refresh(VanillaResourceType.SOUNDS)).containsExactly(SOUNDS);
        assertThat(refresh(VanillaResourceType.MODELS)).containsExactly(BOUND);
        assertThat(refresh(VanillaResourceType.SHADERS)).containsExactly(BOUND);
        assertThat(refresh(OWN, VanillaResourceType.SOUNDS)).containsExactlyInAnyOrder(PLAIN, SOUNDS);
        verify(server, never()).reload();
        FMLClientHandler.instance().refreshResources(ResourceTypes.SERVER_DATA);
        verify(server).reload();
        FMLClientHandler.instance().refreshResources(ReloadRequirements.all());
        verify(server, times(2)).reload();
    }

    @Test
    void withTheSettingOffEverythingReloads() {
        ForgeModContainer.selectiveResourceReloadEnabled = false;
        assertThat(refresh(VanillaResourceType.LANGUAGES)).containsExactlyInAnyOrder(LANG, SOUNDS, PLAIN, BOUND, NAMES);
        verify(server).reload();
    }

    @Test
    void whatAReloadSkippedIsNotServedFromOlderPacks() {
        StrataResourceManager strata = manager.strata();
        VanillaLang.CLIENT_LANG.apply(Side.CLIENT, Map.of("test.key", "Strata"));
        assertThat(ClientStrataHooks.reloadedAssets(strata, SOUNDS)).isTrue();
        assertThat(served()).containsEntry("test.key", "Strata");
        assertThat(refresh(new IResourceType() { })).isEmpty();
        assertThat(ClientStrataHooks.reloadedAssets(strata, SOUNDS)).isFalse();
        assertThat(served()).isEmpty();
    }

    @Test
    void aListenerThatThrowsEndsTheSelection() {
        AtomicReference<Throwable> thrown = new AtomicReference<>(new IllegalStateException("broken pack"));
        manager.registerReloadListener(_ -> {
            if (!SelectiveReloadStateHandler.INSTANCE.get().test(OWN)) {
                BREAKER.unsafe().throwException(thrown.get());
            }
        });
        // Vanilla retries an exception with only the default packs, which takes everything
        assertThat(refresh(VanillaResourceType.SOUNDS)).contains(LANG, SOUNDS, PLAIN, BOUND, NAMES);
        thrown.set(new StackOverflowError("broken"));
        assertThatExceptionOfType(StackOverflowError.class).isThrownBy(() -> refresh(VanillaResourceType.SOUNDS));
        assertThat(refresh(OWN)).containsExactly(PLAIN);
    }

    @Test
    void aDirectReloadRefreshesOnlyWhatTheGameBuiltFromIt() throws Exception {
        List<Boolean> reused = new ArrayList<>();
        AtomicInteger opened = new AtomicInteger();
        provided = opened::incrementAndGet;
        doAnswer(_ -> {
            reused.add(ClientStrataHooks.reloadedAssets(manager.strata(), SOUNDS));
            return VanillaSounds.load(manager);
        }).when(sounds).onResourceManagerReload(manager);
        assertThat(await(StrataSystem.reload(SOUNDS))).containsExactly(SOUNDS);
        // The engine takes the sounds that just applied, so no sounds.json parses twice
        assertThat(reused).containsExactly(true);
        assertThat(opened).hasValue(1);
        verify(searches, never()).onResourceManagerReload(any());
        assertThat(await(StrataSystem.reload(NAMES, BOUND))).containsExactlyInAnyOrder(NAMES, BOUND, LANG);
        verify(searches).onResourceManagerReload(manager);
        assertThat(listened).isEmpty();
    }

    /**
     * Forge's predicate would skip the sound listener, and the direct reload's own refresh waits for the listeners.
     */
    @Test
    void aDirectReloadThatLandsInAResourceReloadGetsItsListener() {
        CompletableFuture<StrataPipeline.Generation> direct = StrataSystem.reload(SOUNDS);
        assertThat(refresh(VanillaResourceType.LANGUAGES)).containsExactly(LANG);
        assertThat(direct).isCompleted();
        listenedTo(VanillaResourceType.SOUNDS, VanillaResourceType.MODELS);
        verifyNoInteractions(sounds);
    }

    @Test
    void aDirectReloadThatReadOlderPacksIsNotReused() throws Exception {
        CountDownLatch opening = new CountDownLatch(1);
        CountDownLatch published = new CountDownLatch(1);
        provided = () -> {
            opening.countDown();
            try {
                published.await();
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        };
        CompletableFuture<StrataPipeline.Generation> direct = StrataSystem.reload(SOUNDS, LANG);
        while (opening.getCount() > 0) {
            pump();
        }
        refresh(new IResourceType() { });
        published.countDown();
        assertThat(await(direct)).contains(SOUNDS, LANG);
        assertThat(ClientStrataHooks.reloadedAssets(manager.strata(), SOUNDS)).isFalse();
        VanillaLang.CLIENT_LANG.apply(Side.CLIENT, Map.of("test.key", "Older"));
        assertThat(served()).isEmpty();
    }

    @Test
    void aChangedStrataFolderIsListedOnceOnTheClientThread() throws Exception {
        Path pack = Files.createDirectories(dir.resolve("strata/pack/assets/test"));
        minecraft.refreshResources();
        listened.clear();
        clearInvocations(server);
        List<Thread> threads = new ArrayList<>();
        manager.registerReloadListener(_ -> threads.add(Thread.currentThread()));
        threads.clear();
        listened.clear();
        Files.writeString(pack.resolve("new.txt"), "new");
        assertThat(NamespaceFolderPack.strataChanged()).isTrue();
        // The client thread is inside a resource reload of its own when the other threads ask
        Field reloading = BREAKER.declaredField(ClientStrataHooks.class, "resourceReload");
        BREAKER.set(null, reloading, true);
        List<CompletableFuture<StrataPipeline.Generation>> reloads;
        try (ExecutorService callers = Executors.newFixedThreadPool(2)) {
            Callable<CompletableFuture<StrataPipeline.Generation>> call = () -> {
                List<Vein<?, ?>> veins = new ArrayList<>(List.of(BOUND));
                CompletableFuture<StrataPipeline.Generation> reload = StrataSystem.reload(veins);
                veins.clear();
                return reload;
            };
            reloads = callers.invokeAll(List.of(call, call)).stream().map(Future::resultNow).toList();
        } finally {
            BREAKER.set(null, reloading, false);
        }
        assertThat(threads).isEmpty();
        for (CompletableFuture<StrataPipeline.Generation> reload : reloads) {
            assertThat(await(reload)).containsExactly(BOUND);
        }
        // The second one finds the folder listed
        assertThat(threads).containsExactly(gameThread);
        listenedTo(VanillaResourceType.MODELS, VanillaResourceType.SOUNDS);
        assertThat(NamespaceFolderPack.strataChanged()).isFalse();
        verify(server, never()).reload();
    }

    private void set(String field, Object value) {
        BREAKER.set(minecraft, BREAKER.declaredField(Minecraft.class, field), value);
    }

    private void pump() throws InterruptedException {
        Runnable task = tasks.poll(10, TimeUnit.MILLISECONDS);
        if (task != null) {
            task.run();
        }
    }

    /**
     * What {@code reload} applied, running the client thread's tasks until it is done.
     */
    private Set<Vein<?, ?>> await(CompletableFuture<StrataPipeline.Generation> reload) throws Exception {
        while (!reload.isDone()) {
            pump();
        }
        return reload.get().applied();
    }

    private void listenedTo(IResourceType taken, IResourceType skipped) {
        assertThat(listened)
                .singleElement()
                .satisfies(types -> assertThat(List.of(types.test(taken), types.test(skipped))).containsExactly(true,
                        false));
    }

    private Map<String, String> served() {
        Map<String, String> properties = new HashMap<>();
        ClientStrataHooks.lang(manager, properties, List.of("en_us"));
        return properties;
    }

}
