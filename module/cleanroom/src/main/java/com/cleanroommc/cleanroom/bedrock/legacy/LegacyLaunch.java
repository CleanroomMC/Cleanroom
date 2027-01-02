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

import com.cleanroommc.cleanmix.CleanMixHooks;
import com.cleanroommc.cleanroom.boot.GameLoader;
import com.cleanroommc.cleanroom.boot.Primers;
import com.cleanroommc.cleanroom.boot.args.LaunchContext;
import com.cleanroommc.cleanroom.boot.bedrock.DeclaredPrimer;
import com.cleanroommc.cleanroom.boot.bedrock.Facets;
import com.cleanroommc.cleanroom.boot.bedrock.ManifestKeys;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor;
import com.cleanroommc.cleanroom.boot.bedrock.Source;
import com.cleanroommc.cleanroom.boot.bedrock.SourceFiles;
import com.cleanroommc.cleanroom.boot.bedrock.SourceScan;
import com.cleanroommc.cleanroom.boot.cleanmix.CleanMixService;
import com.cleanroommc.cleanroom.boot.transform.ByteTransformer;
import com.cleanroommc.cleanroom.boot.util.LaunchProgress;
import com.cleanroommc.cleanroom.compatibility.JavaCompatibilityModule;
import com.cleanroommc.cleanroom.compute.ComputeConfig;
import com.cleanroommc.cleanroom.config.ClientConfig;
import com.cleanroommc.cleanroom.config.CompatibilityConfig;
import com.cleanroommc.cleanroom.config.FixesConfig;
import com.cleanroommc.cleanroom.event.legacy.EventGetters;
import com.cleanroommc.cleanroom.label.legacy.LabelCallSites;
import com.cleanroommc.cleanroom.mod.ModLoading;
import com.cleanroommc.cleanroom.mod.Mods;
import com.cleanroommc.cleanroom.util.Blackboard;
import com.cleanroommc.cleanroom.util.CleanroomEnvironment;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import zone.rong.imaginebreaker.Index;

import org.apache.logging.log4j.LogManager;
import org.jspecify.annotations.Nullable;

import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.Mixins;
import org.spongepowered.asm.obfuscation.mapping.remap.CleanroomRemapper;
import org.spongepowered.asm.service.MixinService;

import net.minecraft.launchwrapper.IClassTransformer;
import net.minecraft.launchwrapper.ITweaker;
import net.minecraft.launchwrapper.Launch;
import net.minecraftforge.common.ForgeVersion;
import net.minecraftforge.common.config.ConfigManager;
import net.minecraftforge.fml.common.Loader;
import net.minecraftforge.fml.common.TracingPrintStream;
import net.minecraftforge.fml.common.asm.transformers.AccessTransformer;
import net.minecraftforge.fml.common.asm.transformers.ModAccessTransformer;
import net.minecraftforge.fml.common.asm.transformers.deobf.FMLDeobfuscatingRemapper;
import net.minecraftforge.fml.relauncher.CoreModManager;
import net.minecraftforge.fml.relauncher.CoreModManager.FMLPluginWrapper;
import net.minecraftforge.fml.relauncher.FMLInjectionData;
import net.minecraftforge.fml.relauncher.IFMLCallHook;
import net.minecraftforge.fml.relauncher.IFMLLoadingPlugin;

