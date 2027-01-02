/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanmix;

import com.cleanroommc.cleanroom.boot.GameLoader;
import com.cleanroommc.cleanroom.boot.bedrock.CodeIndex;
import com.cleanroommc.cleanroom.boot.bedrock.Facets;
import com.cleanroommc.cleanroom.boot.bedrock.SourceIndex;
import com.cleanroommc.cleanroom.boot.bedrock.SourceScan;
import com.cleanroommc.cleanroom.compatibility.MixinModule;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;
import com.cleanroommc.vectra.api.set.objs.ObjSet;
import zone.rong.mixinbooter.Context;
import zone.rong.mixinbooter.IEarlyMixinLoader;
import zone.rong.mixinbooter.ILateMixinLoader;
import zone.rong.mixinbooter.IMixinConfigHijacker;
import zone.rong.mixinbooter.MixinLoader;
import zone.rong.mixinbooter.fb.FBMod;

import org.jspecify.annotations.Nullable;

import org.objectweb.asm.Type;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.Mixins;
import org.spongepowered.asm.mixin.edit.MixinEdits;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.mixin.transformer.ClassInfo;
import org.spongepowered.asm.mixin.transformer.Config;
import org.spongepowered.asm.service.MixinService;
import org.spongepowered.asm.service.clean.ICleanMixinTransformer;

import net.minecraft.launchwrapper.Launch;
import net.minecraftforge.fml.relauncher.IFMLLoadingPlugin;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

public final class CleanMixHooks {

    private static final String LATE_LOADER = Type.getInternalName(ILateMixinLoader.class);
    private static final String MIXIN_LOADER = Type.getDescriptor(MixinLoader.class);
    private static final List<String> MIXIN_CONFIGURATIONS = List.of(Type.getDescriptor(MixinConfiguration.class),
            Type.getDescriptor(zone.rong.mixinbooter.util.MixinConfiguration.class));
    /**
     * Mixins into {@code Loader} that queue late configs through its old fields and Mixin's internals. They are
     * cancelled, and their configs are queued with the late loaders' configs.
     */
    private static final List<LateBootstrapper> LATE_BOOTSTRAPPERS = List.of(new LateBootstrapper(
            "org.btpos.dj2addons.mixin.init.bootstrapper.MLoader", List.of("mixins.dj2addons.json"),
            "org.btpos.dj2addons.core.DJ2AddonsCore", "onLoadCore"));

    /**
     * {@code null} once flushed, after which a crash throws where it happens
     */
    private static @Nullable List<String> crashes = new ArrayList<>();

    private CleanMixHooks() { }

    public static synchronized void crash(String message) {
        MixinService.getService().getLogger("CleanMix").fatal(message);
        if (crashes == null) {
            throw new IllegalStateException(message);
        }
        crashes.add(message);
    }

    public static synchronized void flushCrashes() {
        List<String> pending = crashes;
        crashes = null;
        if (pending != null && !pending.isEmpty()) {
            throw new IllegalStateException(String.join(" ", pending));
        }
    }

    /**
     * The mixins applied to each class in the stack traces, a class a line with its mixins indented below it.
     *
     * @return null when no class in them has a mixin
     */
    public static @Nullable String mixinsInStackTrace(Throwable throwable) {
        Obj2ObjOrderedMap<String, ClassInfo> classes = Obj2ObjMap.linked();
        ObjSet<Throwable> seen = ObjSet.identity();
        while (throwable != null) {
            if (throwable instanceof NoClassDefFoundError && throwable.getMessage() != null) {
                ClassInfo classInfo = ClassInfo.fromCache(throwable.getMessage());
                if (classInfo != null) {
                    classes.put(throwable.getMessage(), classInfo);
                }
            }
            StackTraceElement[] stacktrace = throwable.getStackTrace();
            for (StackTraceElement stackTraceElement : stacktrace) {
                String className = stackTraceElement.getClassName().replace('.', '/');
                if (!classes.containsKey(className)) {
                    ClassInfo classInfo = ClassInfo.fromCache(className);
                    while (classInfo != null) {
                        classes.put(className, classInfo);
                        className = classInfo.getSuperName();
                        if (className == null || className.isEmpty() || "java/lang/Object".equals(className)) {
                            break;
                        }
                        classInfo = classInfo.getSuperClass();
                    }
                }
            }
            throwable = seen.add(throwable) ? throwable.getCause() : null;
        }
        StringBuilder mixinMetadataBuilder = new StringBuilder();
        classes.forEach((name, info) -> findAndAddMixinMetadata(mixinMetadataBuilder, name, info));
        return mixinMetadataBuilder.isEmpty() ? null : mixinMetadataBuilder.toString();
    }

