/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.mod;

import com.cleanroommc.cleanmix.CleanMixHooks;
import com.cleanroommc.cleanmix.CleanMixModContainer;
import com.cleanroommc.cleanroom.boot.GameLoader;
import com.cleanroommc.cleanroom.boot.bedrock.ClassInfo;
import com.cleanroommc.cleanroom.boot.bedrock.CodeIndex;
import com.cleanroommc.cleanroom.boot.bedrock.DeclaredMods;
import com.cleanroommc.cleanroom.boot.bedrock.Facets;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor;
import com.cleanroommc.cleanroom.boot.bedrock.Source;
import com.cleanroommc.cleanroom.boot.bedrock.SourceIndex;
import com.cleanroommc.cleanroom.boot.bedrock.SourceScan;
import com.cleanroommc.cleanroom.boot.scala.ScalaRuntimes;
import com.cleanroommc.cleanroom.boot.splash.Splash;
import com.cleanroommc.cleanroom.boot.util.Parallelism;
import com.cleanroommc.cleanroom.cache.Instance;
import com.cleanroommc.cleanroom.client.LoadingTracker;
import com.cleanroommc.cleanroom.common.CleanroomContainer;
import com.cleanroommc.cleanroom.common.ConfigAnytimeContainer;
import com.cleanroommc.cleanroom.common.MinecraftMarshals;
import com.cleanroommc.cleanroom.discovery.ForgeAnnotations;
import com.cleanroommc.cleanroom.discovery.IndexedDataTable;
import com.cleanroommc.cleanroom.discovery.ModSource;
import com.cleanroommc.cleanroom.label.Labels;
import com.cleanroommc.cleanroom.language.scala.ScalaContainer;
import com.cleanroommc.cleanroom.mod.forge.ForgeLifecycle;
import com.cleanroommc.cleanroom.strata.StrataLifecycle;
import com.cleanroommc.cleanroom.strata.VanillaRecipes;
import com.cleanroommc.cleanroom.strata.client.AsyncModelLoad;
import com.cleanroommc.cleanroom.strata.event.EventRules;
import com.cleanroommc.cleanroom.unify.Integrations;
import com.cleanroommc.cleanroom.util.CleanroomEnvironment;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.kirino.KirinoCommonCore;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;
import com.cleanroommc.vectra.api.multimap.objs.Obj2ObjMultimap;
import com.cleanroommc.vectra.api.set.objs.ObjSet;
import com.cleanroommc.vectra.api.set.objs.ObjSortedSet;
import zone.rong.mixinbooter.MixinBooterModContainer;

import com.google.common.base.Throwables;
import com.google.common.collect.ArrayListMultimap;
import com.google.common.collect.LinkedHashMultimap;
import com.google.common.collect.ListMultimap;
import com.google.common.collect.SetMultimap;
import org.jspecify.annotations.Nullable;

import org.objectweb.asm.Type;

import net.minecraft.crash.ICrashReportDetail;
import net.minecraft.launchwrapper.Launch;
import net.minecraftforge.classloading.FMLForgePlugin;
import net.minecraftforge.common.ForgeVersion;
import net.minecraftforge.common.capabilities.CapabilityManager;
import net.minecraftforge.common.config.ConfigManager;
import net.minecraftforge.common.crafting.CraftingHelper;
import net.minecraftforge.fml.common.DummyModContainer;
import net.minecraftforge.fml.common.DuplicateModsFoundException;
import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraftforge.fml.common.FMLModContainer;
import net.minecraftforge.fml.common.ICrashCallable;
import net.minecraftforge.fml.common.InjectedModContainer;
import net.minecraftforge.fml.common.LoadController;
import net.minecraftforge.fml.common.Loader;
import net.minecraftforge.fml.common.LoaderException;
import net.minecraftforge.fml.common.LoaderState;
import net.minecraftforge.fml.common.MCPDummyContainer;
import net.minecraftforge.fml.common.MetadataCollection;
import net.minecraftforge.fml.common.MinecraftDummyContainer;
import net.minecraftforge.fml.common.MissingModsException;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.ModAPIManager;
import net.minecraftforge.fml.common.ModClassLoader;
import net.minecraftforge.fml.common.ModContainer;
import net.minecraftforge.fml.common.ModContainerFactory;
import net.minecraftforge.fml.common.ModMetadata;
import net.minecraftforge.fml.common.MultipleModsErrored;
import net.minecraftforge.fml.common.ProgressManager;
import net.minecraftforge.fml.common.ProgressManager.ProgressBar;
import net.minecraftforge.fml.common.WrongMinecraftVersionException;
import net.minecraftforge.fml.common.asm.FMLSanityChecker;
import net.minecraftforge.fml.common.discovery.ASMDataTable;
import net.minecraftforge.fml.common.registry.ItemStackHolderInjector;
import net.minecraftforge.fml.common.toposort.ModSorter;
import net.minecraftforge.fml.common.toposort.ModSortingException;
import net.minecraftforge.fml.common.versioning.ArtifactVersion;
import net.minecraftforge.fml.common.versioning.DefaultArtifactVersion;
import net.minecraftforge.fml.common.versioning.Restriction;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.registries.GameData;
import net.minecraftforge.registries.ObjectHolderRegistry;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.reflect.Constructor;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.stream.Collectors;