import java.io.File;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Forge's coremod and tweaker launch on the game loader, in place of LaunchWrapper, {@code FMLTweaker} and {@code CoreModManager}.
 * {@code Boot} calls {@link #launch} and runs the main class it returns.
 */
public final class LegacyLaunch {

    /**
     * TickCentral swaps LaunchClassLoader's transformer list for one that keeps these after every other transformer,
     * Mixin included, so they wrap tick methods other coremods have already patched.
     */
    private static final Set<String> LAST_TRANSFORMERS = Set.of(
            "com.github.terminatornl.tickcentral.asm.BlockTransformer",
            "com.github.terminatornl.tickcentral.asm.ITickableTransformer",
            "com.github.terminatornl.tickcentral.asm.EntityTransformer",
            "com.github.terminatornl.tickcentral.asm.HubAPITransformer");
    // One launch per JVM, and CoreModManager answers from them
    private static final List<FMLPluginWrapper> plugins = new ArrayList<>();
    private static final List<String> accessTransformers = new ArrayList<>();

    private final GameLoader loader;
    private final Primers primers;
    private final File home;
    private final boolean deobfuscated = CleanroomEnvironment.isDeobfuscated();
    private final @Nullable File assetsDir;
    private final @Nullable String version;
    private final List<String> options;
    private final Set<String> constructed = new HashSet<>();
    private final List<String> tweakClasses = new ArrayList<>();
    private final List<ITweaker> tweaks = new ArrayList<>();
    private final Set<String> visited = new HashSet<>();

    private LegacyLaunch(LaunchContext launch, GameLoader loader, Primers primers) {
        this.loader = loader;
        this.primers = primers;
        this.home = launch.gameDir().toFile();
        String assetsDir = launch.arguments().value("assetsDir");
        this.assetsDir = assetsDir == null ? null : new File(assetsDir);
        this.version = launch.arguments().value("version");
        // Tweakers receive this list, as LaunchWrapper's, and may change it
        this.options = new ArrayList<>(launch.options());
    }

    /**
     * @return the game's main class and its arguments
     */
    public static Map.Entry<String, String[]> launch(LaunchContext launch, GameLoader loader, Primers primers) {
        return new LegacyLaunch(launch, loader, primers).run(launch.tweakClasses());
    }

    /**
     * Forge's {@code LibraryManager.gatherLegacyCanidates}, the mods and the jars they nest, in Bedrock's order.
     */
    public static List<File> modFiles() {
        List<File> files = new ArrayList<>();
        for (SourceScan scan : ((GameLoader) Launch.classLoader).index().sources()) {
            Source.Origin origin = scan.source().origin();
            if (origin == Source.Origin.MOD || origin == Source.Origin.NESTED) {
                files.add(scan.source().path().toFile());
            }
        }
        return files;
    }

    /**
     * Whether a coremod of this class constructed, as Forge's {@code CoreModManager.isCoreModLoaded}.
     */
    public static boolean coremodLoaded(String className) {
        return plugins.stream().anyMatch(plugin -> plugin.coreModInstance.getClass().getName().equals(className));
    }

    /**
     * The access transformer classes the coremods named.
     */
    public static List<String> accessTransformers() {
        return Collections.unmodifiableList(accessTransformers);
    }

    private static List<String> list(String property) {
        return Arrays.stream(System.getProperty(property, "").split(","))
                .map(String::trim)
                .filter(value -> !value.isEmpty())
                .toList();
    }

    private static boolean transformsItself(Class<?> rule) {
        try {
            return rule.getMethod("transform", String.class, String.class, byte[].class).getDeclaringClass()
                    != AccessTransformer.class;
        } catch (NoSuchMethodException e) {
            throw new AssertionError("Every AccessTransformer has transform", e);
        }
    }

    private Map.Entry<String, String[]> run(List<String> named) {
        LaunchProgress.stage(LaunchProgress.Stage.COREMODS);
        Launch.assetsDir = assetsDir;
        Blackboard.Key<List<String>> pending = Blackboard.legacy("TweakClasses", List.class);
        tweakClasses.addAll(pending.require());
        pending.set(tweakClasses);
        Blackboard.<List<ITweaker>>legacy("Tweaks", List.class).set(tweaks);
        Blackboard.<Boolean>legacy("fml.deobfuscatedEnvironment", Boolean.class).set(deobfuscated);

        String primaryName = named.isEmpty() ? BedrockClient.class.getName() : named.getFirst();
        if (!(newInstance(primaryName) instanceof BedrockClient primary)) {
            throw new IllegalStateException("The primary tweaker " + primaryName + " isn't "
                            + BedrockClient.class.getName() + " or " + BedrockServer.class.getName());
        }
        visited.add(primaryName);
        tweaks.add(primary);
        primary.acceptOptions(options, home, assetsDir, version);

        setup();
        named.stream().skip(1).forEach(name -> cascade(name, 0));
        construct();
        earlyMixins();
        pass();
        loader.legacySlot(ByteTransformer.Band.AFTER_MIXIN, 0);

        List<String> arguments = new ArrayList<>();
        for (ITweaker tweaker : tweaks) {
            arguments.addAll(List.of(tweaker.getLaunchArguments()));
        }
        return Map.entry(primary.getLaunchTarget(), arguments.toArray(String[]::new));
    }

    private void setup() {
        ConfigManager.register(ClientConfig.class);
        ConfigManager.register(CompatibilityConfig.class);
        ConfigManager.register(FixesConfig.class);
        ConfigManager.register(ComputeConfig.class);
        loader.legacyVerdicts(Verdicts.load(loader.index(), home.toPath()));
        JavaCompatibilityModule.install(loader);
        loader.register(EventGetters.TRANSFORMER);
        loader.register(LabelCallSites.TRANSFORMER);
        System.setOut(new TracingPrintStream(LogManager.getLogger("STDOUT"), System.out));
        System.setErr(new TracingPrintStream(LogManager.getLogger("STDERR"), System.err));
        CleanroomLog.bedrock()
                .info("Forge Mod Loader version {}.{}.{}.{} for Minecraft {} loading", ForgeVersion.majorVersion,
                        ForgeVersion.minorVersion, ForgeVersion.revisionVersion, ForgeVersion.buildVersion,
                        ForgeVersion.mcVersion);
        CleanroomLog.bedrock().info("Cleanroom version {}", Mods.get("cleanroom").version());
        MixinEnvironment.getDefaultEnvironment()
                .getRemappers()
                .add(new CleanroomRemapper<>(FMLDeobfuscatingRemapper.INSTANCE));
        CleanMixService.resolveSourceIds(source -> {
            ModDescriptor mod = loader.index().owner(loader.index().source(Path.of(source)));
            return mod == null ? null : mod.id();
        });
    }

    /**
     * Constructs every plugin in one pass. A transformer a plugin registers from its constructor runs first, on the patched stored bytes.
     */
    private void construct() {
        loader.legacySlot(ByteTransformer.Band.BEFORE_MIXIN, Integer.MIN_VALUE);
        for (String root : Primers.FORGE_PLUGINS) {
            construct(root, location(root));
        }
        // `fml.coreMods.load` is Forge's name, which dev setups and launch scripts still pass
        for (String property : List.of("cleanroom.bedrock.coremods", "fml.coreMods.load")) {
            for (String plugin : list(property)) {
                construct(plugin, null);
            }
        }
        for (String tweaker : list("cleanroom.bedrock.tweakers")) {
            cascade(tweaker, 0);
        }
        Obj2ObjMap<Source, CoremodCandidate> plans = CoremodCandidate.decide(loader.index().sources(),
                loader.index().mods()::skipped);
        for (SourceScan scan : loader.index().sources()) {
            CoremodCandidate plan = plans.get(scan.source());
            if (plan.skipped()) {
                continue;
            }
            File file = scan.source().path().toFile();
            String bansoukou = scan.manifest().get(ManifestKeys.BANSOUKOU);
            if (bansoukou != null && scan.toolRan()) {
                // Bedrock ran Bansoukou on a throwaway loader, and this copy's plugin must not run its Forge path
                try {
                    Class.forName(bansoukou, true, loader).getField("ran").setBoolean(null, true);
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException("Could not mark Bansoukou as run", e);
                }
            }
            Map<String, String> ats = scan.facet(Facets.ACCESS_TRANSFORMERS);
            if (ats != null) {
                Map<String, String> named = new HashMap<>();
                ats.forEach((name, rules) -> named.put(file.getPath() + "!" + name, rules));
                ModAccessTransformer.addEmbedded(named);
            }
            if (plan.tweaker() != null || plan.plugin() != null) {
                (scan.manifest().containsKey(ManifestKeys.CORE_PLUGIN_HOLDS_MOD)
                        ? CoreModManager.getReparseableCoremods()
                        : CoreModManager.getIgnoredMods()).add(file.getName());
            }
            if (plan.tweaker() != null) {
                CleanroomLog.bedrock().info("{} names the tweaker {}", file.getName(), plan.tweaker());
                cascade(plan.tweaker(), plan.tweakOrder());
            }
            if (plan.plugin() != null) {
                // `anatawa12`'s Jar-in-Jar lists several plugins
                for (String plugin : plan.plugin().split(";")) {
                    construct(plugin.strip(), file);
                }
            }
        }
    }

    private void construct(String className, @Nullable File location) {
        if (!constructed.add(className)) {
            return;
        }
        if (cancelled("coremod", className)) {
            return;
        }
        String name = className.substring(className.lastIndexOf('.') + 1);
        LaunchProgress.detail(name);
        try {
            loader.addTransformerExclusion(className, className, true);
            Class<?> type = Class.forName(className, true, loader);
            IFMLLoadingPlugin.Name named = type.getAnnotation(IFMLLoadingPlugin.Name.class);
            if (named != null && !named.value().isEmpty()) {
                name = named.value();
            }
            IFMLLoadingPlugin.MCVersion mcVersion = type.getAnnotation(IFMLLoadingPlugin.MCVersion.class);
            if (mcVersion != null
                    && !mcVersion.value().isEmpty()
                    && !mcVersion.value().equals(ForgeVersion.mcVersion)) {
                CleanroomLog.bedrock()
                        .error("Coremod {} wants Minecraft {} and Minecraft is {}, so it won't load", className,
                                mcVersion.value(), ForgeVersion.mcVersion);
                return;
            }
            IFMLLoadingPlugin.TransformerExclusions exclusions = type.getAnnotation(IFMLLoadingPlugin.TransformerExclusions.class);
            if (exclusions != null) {
                for (String exclusion : exclusions.value()) {
                    loader.addTransformerExclusion(exclusion, className, false);
                }
            }
            IFMLLoadingPlugin.SortingIndex index = type.getAnnotation(IFMLLoadingPlugin.SortingIndex.class);
            IFMLLoadingPlugin.DependsOn dependsOn = type.getAnnotation(IFMLLoadingPlugin.DependsOn.class);
            IFMLLoadingPlugin plugin = (IFMLLoadingPlugin) type.getConstructor().newInstance();
            String accessTransformer = plugin.getAccessTransformerClass();
            if (accessTransformer != null) {
                // Fusion gives the internal name, with slashes
                accessTransformers.add(accessTransformer.replace('/', '.'));
            }
            plugins.add(new FMLPluginWrapper(name, plugin, location, index == null ? 0 : index.value(),
                    dependsOn == null ? new String[0] : dependsOn.value()));
        } catch (ReflectiveOperationException | ClassCastException | LinkageError e) {
            CleanroomLog.bedrock().error("Coremod {} ({}) failed to construct", name, className, e);
        }
    }

    private void earlyMixins() {
        CleanMixHooks.loadMixinBooterEarlyMixins(plugins.stream().map(plugin -> plugin.coreModInstance).toList());
        // `crl.dev.mixin` is the older name, which the buildscripts of Forge mods still pass
        for (String property : List.of("cleanroom.bedrock.mixins", "crl.dev.mixin")) {
            for (String config : list(property)) {
                Mixins.addConfiguration(config);
            }
        }
    }

    /**
     * Runs the plugins, the rename and the cascaded tweakers sorted by order, as LaunchWrapper's rounds did.
     * A transformer registered in a step takes that step's slot. Tweakers cascaded during a round run in the next.
     * Legacy primers join the first round, next to the coremods they name.
     */
    private void pass() {
        List<Step> steps = tweakers();
        for (FMLPluginWrapper plugin : plugins) {
            steps.add(new Step(plugin.sortIndex, plugin.coreModInstance.getClass().getName(), () -> inject(plugin)));
        }
        steps.add(new Step(GameLoader.RENAME_ORDER, null, this::rename));
        steps.sort(Comparator.comparingInt(Step::order));
        steps = withPrimers(steps);
        while (!steps.isEmpty()) {
            int done = 0;
            for (Step step : steps) {
                if (step.plugin() != null) {
                    LaunchProgress.detail(step.plugin().substring(step.plugin().lastIndexOf('.') + 1));
                }
                LaunchProgress.progress(done++, steps.size());
                loader.legacySlot(ByteTransformer.Band.BEFORE_MIXIN, step.order());
                step.run().run();
            }
            steps = tweakers();
            steps.sort(Comparator.comparingInt(Step::order));
        }
    }

    private List<Step> withPrimers(List<Step> steps) {
        List<DeclaredPrimer.Placed> placed = DeclaredPrimer.place(primers.legacy(),
                steps.stream().map(Step::plugin).toList());
        List<Step> out = new ArrayList<>(steps.size() + placed.size());
        int next = 0;
        for (int i = 0; i <= steps.size(); i++) {
            while (next < placed.size() && placed.get(next).position() == i) {
                DeclaredPrimer.Placed primer = placed.get(next++);
                out.add(new Step(steps.get(primer.slot()).order(), null, () -> primers.start(primer.primer())));
            }
            if (i < steps.size()) {
                out.add(steps.get(i));
            }
        }
        return out;
    }

    private void cascade(String tweaker, int order) {
        tweakClasses.add(tweaker);
        TweakSorting.INSTANCE.cascade(tweaker, order);
    }

    /**
     * Constructs the tweakers cascaded since the last call. Mixin's tweaker only marks a Mixin container, so it never runs.
     */
    private List<Step> tweakers() {
        List<String> names = new ArrayList<>(tweakClasses);
        tweakClasses.clear();
        List<ITweaker> fresh = new ArrayList<>();
        for (String name : names) {
            if (name.equals(ManifestKeys.MIXIN_TWEAKER) || !visited.add(name)) {
                continue;
            }
            // LaunchWrapper excluded a tweaker's package, so its transformers can call helpers there from any class
            int dot = name.lastIndexOf('.');
            if (dot > 0) {
                loader.addTransformerExclusion(name.substring(0, dot + 1), name, false);
            }
            if (!(newInstance(name) instanceof ITweaker tweaker)) {
                throw new IllegalStateException("The tweaker " + name + " isn't an ITweaker");
            }
            fresh.add(tweaker);
            tweaks.add(tweaker);
        }
        List<Step> steps = new ArrayList<>();
        for (ITweaker tweaker : fresh) {
            tweaker.acceptOptions(options, home, assetsDir, version);
            steps.add(new Step(TweakSorting.INSTANCE.order(tweaker.getClass().getName()), null,
                    () -> tweaker.injectIntoClassLoader(loader)));
        }
        return steps;
    }

    private boolean cancelled(String what, String className) {
        String cancelledBy = primers.cancelledBy(className);
        if (cancelledBy == null) {
            return false;
        }
        CleanroomLog.bedrock()
                .info("Skipping the {} {}, which the primer of '{}' cancelled", what, className, cancelledBy);
        return true;
    }

    private void inject(FMLPluginWrapper plugin) {
        IFMLLoadingPlugin instance = plugin.coreModInstance;
        String className = instance.getClass().getName();
        if (cancelled("step of coremod", className)) {
            return;
        }
        primers.injecting(className);
        List<String> registered = new ArrayList<>();
        String[] transformers = instance.getASMTransformerClass();
        if (transformers != null) {
            for (String transformer : transformers) {
                if (LAST_TRANSFORMERS.contains(transformer)) {
                    loader.legacySlot(ByteTransformer.Band.AFTER_MIXIN, Integer.MAX_VALUE);
                    loader.registerTransformer(transformer);
                    loader.legacySlot(ByteTransformer.Band.BEFORE_MIXIN, plugin.sortIndex);
                } else {
                    loader.registerTransformer(transformer);
                }
                registered.add(transformer);
            }
        }
        if (!Primers.FORGE_PLUGINS.contains(className)) {
            CoreModManager.getTransformers()
                    .put(plugin.name + " (" + (plugin.location == null ? "unknown" : plugin.location.getName()) + ")",
                            registered);
        }
        Map<String, Object> data = new HashMap<>();
        data.put("mcLocation", home);
        data.put("coremodList", plugins);
        data.put("runtimeDeobfuscationEnabled", !deobfuscated);
        data.put("coremodLocation", plugin.location);
        instance.injectData(data);
        String setup = instance.getSetupClass();
        if (setup != null) {
            try {
                IFMLCallHook call = (IFMLCallHook) Class.forName(setup, true, loader).getConstructor().newInstance();
                Map<String, Object> callData = new HashMap<>();
                callData.put("runtimeDeobfuscationEnabled", !deobfuscated);
                callData.put("mcLocation", home);
                callData.put("classLoader", loader);
                callData.put("coremodLocation", plugin.location);
                callData.put("deobfuscationFileName", "/deobf_data-" + ForgeVersion.mcVersion + ".tsrg");
                call.injectData(callData);
                call.call();
            } catch (Exception e) {
                throw new IllegalStateException("The setup class " + setup + " of coremod " + plugin.name + " failed",
                        e);
            }
        }
        String container = instance.getModContainerClass();
        if (container != null) {
            FMLInjectionData.containers.add(container);
        }
    }

    private void rename() {
        List<AccessRules> rules = new ArrayList<>();
        for (String name : accessTransformers) {
            Object instance = newInstance(name);
            // A subclass with its own transform changes classes itself, so it runs as a transformer
            if (instance instanceof AccessTransformer rule && !transformsItself(rule.getClass())) {
                rules.add(rule);
            } else {
                loader.registerTransformer((IClassTransformer) instance);
            }
        }
        try {
            rules.add(new ModAccessTransformer());
        } catch (Exception e) {
            throw new IllegalStateException("Could not read the mods' access transformers", e);
        }
        loader.installRename(new RenameStep(deobfuscated, rules));
        ((CleanMixService) MixinService.getService()).transitionToInit();
        // Coremod transformers call Loader, which reaches ModLoading
        // Loading either while one of them runs reenters that transformer, as AE2's does on Loader
        // Both need the rename first
        Index.get().ensureInitialized(Loader.class);
        Index.get().ensureInitialized(ModLoading.class);
    }

    private Object newInstance(String className) {
        try {
            return Class.forName(className, true, loader).getConstructor().newInstance();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Could not construct " + className, e);
        }
    }

    private @Nullable File location(String className) {
        try {
            return new File(SourceFiles.file(Class.forName(className, false, loader)
                            .getProtectionDomain()
                            .getCodeSource()
                            .getLocation()));
        } catch (ClassNotFoundException | URISyntaxException e) {
            return null;
        }
    }

    /**
     * @param plugin the {@code IFMLLoadingPlugin} class the step injects, or null
     */
    private record Step(int order, @Nullable String plugin, Runnable run) { }

}