    public static void loadMixinBooterEarlyMixins(List<IFMLLoadingPlugin> plugins) {
        Set<IEarlyMixinLoader> queuedLoaders = new LinkedHashSet<>();
        Context context = new Context(null);
        for (LateBootstrapper bootstrapper : LATE_BOOTSTRAPPERS) {
            MixinEdits.of(bootstrapper.mixin()).cancel("net.minecraftforge.fml.common.Loader");
        }
        MixinModule.register();
        for (IFMLLoadingPlugin thePlugin : plugins) {
            if (thePlugin instanceof IMixinConfigHijacker interceptor) {
                CleanroomLog.cleanMix().info("Loading config hijacker {}.", interceptor.getClass().getName());
                for (String hijacked : interceptor.getHijackedMixinConfigs(context)) {
                    Config.blacklist(hijacked);
                    CleanroomLog.cleanMix()
                            .info("{} will hijack the mixin config {}", interceptor.getClass().getName(), hijacked);
                }
            }
            if (thePlugin instanceof IEarlyMixinLoader loader) {
                queuedLoaders.add(loader);
            }
        }
        for (IEarlyMixinLoader queuedLoader : queuedLoaders) {
            CleanroomLog.cleanMix().info("Loading early loader {} for its mixins.", queuedLoader.getClass().getName());
            try {
                for (String mixinConfig : queuedLoader.getMixinConfigs()) {
                    context = new Context(mixinConfig);
                    if (queuedLoader.shouldMixinConfigQueue(context)) {
                        CleanroomLog.cleanMix().info("Adding [{}] mixin configuration.", mixinConfig);
                        Mixins.addConfiguration(mixinConfig);
                        queuedLoader.onMixinConfigQueued(context);
                    }
                }
            } catch (Throwable t) {
                CleanroomLog.cleanMix()
                        .error("Failed to execute early loader [{}].", queuedLoader.getClass().getName(), t);
            }
        }
        FBMod.applyEarly();
        applyMixinConfigurations();
    }

