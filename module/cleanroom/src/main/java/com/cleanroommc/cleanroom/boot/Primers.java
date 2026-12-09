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

import com.cleanroommc.cleanroom.boot.args.Arguments;
import com.cleanroommc.cleanroom.boot.args.LaunchContext;
import com.cleanroommc.cleanroom.boot.bedrock.DeclaredPrimer;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.PrimerOrder.Stage;
import com.cleanroommc.cleanroom.boot.bedrock.SourceIndex;
import com.cleanroommc.cleanroom.boot.primer.Primer;
import com.cleanroommc.cleanroom.boot.primer.StartContext;
import com.cleanroommc.cleanroom.boot.transform.ClassTransformer;
import com.cleanroommc.cleanroom.boot.util.LaunchProgress;
import com.cleanroommc.cleanroom.util.CleanroomLog;

import org.jspecify.annotations.Nullable;

import org.spongepowered.asm.mixin.Mixins;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Every mod's primer for one launch, and the coremods they cancelled. The legacy module starts the legacy stage.
 */
public final class Primers {

    public static final List<String> FORGE_PLUGINS = List.of("net.minecraftforge.fml.relauncher.FMLCorePlugin",
            "net.minecraftforge.classloading.FMLForgePlugin");

    private final GameLoader game;
    private final LaunchContext launch;
    private final List<List<DeclaredPrimer>> stages;
    private final Map<String, Primer> instances;
    /**
     * Plugin class to the primer that cancelled it
     */
    private final Map<String, String> cancelled = new HashMap<>();
    private final Set<String> matched = new HashSet<>();
    private final Set<String> injected = new HashSet<>();

    private Stage stage = Stage.EARLY;

    Primers(GameLoader game, LaunchContext launch, List<List<DeclaredPrimer>> stages, Map<String, Primer> instances) {
        this.game = game;
        this.launch = launch;
        this.stages = stages;
        this.instances = instances;
    }

    /**
     * Constructs every primer before the first one starts.
     *
     * @param stages one list per {@link Stage}, each in start order
     */
    static Primers construct(GameLoader game, LaunchContext launch, List<List<DeclaredPrimer>> stages) {
        Map<String, Primer> instances = new HashMap<>();
        for (List<DeclaredPrimer> stage : stages) {
            for (DeclaredPrimer primer : stage) {
                try {
                    instances.put(primer.id(), game.loadClass(primer.className().replace('/', '.'))
                                    .asSubclass(Primer.class)
                                    .getConstructor()
                                    .newInstance());
                } catch (ReflectiveOperationException | ClassCastException e) {
                    throw new IllegalStateException("The primer of '" + primer.id() + "', " + primer.className()
                                    + ", could not be constructed",
                            e);
                }
            }
        }
        return new Primers(game, launch, stages, instances);
    }

    /**
     * Where the legacy module places them is {@link DeclaredPrimer#place}.
     */
    public List<DeclaredPrimer> legacy() {
        return stages.get(Stage.LEGACY.ordinal());
    }

    /**
     * Starts a legacy primer at its step in the legacy pass.
     */
    public void start(DeclaredPrimer primer) {
        stage = Stage.LEGACY;
        run(primer);
    }

    /**
     * @param stage {@link Stage#EARLY} or {@link Stage#LATE}
     */
    public void start(Stage stage) {
        this.stage = stage;
        LaunchProgress.stage(stage == Stage.EARLY
                        ? LaunchProgress.Stage.EARLY_PRIMERS
                        : LaunchProgress.Stage.LATE_PRIMERS);
        if (stage == Stage.LATE) {
            cancelled.forEach((plugin, primer) -> {
                if (!matched.contains(plugin)) {
                    CleanroomLog.boot()
                            .warn("Primer '{}' requested cancellation of {}, which was not scheduled", primer, plugin);
                }
            });
        }
        stages.get(stage.ordinal()).forEach(this::run);
    }

    /**
     * @return the id of the primer that cancelled the plugin, or null
     */
    public @Nullable String cancelledBy(String plugin) {
        String primer = cancelled.get(plugin);
        if (primer != null) {
            matched.add(plugin);
        }
        return primer;
    }

    /**
     * The legacy module calls this as the plugin's step starts. From then on no primer can cancel it.
     */
    public void injecting(String plugin) {
        injected.add(plugin);
    }

    void cancel(String primer, String plugin) {
        plugin = plugin.strip().replace('/', '.');
        if (plugin.isEmpty()) {
            throw new IllegalArgumentException("Primer '" + primer + "' gave an empty coremod class name");
        }
        if (FORGE_PLUGINS.contains(plugin)) {
            throw new IllegalArgumentException("Primer '" + primer + "' can't cancel " + plugin
                            + ", which is Forge's own");
        }
        if (stage == Stage.LATE || injected.contains(plugin)) {
            throw new IllegalStateException("Primer '" + primer + "' can't cancel " + plugin
                            + ", because its step in the legacy pass already ran");
        }
        if (cancelled.putIfAbsent(plugin, primer) == null) {
            CleanroomLog.boot().debug("Primer '{}' requested cancellation of the coremod {}", primer, plugin);
        }
    }

    private void run(DeclaredPrimer primer) {
        CleanroomLog.boot().debug("Starting the primer of '{}'", primer.id());
        LaunchProgress.detail(primer.id());
        try (Context context = new Context(primer.id())) {
            instances.get(primer.id()).start(context);
        }
    }

    private final class Context implements StartContext, AutoCloseable {

        private final String id;

        private boolean closed;

        Context(String id) {
            this.id = id;
        }

        @Override
        public synchronized SourceIndex index() {
            checkOpen();
            return game.index();
        }

        @Override
        public synchronized Arguments arguments() {
            checkOpen();
            return launch.arguments();
        }

        @Override
        public synchronized ModDescriptor descriptor() {
            return Objects.requireNonNull(index().mods().get(id));
        }

        @Override
        public synchronized void transformer(ClassTransformer transformer) {
            checkOpen();
            game.register(transformer);
        }

        @Override
        public synchronized void mixinConfig(String config) {
            checkOpen();
            Mixins.addConfiguration(config);
        }

        @Override
        public synchronized void cancelCoremod(String plugin) {
            checkOpen();
            cancel(id, plugin);
        }

        @Override
        public synchronized void close() {
            closed = true;
        }

        private void checkOpen() {
            if (closed) {
                throw new IllegalStateException("The StartContext of primer '" + id + "' was used after start exited");
            }
        }

    }

}