/**
 * The sequence Forge's {@code Loader.loadMods}, {@code preinitializeMods} and {@code initializeMods} ran. It builds the
 * loaded list, one container per declared mod plus those coremods inject, and owns the {@link ASMDataTable}.
 * {@link Loader} keeps its members and calls this.
 */
public final class ModLoading {

    private static final String MOD = Mod.class.descriptorString();
    private static final ASMDataTable TABLE = new IndexedDataTable();
    private static final MinecraftDummyContainer MINECRAFT = new MinecraftDummyContainer(ForgeVersion.mcVersion);
    private static final MCPDummyContainer MCP = mcp();

    private static volatile List<ModContainer> mods = List.of();
    private static volatile Map<String, ModContainer> named = Map.of();
    private static volatile Map<String, ModContainer> provided = Map.of();
    private static volatile Map<String, ModContainer> libraries = Map.of();
    private static volatile boolean sorted;
    private static @Nullable ModClassLoader classLoader;
    private static ListMultimap<String, String> reverseDependencies = ArrayListMultimap.create();
    private static @Nullable ProgressBar bar;

    private ModLoading() { }

    public static MinecraftDummyContainer minecraft() {
        return MINECRAFT;
    }

    /**
     * Every container, the sorted active ones first. Empty before {@code LOADING}.
     */
    public static List<ModContainer> mods() {
        return mods;
    }

    /**
     * Containers by mod id, without the ids Cleanroom mods {@code provides}.
     */
    public static Map<String, ModContainer> named() {
        return named;
    }

    /**
     * {@link #named}, or before identification a stand-in for each declared mod with its id, name and version. Late
     * mixin loaders read these at launch, before the containers exist.
     */
    public static Map<String, ModContainer> indexed() {
        if (identified()) {
            return named;
        }
        Obj2ObjOrderedMap<String, ModContainer> out = Obj2ObjMap.linked();
        for (ModDescriptor mod : Mods.all()) {
            ModMetadata meta = new ModMetadata();
            meta.modId = mod.id();
            meta.name = mod.name();
            meta.version = mod.version();
            out.put(mod.id(), new DummyModContainer(meta));
        }
        return Collections.unmodifiableMap(out.asMap());
    }

    /**
     * @param id a mod id, or an id a Cleanroom mod {@code provides}
     */
    public static @Nullable ModContainer container(String id) {
        ModContainer mod = named.get(id);
        return mod != null ? mod : provided.get(id);
    }

    /**
     * The container behind a handle, for Cleanroom's own calls into Forge.
     */
    public static ModContainer container(ModHandle handle) {
        return handle.container;
    }

    /**
     * A class with several container annotations goes by the last one, as in Forge. Only a container type a mod
     * registered takes a {@code ModCandidate}.
     */
    private static @Nullable ModContainer container(ModSource source, ClassInfo type) {
        String className = type.name();
        for (ClassInfo.Annotation annotation : type.annotations().reversed()) {
            Constructor<? extends ModContainer> constructor = ModSource.customContainers
                    ? ModContainerFactory.modTypes.get(Type.getType(annotation.descriptor()))
                    : null;
            if (constructor == null && (ModSource.customContainers || !annotation.descriptor().equals(MOD))) {
                continue;
            }
            CleanroomLog.mods().debug("Identified a mod of type {} ({}) - loading", annotation.name(), className);
            try {
                ModContainer mod = constructor == null || constructor.getDeclaringClass() == FMLModContainer.class
                        ? new FMLModContainer(className, source, ForgeAnnotations.values(annotation))
                        : constructor.newInstance(className, source.candidate(), ForgeAnnotations.values(annotation));
                if (mod.shouldLoadInEnvironment()) {
                    return mod;
                }
                CleanroomLog.mods().debug("Skipping mod {}, container opted to not load.", className);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                CleanroomLog.mods().error("Unable to construct {} container", annotation.name(), e);
            }
            return null;
        }
        return null;
    }

