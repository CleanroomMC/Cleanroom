/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot;

import com.cleanroommc.cleanroom.bedrock.LibraryLoader;
import com.cleanroommc.cleanroom.boot.args.LaunchContext;
import com.cleanroommc.cleanroom.boot.bedrock.Bedrock;
import com.cleanroommc.cleanroom.boot.bedrock.NativeLibraries;
import com.cleanroommc.cleanroom.boot.bedrock.SourceIndex;
import com.cleanroommc.cleanroom.boot.cleanmix.CleanMixService;
import com.cleanroommc.cleanroom.boot.crash.Crashes;
import com.cleanroommc.cleanroom.boot.scala.provider.ScalaProvider;
import com.cleanroommc.cleanroom.boot.splash.Splash;
import com.cleanroommc.cleanroom.boot.util.LaunchProgress;
import com.cleanroommc.cleanroom.util.Blackboard;
import com.cleanroommc.cleanroom.util.CleanroomEnvironment;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import zone.rong.imaginebreaker.Index;
import zone.rong.imaginebreaker.api.ImagineBreaker;

import com.llamalad7.mixinextras.MixinExtrasBootstrap;
import org.spongepowered.asm.launch.MixinBootstrap;

import net.minecraft.launchwrapper.Launch;

import java.io.IOException;
import java.io.Reader;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.function.Predicate;

/**
 * The boot sequence on the library loader.
 *
 * @see Main
 */
public final class Boot {

    private static final String GAME_BOOT = "com.cleanroommc.cleanroom.common.GameBoot";
    private static final String PROPERTIES = "cleanroom.properties";

    /**
     * Exclusions for packages outside this repository, which can't carry {@code ExcludeFromTransformation}.
     */
    private Boot() { }

    /**
     * @param gameCp      the classpath without the boot libraries
     * @param cp          the whole classpath
     * @param libraryOwns whether the library loader owns an internal class name
     */
    static void start(String[] args, List<Path> gameCp, List<Path> cp, Predicate<String> libraryOwns) throws Throwable {
        // Public contract for detecting Cleanroom and reading its version, the key and value format never change
        System.setProperty("cleanroom.version", "@{VERSION}");
        System.setProperty("cleanroom.java.min", Integer.toString(CleanroomEnvironment.minimumJavaVersion()));
        System.setProperty("cleanroom.java.max", Integer.toString(CleanroomEnvironment.maximumJavaVersion()));
        ClassLoader own = Boot.class.getClassLoader();
        Thread.currentThread().setContextClassLoader(own);

        LaunchContext launch = LaunchContext.parse(args);

        Path gameDir = launch.gameDir();
        boolean client = launch.client();

        prepare(gameDir, client);
        NativeLibraries.add(cp);
        if (own instanceof LibraryLoader library) {
            library.natives(NativeLibraries::path, NativeLibraries::resource);
        }
        Splash.start(launch, cp);

        int java = Runtime.version().feature();
        if (java > CleanroomEnvironment.maximumJavaVersion()) {
            CleanroomLog.boot()
                    .warn("Running on Java {}, which is newer than Cleanroom's current supported Java {} (minimum {}). "
                                    + "Some features or mods may not work as expected",
                            java, CleanroomEnvironment.maximumJavaVersion(), CleanroomEnvironment.minimumJavaVersion());
        }

        if (ClassLoader.getSystemClassLoader() != own) {
            CleanroomLog.boot()
                    .warn("The JVM argument -Djava.system.class.loader={} is not set. The game runs the "
                                    + "same, but an agent or a JDK lookup that asks the system class loader gets a "
                                    + "second copy of a class, which may use more memory",
                            LibraryLoader.class.getName());
        }

        Launch.minecraftHome = gameDir.toFile();

        Ready ready = Splash.run(() -> boot(launch, gameCp, cp, libraryOwns), client);
        Thread.currentThread().setContextClassLoader(ready.game());
        try {
            MethodHandles.publicLookup()
                    .findStatic(ready.game().loadClass(ready.main()), "main", MethodType.methodType(void.class,
                                    String[].class))
                    .invoke(ready.args());
        } catch (Throwable failure) {
            // The game's own crash handling starts after Minecraft is constructed, and threads left running keep the JVM up
            Crashes.boot(failure, "Starting Minecraft", client);
            System.exit(-1);
        }
    }