    /**
     * Queues the late loaders' configs where MixinBooter did, once Minecraft has bootstrapped and the mods are on the
     * class path, since loaders read game classes and mod state to pick their configs.
     */
    public static void loadMixinBooterLateMixins() {
        List<Class<?>> annotated = new ArrayList<>();
        Obj2ObjOrderedMap<ILateMixinLoader, List<Context>> chosen = Obj2ObjMap.linked();
        for (Class<?> type : lateLoaders()) {
            if (!ILateMixinLoader.class.isAssignableFrom(type)) {
                annotated.add(type);
                continue;
            }
            CleanroomLog.cleanMix().info("Loading late loader [{}] for its mixins.", type.getName());
            ILateMixinLoader lateLoader = (ILateMixinLoader) construct(type);
            List<Context> contexts = new ArrayList<>();
            chosen.put(lateLoader, contexts);
            try {
                for (String mixinConfig : lateLoader.getMixinConfigs()) {
                    Context context = new Context(mixinConfig);
                    if (lateLoader.shouldMixinConfigQueue(context)) {
                        contexts.add(context);
                    }
                }
            } catch (Throwable t) {
                CleanroomLog.cleanMix().error("Failed to execute late loader [{}].", type.getName(), t);
            }
        }
        // Resolved ahead, since loading a class under the lock can wait on a thread that waits for the lock
        Obj2ObjOrderedMap<LateBootstrapper, Optional<Method>> bootstrappers = lateBootstrappers();
        ICleanMixinTransformer transformer = (ICleanMixinTransformer) MixinEnvironment.getCurrentEnvironment()
                .getActiveTransformer();
        GameLoader loader = (GameLoader) Launch.classLoader;
        // Any thread that loads a class prepares the configs queued so far, under this lock
        // A plugin that waits there for a class a loader is initializing never returns
        // so every loader answers before the first config is queued
        loader.inMixin(() -> {
            annotated.forEach(CleanMixHooks::construct);
            chosen.forEach((lateLoader, contexts) -> {
                try {
                    for (Context context : contexts) {
                        CleanroomLog.cleanMix().info("Adding [{}] mixin configuration.", context.mixinConfig());
                        Mixins.addConfiguration(context.mixinConfig());
                        lateLoader.onMixinConfigQueued(context);
                    }
                } catch (Throwable t) {
                    CleanroomLog.cleanMix()
                            .error("Failed to execute late loader [{}].", lateLoader.getClass().getName(), t);
                }
            });
            bootstrappers.forEach((bootstrapper, callback) -> {
                CleanroomLog.cleanMix()
                        .info("Queuing the late configs of the cancelled bootstrapper {}.", bootstrapper.mixin());
                bootstrapper.configs().forEach(Mixins::addConfiguration);
                if (callback.isEmpty()) {
                    return;
                }
                try {
                    callback.get().invoke(null);
                } catch (ReflectiveOperationException e) {
                    CleanroomLog.cleanMix()
                            .error("Failed to call {}#{} for {}.", bootstrapper.owner(), bootstrapper.callback(),
                                    bootstrapper.mixin(), e);
                }
            });
            FBMod.applyLate();
            transformer.refresh();
            // Under the lock, so a class that waits there for these configs is traced after them
            loader.mixinsQueued();
        });
    }

    /**
     * The {@link #LATE_BOOTSTRAPPERS} whose mods load, each with its callback, empty when the callback is missing.
     */
    private static Obj2ObjOrderedMap<LateBootstrapper, Optional<Method>> lateBootstrappers() {
        SourceIndex index = SourceIndex.current();
        Obj2ObjOrderedMap<LateBootstrapper, Optional<Method>> out = Obj2ObjMap.linked();
        for (LateBootstrapper bootstrapper : LATE_BOOTSTRAPPERS) {
            SourceScan scan = index.source(bootstrapper.mixin().replace('.', '/'));
            if (scan == null || index.mods().skipped(scan.source())) {
                continue;
            }
            Method callback = null;
            try {
                callback = Class.forName(bootstrapper.owner(), true, Launch.classLoader)
                        .getMethod(bootstrapper.callback());
            } catch (ReflectiveOperationException e) {
                CleanroomLog.cleanMix()
                        .error("Failed to find {}#{} for {}.", bootstrapper.owner(), bootstrapper.callback(),
                                bootstrapper.mixin(), e);
            }
            out.put(bootstrapper, Optional.ofNullable(callback));
        }
        return out;
    }

    /**
     * The {@link ILateMixinLoader}s and {@link MixinLoader}s in the sources Forge discovers mods in, in index order. A
     * loader counts when it names the interface itself, as Forge's annotation table recorded it.
     */
    private static List<Class<?>> lateLoaders() {
        SourceIndex index = SourceIndex.current();
        Set<String> names = new LinkedHashSet<>();
        for (SourceScan scan : index.sources()) {
            if (!Boolean.TRUE.equals(scan.facet(Facets.MIXINBOOTER_DEPENDENT))
                    || index.mods().skipped(scan.source())
                    || index.mods().hidden(scan.source())) {
                continue;
            }
            CodeIndex code = scan.code();
            names.addAll(code.annotated(MIXIN_LOADER));
            for (int i = 0; i < code.classes().size(); i++) {
                var header = code.header(i);
                if (header != null && header.interfaces().contains(LATE_LOADER)) {
                    names.add(header.internalName());
                }
            }
        }
        List<Class<?>> out = new ArrayList<>();
        for (String name : names) {
            try {
                out.add(Class.forName(name.replace('/', '.'), false, Launch.classLoader));
            } catch (ClassNotFoundException | LinkageError e) {
                throw new RuntimeException("Unable to load the late loader " + name, e);
            }
        }
        return out;
    }