    /**
     * The library's container, or the container of the mod that is the library.
     *
     * @param key a Maven key
     */
    public static @Nullable ModContainer library(String key) {
        return libraries.get(key);
    }

    /**
     * Library containers by Maven key, with the mods that are libraries too.
     */
    public static Map<String, ModContainer> libraries() {
        return libraries;
    }

    public static ModHandle handle(ModContainer mod) {
        return Mods.handle(mod);
    }

    /**
     * Whether the containers exist, so the loaded list answers instead of the declared one.
     */
    public static boolean identified() {
        return !named.isEmpty();
    }

    /**
     * Whether the loaded list holds its final order.
     */
    public static boolean sorted() {
        return sorted;
    }

    public static ASMDataTable table() {
        return TABLE;
    }

    /**
     * The descriptor {@link Mods} answers for the container.
     */
    public static ModDescriptor descriptor(ModContainer mod) {
        return Mods.descriptor(mod);
    }

    public static ListMultimap<String, String> reverseDependencies() {
        return reverseDependencies;
    }

    public static synchronized ModClassLoader classLoader() {
        if (classLoader == null) {
            classLoader = new ModClassLoader(ModLoading.class.getClassLoader());
        }
        return classLoader;
    }

    /**
     * Identification, the checks and the order.
     *
     * @param injected the containers {@code FMLInjectionData} and coremods name, by class
     */
    public static void identifyMods(List<String> injected) {
        bar = ProgressManager.push("Loading", 7);
        LoadingTracker.beginPhase(LoadingTracker.Phase.CONSTRUCTING);
        bar.step("Constructing Mods");
        directories();
        ForgeLifecycle lifecycle = lifecycle();
        List<ModContainer> identified = identify(injected);
        index(identified);
        CleanroomLog.mods()
                .info("Forge Mod Loader has identified {} mod{} to load", identified.size(),
                        identified.size() != 1 ? "s" : "");
        ModAPIManager.INSTANCE.manageAPI(classLoader(), TABLE);
        lifecycle.buildModList();
        sort(MINECRAFT, lifecycle);
        ModAPIManager.INSTANCE.cleanupAPIContainers(lifecycle.active());
        List<ModContainer> all = new ArrayList<>(mods);
        ModAPIManager.INSTANCE.cleanupAPIContainers(all);
        mods = Collections.unmodifiableList(all);
        for (ModContainer mod : lifecycle.active()) {
            classLoader().addFile(mod.getSource());
        }
    }

    /**
     * Constructs the identified mods, ending in {@code PREINITIALIZATION}.
     */
    public static void constructMods() {
        ForgeLifecycle lifecycle = lifecycle();
        CleanMixHooks.loadMixinBooterLateMixins();
        // After the late loaders, since the marshals load Forge classes their mixins may target
        MinecraftMarshals.init();
        ConfigManager.loadData(TABLE);
        // Every mixin connector has run by now
        CleanMixHooks.flushCrashes();
        preloadCrashClasses();
        lifecycle.run(LaunchPasses.SETUP, classLoader());
        validateMilestones(lifecycle.active());
        MarshalRegistryEvent.post();
        for (ModContainer mod : lifecycle.active()) {
            if (mod.getMetadata() == null) {
                CleanroomLog.mods().warn("{} missing it's ModMetadata.", mod.getModId());
            }
        }
    }

    public static void preinitializeMods() {
        ForgeLifecycle lifecycle = lifecycle();
        if (lifecycle.state() != LoaderState.PREINITIALIZATION) {
            CleanroomLog.mods().warn("There were errors previously. Not beginning mod initialization phase");
            return;
        }
        LoadingTracker.beginPhase(LoadingTracker.Phase.PREINIT);
        bar.step("Initializing mods Phase 1");
        GameData.fireCreateRegistryEvents();
        ObjectHolderRegistry.INSTANCE.findObjectHolders(TABLE);
        ItemStackHolderInjector.INSTANCE.findHolders(TABLE);
        CapabilityManager.INSTANCE.injectCapabilities(TABLE);
        lifecycle.run(Milestone.MODS, null);
        GameData.fireRegistryEvents(rl -> !rl.equals(GameData.RECIPES));
        FMLCommonHandler.instance().fireSidedRegistryEvents();
        ObjectHolderRegistry.INSTANCE.applyObjectHolders();
        ItemStackHolderInjector.INSTANCE.inject();
        StrataLifecycle.setup();
        Integrations.setup();
        lifecycle.earlyRegistriesFired();
        bar.step("Initializing Minecraft Engine");
    }