    /**
     * Everything from the scan to the late primers, on a worker while the main thread draws the splash.
     */
    private static Ready boot(LaunchContext launch, List<Path> gameCp, List<Path> cp, Predicate<String> libraryOwns)
            throws Throwable {
        Path gameDir = launch.gameDir();
        boolean client = launch.client();
        SourceIndex index;
        try {
            index = Bedrock.scan(launch, gameCp, ScalaProvider::provide);
        } finally {
            // The mods' digesters explain a failed scan too
            Crashes.load(Bedrock.serviceLoader());
        }
        NativeLibraries.add(index.sources().stream().flatMap(scan -> scan.source().paths().stream()).toList());

        LaunchProgress.stage(LaunchProgress.Stage.LOADER);
        Set<String> scanOwns = index.scanLoader().packages();
        GameLoader game = new GameLoader(index, gameDir, new HashSet<>(cp), index.scanLoader().loader(),
                internal -> libraryOwns.test(internal) || scanOwns.contains(SourceIndex.packageOf(internal)));
        for (String exclusion : ScalaProvider.EXCLUSIONS) {
            game.addTransformerExclusion(exclusion, Boot.class.getName(), true);
        }
        Hooks.commonSuperClass(game::commonSuperClass);
        Thread.currentThread().setContextClassLoader(game);
        Launch.classLoader = game;
        CleanMixService.setup(game, client);

        // Mixin's service adds its state tweaker to this list, and the legacy module runs it
        Blackboard.<List<String>>legacy("TweakClasses", List.class).set(new ArrayList<>());
        MixinBootstrap.init();
        MixinExtrasBootstrap.init();

        CleanroomEnvironment.setup(gameDir, client, index.deobfuscated(), index.development());
        SidedStep.register(game, client, index.development());
        Primers primers = Primers.construct(game, launch, index.primers());
        @SuppressWarnings("unchecked") Map.Entry<String, String[]> target = (Map.Entry<String, String[]>) MethodHandles
                .publicLookup()
                .findStatic(game.loadClass(GAME_BOOT), "boot", MethodType.methodType(Map.Entry.class,
                                LaunchContext.class, GameLoader.class, Primers.class))
                .invoke(launch, game, primers);
        return new Ready(game, target.getKey(), target.getValue());
    }

    private static void prepare(Path gameDir, boolean client) throws IOException {
        properties(gameDir);
        if (client) {
            // SDL owns the window and the main thread
            // AWT's full toolkit can't start beside it on macOS
            // Neither do we want AWT at all really...
            System.getProperties().putIfAbsent("java.awt.headless", "true");
            // Launcher reads the client's output
            System.getProperties().putIfAbsent("terminal.jline", "false");
        } else {
            System.getProperties().putIfAbsent("log4j.configurationFile", "log4j2_server.xml");
        }
        // ImagineBreaker routines
        ImagineBreaker breaker = Index.get();
        breaker.clearFieldFilters();
        breaker.clearMethodFilters();
        breaker.openBootModules();
        breaker.enableNativeAccess();
        // Thread stuffs
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> CleanroomLog.boot()
                .error("Uncaught exception in thread {}", thread.getName(), error));
    }

    private static void properties(Path gameDir) throws IOException {
        Path path = gameDir.resolve(PROPERTIES);
        if (!Files.isRegularFile(path)) {
            return;
        }
        Properties file = new Properties();
        try (Reader reader = Files.newBufferedReader(path)) {
            file.load(reader);
        }
        file.forEach((key, value) -> System.getProperties().putIfAbsent(key, value));
    }

    private record Ready(GameLoader game, String main, String[] args) { }

}