    /**
     * A class with {@link MixinLoader} queues its configs as it constructs.
     */
    private static Object construct(Class<?> lateLoader) {
        try {
            return lateLoader.getConstructor().newInstance();
        } catch (Throwable t) {
            throw new RuntimeException("Unable to construct the late loader " + lateLoader.getName(), t);
        }
    }

    /**
     * The classes declaring {@link MixinConfiguration} fields, in the sources whose mods load.
     */
    private static List<String> mixinConfigurationClasses() {
        SourceIndex index = SourceIndex.current();
        List<String> out = new ArrayList<>();
        for (SourceScan scan : index.sources()) {
            if (index.mods().skipped(scan.source())) {
                continue;
            }
            for (String descriptor : MIXIN_CONFIGURATIONS) {
                scan.code().annotated(descriptor).forEach(name -> out.add(name.replace('/', '.')));
            }
        }
        return out.stream().distinct().toList();
    }

    private static void applyMixinConfigurations() {
        for (String className : mixinConfigurationClasses()) {
            Class<?> config;
            try {
                config = Class.forName(className, true, Launch.classLoader);
            } catch (ClassNotFoundException e) {
                throw new RuntimeException("Unable to load " + className + " for its mixin configurations", e);
            }
            for (Field field : config.getFields()) {
                MixinConfiguration configuration = field.getAnnotation(MixinConfiguration.class);
                if (configuration != null) {
                    ConditionalMixin conditional = ConditionalMixin.of(configuration.name())
                            .option(config, field.getName());
                    for (MixinConfiguration.Dependency dependency : configuration.depends()) {
                        requires(conditional, dependency.modid(), dependency.version(), dependency.reason(),
                                dependency.crash());
                    }
                    conditional.register();
                }
                var legacy = field.getAnnotation(zone.rong.mixinbooter.util.MixinConfiguration.class);
                if (legacy != null) {
                    ConditionalMixin conditional = ConditionalMixin.of(legacy.name()).option(config, field.getName());
                    for (var dependency : legacy.depends()) {
                        requires(conditional, dependency.modid(), dependency.version(), dependency.reason(),
                                dependency.crash());
                    }
                    conditional.register();
                }
            }
        }
    }

    private static void requires(ConditionalMixin conditional, String modId, String version, String reason,
            boolean crash) {
        conditional.requires(modId);
        if (!version.isEmpty()) {
            conditional.version(version);
        }
        if (!reason.isEmpty()) {
            conditional.because(reason);
        }
        if (crash) {
            conditional.orCrash();
        } else {
            conditional.orWarn();
        }
    }

    private static void findAndAddMixinMetadata(StringBuilder mixinMetadataBuilder, String className,
            ClassInfo classInfo) {
        Set<IMixinInfo> mixinInfos = classInfo.getMixins();
        if (!mixinInfos.isEmpty()) {
            mixinMetadataBuilder.append(mixinMetadataBuilder.isEmpty() ? "" : "\n");
            mixinMetadataBuilder.append(className.replace('/', '.'));
            mixinMetadataBuilder.append(':');
            for (IMixinInfo mixinInfo : mixinInfos) {
                mixinMetadataBuilder.append("\n\t");
                mixinMetadataBuilder.append(mixinInfo.getClassName());
                mixinMetadataBuilder.append(" (");
                mixinMetadataBuilder.append(mixinInfo.getConfig());
                mixinMetadataBuilder.append(") [");
                mixinMetadataBuilder.append(mixinInfo.getConfig().getCleanSourceId());
                mixinMetadataBuilder.append("]");
            }
        }
    }

    /**
     * @param callback a public static no-argument method on {@code owner} that the mixin called once it queued
     */
    private record LateBootstrapper(String mixin, List<String> configs, String owner, String callback) { }

}