    public static void initializeMods() {
        ForgeLifecycle lifecycle = lifecycle();
        LoadingTracker.beginPhase(LoadingTracker.Phase.INIT);
        bar.step("Initializing mods Phase 2");
        CraftingHelper.loadRecipes(false);
        lifecycle.run(Milestone.OBJECTS, null);
        Integrations.initialized();
        LoadingTracker.beginPhase(LoadingTracker.Phase.POSTINIT);
        bar.step("Initializing mods Phase 3");
        lifecycle.run(LaunchPasses.MESSAGES, null);
        ItemStackHolderInjector.INSTANCE.inject();
        lifecycle.run(LaunchPasses.LATE_AMEND, null);
        LoadingTracker.beginPhase(LoadingTracker.Phase.AVAILABLE);
        bar.step("Finishing up");
        if (FMLCommonHandler.instance().getSide().isClient()) {
            AsyncModelLoad.join();
        }
        lifecycle.run(Milestone.LOADED, null);
        // OreRegisterEvent listeners the settle posts to may still register ores
        Labels.settle();
        loaded();
        VanillaRecipes.settle();
        Integrations.loaded();
        GameData.freezeData();
        CleanroomLog.mods()
                .info("Forge Mod Loader has successfully loaded {} mod{}", mods.size(), mods.size() == 1 ? "" : "s");
        LoadingTracker.beginPhase(LoadingTracker.Phase.FINISHING);
        bar.step("Completing Minecraft initialization");
    }

    public static void loadingComplete() {
        ProgressManager.pop(bar);
        bar = null;
    }

    /**
     * A single dummy mod answers every query, for Forge's registry tests.
     */
    public static void setupTestHarness(ModContainer... containers) {
        ForgeLifecycle lifecycle = fresh();
        index(List.of(containers));
        ObjectHolderRegistry.INSTANCE.findObjectHolders(new ASMDataTable());
        lifecycle.setActive(containers[0]);
    }

    /**
     * Logs the mods the peer lacks and lets the connection go ahead.
     */
    public static boolean checkRemoteModList(Map<String, String> remote, Side side) {
        Set<String> missing = new HashSet<>(named.keySet());
        missing.removeAll(remote.keySet());
        if (!missing.isEmpty()) {
            CleanroomLog.mods().info("Attempting connection with missing mods {} at {}", missing, side);
        }
        return true;
    }

    /**
     * The mods of one source, in class order. A Cleanroom mod or a stratum is its descriptor, whose {@code @Mod} classes
     * are ignored.
     */
    public static List<ModContainer> containers(ModSource source, SourceScan scan) {
        ModDescriptor descriptor = scan.facet(Facets.MOD);
        if (descriptor != null) {
            SourceIndex index = SourceIndex.current();
            ModDescriptor mod = descriptor.withTamper(scan.tamper(index.development()));
            return List.of(LibraryContainer.library(mod)
                            ? new LibraryContainer(mod, source.file(), index.mods().requesters(mod.id()))
                            : new CleanroomModContainer(mod, source));
        }
        byte[] info = scan.facet(Facets.FORGE_METADATA);
        MetadataCollection metadata = MetadataCollection.from(info == null ? null : new ByteArrayInputStream(info),
                info == null ? "" : source.file().getName());
        CodeIndex code = scan.code();
        BitSet annotated = new BitSet();
        if (ModSource.customContainers) {
            ModContainerFactory.modTypes.keySet().forEach(type -> annotated.or(code.annotatedBy(type.getDescriptor())));
        } else {
            annotated.or(code.annotatedBy(MOD));
        }
        List<ModContainer> out = new ArrayList<>();
        annotated.stream().mapToObj(code::info).filter(Objects::nonNull).forEach(type -> {
            ModContainer mod = ForgeAnnotations.recorded(type.internalName()) ? container(source, type) : null;
            if (mod != null) {
                mod.bindMetadata(metadata);
                mod.setClassVersion(type.header().minor() << 16 | type.header().major());
                out.add(mod);
            }
        });
        return out;
    }

    /**
     * Forge's requirement checks and {@link ModSorter}, whose order registry ids depend on.
     */
    static void sort(ModContainer minecraft, ForgeLifecycle lifecycle) {
        List<ModContainer> active = lifecycle.active();
        List<WrongMinecraftVersionException> wrongMinecraft = new ArrayList<>();
        List<MissingModsException> missing = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        Obj2ObjMap<String, ArtifactVersion> versions = Obj2ObjMap.create();
        for (ModContainer mod : active) {
            versions.put(mod.getModId(), mod.getProcessedVersion());
        }
        for (ModContainer api : ModAPIManager.INSTANCE.getAPIList()) {
            versions.put(api.getModId(), api.getProcessedVersion());
        }
        ModHooks.checkConflicts(active, versions);
        // Libraries take no bus, so only requirements see them
        Obj2ObjMap<String, ArtifactVersion> known = Obj2ObjMap.create(versions.size());
        known.putAll(versions);
        libraries.forEach((key, mod) -> known.putIfAbsent(key, new DefaultArtifactVersion(key, mod.getVersion())));
        Obj2ObjMultimap<String, String> requirements = Obj2ObjMultimap.list();
        for (ModContainer mod : active) {
            if (!mod.acceptableMinecraftVersionRange().containsVersion(minecraft.getProcessedVersion())) {
                WrongMinecraftVersionException wrong = new WrongMinecraftVersionException(mod,
                        "Minecraft " + ForgeVersion.mcVersion);
                CleanroomLog.mods().error(wrong.getMessage());
                wrongMinecraft.add(wrong);
                problems.add(problem(mod, " runs on Minecraft " + mod.acceptableMinecraftVersionRange() + " only"));
                continue;
            }
            ObjSet<String> requiredIds = ObjSet.create();
            mod.getRequirements().forEach(required -> requiredIds.add(required.getLabel()));
            requiredIds.forEach(required -> requirements.put(mod.getModId(), required));
            Set<ArtifactVersion> all = new HashSet<>();
            all.addAll(mod.getDependants());
            all.addAll(mod.getDependencies());
            all.addAll(mod.getRequirements());
            MissingModsException exception = new MissingModsException(mod.getModId(), mod.getName());
            for (ArtifactVersion accepted : all) {
                boolean required = requiredIds.contains(accepted.getLabel());
                ArtifactVersion present = known.get(accepted.getLabel());
                if (required || present != null) {
                    if (present == null || !accepted.containsVersion(present) && !newerBuiltIn(accepted, present)) {
                        exception.addMissingMod(accepted, present, required);
                        String range = accepted.getRangeString();
                        String wanted = accepted.getLabel() + (range.equals("any") ? "" : " " + range);
                        problems.add(problem(mod,
                                present == null
                                        ? " needs " + wanted + ", which is missing"
                                        : (required ? " needs " + wanted : " works with " + wanted + " only") + ", and "
                                                + present.getVersionString() + " is installed"));
                    }
                }
            }
            if (!exception.getMissingModInfos().isEmpty()) {
                CleanroomLog.mods().error(exception.toString());
                missing.add(exception);
            }
        }
        if (!problems.isEmpty()) {
            report(problems);
        }
        if (missing.size() == 1 && wrongMinecraft.isEmpty()) {
            throw missing.getFirst();
        }
        if (wrongMinecraft.size() == 1 && missing.isEmpty()) {
            throw wrongMinecraft.getFirst();
        }
        if (!missing.isEmpty() || !wrongMinecraft.isEmpty()) {
            throw new MultipleModsErrored(wrongMinecraft, missing);
        }
        ListMultimap<String, String> reverse = ArrayListMultimap.create();
        requirements.forEach((mod, required) -> reverse.put(required, mod));
        reverseDependencies = reverse;
        Map<String, ModContainer> lookup = new HashMap<>();
        for (ModContainer mod : active) {
            lookup.put(mod.getModId(), mod);
        }
        provided.forEach((id, mod) -> {
            if (active.contains(mod)) {
                lookup.putIfAbsent(id, mod);
            }
        });
        List<ModContainer> order;
        try {
            order = new ModSorter(active, lookup).sort();
        } catch (ModSortingException e) {
            ModSortingException.SortingExceptionData<ModContainer> cycle = e.getExceptionData();
            CleanroomLog.mods()
                    .error("A dependency cycle was detected in the input mod set so an ordering cannot be "
                                    + "determined. The cycle involves {}",
                            cycle.getVisitedNodes());
            report(List.of(cycle.getVisitedNodes().stream().map(ModContainer::getName).collect(Collectors.joining(", "))
                            + " ask to load after each other in a loop, so none of them can load first. Update or "
                            + "remove one of them"));
            throw e;
        }
        lifecycle.sorted(order);
        List<ModContainer> all = new ArrayList<>(order);
        mods.stream().filter(mod -> !order.contains(mod)).forEach(all::add);
        mods = Collections.unmodifiableList(all);
        sorted = true;
    }

    /**
     * Defines every crash report detail and callable in the table, and the mod list table, so a crash report can be
     * written when no more classes can load.
     */
    private static void preloadCrashClasses() {
        ObjSortedSet<String> names = ObjSet.tree();
        for (Class<?> type : List.of(ICrashReportDetail.class, ICrashCallable.class)) {
            TABLE.getAll(type).forEach(data -> names.add(data.getClassName().replace('/', '.')));
        }
        for (String name : List.of("TextTable", "TextTable$Column", "TextTable$Row", "TextTable$Alignment")) {
            names.add("net.minecraftforge.common.util." + name);
        }
        CleanroomLog.mods().debug("Preloading the crash report classes {}", names);
        for (String name : names) {
            try {
                Class.forName(name, false, ModLoading.class.getClassLoader());
            } catch (ClassNotFoundException e) {
                CleanroomLog.mods().error("Could not find the crash report class {}", name, e);
            }
        }
    }

    private static void loaded() {
        EventRules.report();
        Zones.loaded();
        Instance instance = Instance.current();
        GameLoader loader = (GameLoader) Launch.classLoader;
        instance.loaded();
        loader.persist(false);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                    try {
                        instance.exited();
                    } finally {
                        loader.persist(true);
                    }
                },
                "cleanroom-mods-instance-exit-0"));
    }

    /**
     * Checks each listened milestone against the payload its declaring mod gave it.
     */
    private static void validateMilestones(List<ModContainer> active) {
        Map<Identifier, Milestone<?>> declarations = new HashMap<>();
        for (ModContainer mod : active) {
            if (mod instanceof CleanroomModContainer container) {
                container.collectMilestones(declarations);
            }
        }
        for (ModContainer mod : active) {
            if (mod instanceof CleanroomModContainer container) {
                try {
                    container.validateMilestones(declarations);
                } catch (IllegalArgumentException e) {
                    throw lifecycle().errorOccurred(mod, e);
                }
            }
        }
    }

    private static ForgeLifecycle lifecycle() {
        ForgeLifecycle lifecycle = ForgeLifecycle.current();
        return lifecycle != null ? lifecycle : fresh();
    }

    /**
     * The shell creates the lifecycle, so mods keep receiving a {@link LoadController}.
     */
    private static ForgeLifecycle fresh() {
        new LoadController(Loader.instance());
        return Objects.requireNonNull(ForgeLifecycle.current());
    }

    private static MCPDummyContainer mcp() {
        try (InputStream stream = ModLoading.class.getResourceAsStream("/mcpmod.info")) {
            return new MCPDummyContainer(MetadataCollection.from(stream, "MCP").getMetadataForId("mcp", null));
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read mcpmod.info", e);
        }
    }

    private static void directories() {
        try {
            Files.createDirectories(CleanroomEnvironment.modsDirectory());
            Files.createDirectories(CleanroomEnvironment.configDirectory());
        } catch (IOException e) {
            throw new UncheckedIOException("Could not create the mods and config directories", e);
        }
    }

    private static void index(List<ModContainer> identified) {
        SetMultimap<ModContainer, File> duplicates = LinkedHashMultimap.create();
        Obj2ObjOrderedMap<String, ModContainer> byId = Obj2ObjMap.linked();
        Obj2ObjOrderedMap<String, ModContainer> byKey = Obj2ObjMap.linked();
        for (ModContainer mod : identified) {
            if (mod instanceof LibraryContainer && DeclaredMods.isMavenKey(mod.getModId())) {
                byKey.put(mod.getModId(), mod);
                continue;
            }
            ModContainer kept = byId.putIfAbsent(mod.getModId(), mod);
            if (kept != null) {
                CleanroomLog.mods().error("Found a duplicate mod {} at {}", mod.getModId(), mod.getSource());
                duplicates.put(kept, kept.getSource());
                duplicates.put(kept, mod.getSource());
            }
        }
        if (!duplicates.isEmpty()) {
            throw new DuplicateModsFoundException(duplicates);
        }
        SourceIndex index = SourceIndex.current();
        if (index != null) {
            index.mods().libraries().forEach((key, library) -> {
                ModContainer mod = byId.get(library.id());
                if (!library.id().equals(key) && mod != null) {
                    byKey.putIfAbsent(key, mod);
                }
            });
        }
        Map<String, ModContainer> provides = new HashMap<>();
        for (ModContainer mod : identified) {
            ModHooks.provides(mod).forEach(id -> {
                if (!byId.containsKey(id) && !DeclaredMods.isMavenKey(id)) {
                    provides.putIfAbsent(id, mod);
                }
            });
        }
        // `mcmod.info`'s parent, for a mod its parent doesn't nest
        for (ModContainer mod : identified) {
            ModMetadata meta = mod.getMetadata();
            ModContainer parent = meta == null || meta.parentMod != null || meta.parent == null
                    ? null
                    : byId.getOrDefault(meta.parent, byKey.get(meta.parent));
            if (parent != null && parent != mod && parent.getMetadata() != null) {
                meta.parentMod = parent;
                parent.getMetadata().childMods.add(mod);
            }
            // A library's first requester is its parent above, the others list it as a child too
            if (mod instanceof LibraryContainer library) {
                library.requesters()
                        .stream()
                        .skip(1)
                        .map(id -> byId.getOrDefault(id, byKey.get(id)))
                        .forEach(requester -> {
                            if (requester != null && requester.getMetadata() != null) {
                                requester.getMetadata().childMods.add(mod);
                            }
                        });
            }
        }
        mods = Collections.unmodifiableList(identified);
        named = Collections.unmodifiableMap(byId.asMap());
        provided = Collections.unmodifiableMap(provides);
        libraries = Collections.unmodifiableMap(byKey.asMap());
        sorted = false;
        Mods.identified = true;
    }

    /**
     * Built-in mods, injected containers, then each source's mods in index order. A container that can't be built is
     * logged and left out.
     */
    private static List<ModContainer> identify(List<String> injected) {
        long start = System.nanoTime();
        List<ModContainer> out = new ArrayList<>();
        out.add(MINECRAFT);
        out.add(new InjectedModContainer(MCP, new File("minecraft.jar")));
        out.add(CleanroomContainer.instance());
        out.add(new InjectedModContainer(new CleanMixModContainer(), CleanMixModContainer.location()));
        SourceIndex index = SourceIndex.current();
        if (index.mods().isLoaded("mixinbooter")) {
            out.add(new InjectedModContainer(new MixinBooterModContainer(), FMLSanityChecker.fmlLocation));
        }
        out.add(new InjectedModContainer(new ConfigAnytimeContainer(), FMLSanityChecker.fmlLocation));
        if (index.mods().isLoaded(ScalaRuntimes.MOD_ID)) {
            out.add(new InjectedModContainer(new ScalaContainer(), FMLSanityChecker.fmlLocation));
        }
        KirinoCommonCore.identifyMods(out);
        CleanroomLog.mods().debug("Building injected Mod Containers {}", injected);
        for (String className : injected) {
            try {
                ModContainer mod = (ModContainer) Class.forName(className, true, classLoader())
                        .getConstructor()
                        .newInstance();
                out.add(new InjectedModContainer(mod, mod.getSource()));
            } catch (ReflectiveOperationException | LinkageError | ClassCastException e) {
                CleanroomLog.mods()
                        .error("Leaving out the injected mod container {}, because it can't be instantiated", className,
                                e);
            }
        }
        Map<Source, List<ModContainer>> bySource = new HashMap<>();
        Obj2ObjMultimap<Source, ModContainer> nested = Obj2ObjMultimap.list();
        // Forge's own source holds no mod, but its annotations belong in the table
        SourceScan forge = index.source(Type.getInternalName(FMLForgePlugin.class));
        Obj2ObjOrderedMap<SourceScan, ModSource> sources = Obj2ObjMap.linked();
        for (SourceScan scan : index.sources()) {
            ModSource source = source(index, scan, forge);
            if (source != null) {
                sources.put(scan, source);
            }
        }
        Obj2ObjOrderedMap<SourceScan, Future<List<ModContainer>>> explored = Obj2ObjMap.linked();
        ClassLoader loader = classLoader();
        try (ExecutorService pool = Parallelism.pool("cleanroom-mods-discovery", Parallelism.threads())) {
            sources.forEach((scan, source) -> explored.put(scan,
                    pool.submit(() -> {
                        Thread.currentThread().setContextClassLoader(loader);
                        return source.explore(scan, TABLE);
                    })));
        }
        explored.forEach((scan, future) -> {
            if (future.state() == Future.State.FAILED) {
                if (!(future.exceptionNow() instanceof LoaderException e)) {
                    Throwables.throwIfUnchecked(future.exceptionNow());
                    throw new IllegalStateException(future.exceptionNow());
                }
                CleanroomLog.mods()
                        .warn("Leaving out {}, because its mods can't be identified", sources.get(scan).file(), e);
                return;
            }
            List<ModContainer> found = future.resultNow();
            out.addAll(found);
            if (scan.source().parent() != null) {
                found.forEach(mod -> nested.put(scan.source().parent(), mod));
            }
            bySource.put(scan.source(), found);
        });
        // A nested mod is a child of the mod that nests it, unless its own metadata names a parent
        nested.forEach((parent, child) -> {
            List<ModContainer> parents = bySource.getOrDefault(parent, List.of());
            if (parents.isEmpty()) {
                return;
            }
            ModContainer owner = parents.getFirst();
            ModMetadata meta = child.getMetadata();
            if (meta != null && (meta.parent == null || meta.parent.isEmpty()) && meta.parentMod == null) {
                meta.parent = owner.getModId();
                meta.parentMod = owner;
                owner.getMetadata().childMods.add(child);
            }
        });
        // A mod that is a library keeps its own container
        index.mods().libraries().forEach((key, library) -> {
            if (library.id().equals(key)) {
                out.add(new LibraryContainer(library,
                        Objects.requireNonNull(index.mods().librarySource(key)).source().path().toFile(),
                        index.mods().requesters(key)));
            }
        });
        CleanroomLog.mods().debug("Identified mods in {} ms", (System.nanoTime() - start) / 1_000_000L);
        return out;
    }

    private static @Nullable ModSource source(SourceIndex index, SourceScan scan, @Nullable SourceScan forge) {
        File file = scan.source().path().toAbsolutePath().normalize().toFile();
        if (index.mods().skipped(scan.source())) {
            CleanroomLog.mods().trace("Skipping {}, which declares a built-in mod id or a skipped plugin", file);
            return null;
        }
        if (index.mods().hidden(scan.source())) {
            CleanroomLog.mods().trace("Skipping coremod or tweaker {}", file);
            return null;
        }
        if (file.isDirectory()) {
            CleanroomLog.mods().debug("Found the directory {}, examining for mod candidates", scan.source());
            return new ModSource(file, scan.source().paths().getLast().toFile());
        }
        if (index.mods().of(scan.source()).isEmpty() && scan != forge) {
            CleanroomLog.mods().trace("Skipping library file {}", file);
            return null;
        }
        CleanroomLog.mods().debug("Found the file {}, examining for mod candidates", file);
        return new ModSource(file, file);
    }

    /**
     * A built-in mod past a range's upper bound still satisfies it, because Cleanroom keeps its built-in mods
     * compatible with the versions mods were built for.
     */
    private static boolean newerBuiltIn(ArtifactVersion accepted, ArtifactVersion present) {
        if (!SourceIndex.current().mods().builtIn(ModHooks.canonicalId(accepted.getLabel()))
                || !(accepted instanceof DefaultArtifactVersion ranged)
                || ranged.getRange() == null) {
            return false;
        }
        for (Restriction restriction : ranged.getRange().getRestrictions()) {
            ArtifactVersion lower = restriction.getLowerBound();
            ArtifactVersion upper = restriction.getUpperBound();
            if ((lower == null || lower.compareTo(present) <= 0) && upper != null && upper.compareTo(present) <= 0) {
                return true;
            }
        }
        return false;
    }

    /**
     * Worded as Bedrock words what it finds before Minecraft starts.
     */
    private static String problem(ModContainer mod, String problem) {
        return mod.getName() + " (" + mod.getModId() + ")" + problem
                + (mod.getSource() == null ? "" : ". Source: " + mod.getSource());
    }

    /**
     * The splash shows what stops the load until the player quits, and the game exits then. The server, and a client
     * the splash doesn't draw on, get Forge's exception and its screen.
     */
    private static void report(List<String> problems) {
        if (Splash.report(problems)) {
            FMLCommonHandler.instance().exitJava(1, false);
        }
    }

}
