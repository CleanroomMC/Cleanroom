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

import com.cleanroommc.cleanroom.boot.bedrock.BinPatches;
import com.cleanroommc.cleanroom.boot.bedrock.ClassInfo;
import com.cleanroommc.cleanroom.boot.bedrock.Facets;
import com.cleanroommc.cleanroom.boot.bedrock.ManifestKeys;
import com.cleanroommc.cleanroom.boot.bedrock.NativeLibraries;
import com.cleanroommc.cleanroom.boot.bedrock.Source;
import com.cleanroommc.cleanroom.boot.bedrock.SourceFiles;
import com.cleanroommc.cleanroom.boot.bedrock.SourceIndex;
import com.cleanroommc.cleanroom.boot.bedrock.SourceScan;
import com.cleanroommc.cleanroom.boot.transform.ByteTransformer;
import com.cleanroommc.cleanroom.boot.transform.ClassTarget;
import com.cleanroommc.cleanroom.boot.transform.ClassTransformer;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.set.objs.ObjSet;
import zone.rong.imaginebreaker.Index;

import org.jspecify.annotations.Nullable;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;

import net.minecraft.launchwrapper.IClassNameTransformer;
import net.minecraft.launchwrapper.IClassTransformer;
import net.minecraft.launchwrapper.LaunchClassLoader;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.constant.ClassDesc;
import java.lang.invoke.VarHandle;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.FileSystemNotFoundException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSigner;
import java.security.CodeSource;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Defines every game class from the frozen index, except those a class loader exclusion sends to the shared loader.
 * Holds no lock per class, so loads run in parallel.
 */
public final class GameLoader extends LaunchClassLoader {

    /**
     * The rename's number in the before-Mixin band. Steps below it see the names stored in the jars, and steps from it on see the renamed ones.
     */
    public static final int RENAME_ORDER = 1000;

    private static final VarHandle CLASSES;

    static {
        registerAsParallelCapable();
        try {
            CLASSES = Index.get().trustedLookup().findVarHandle(ClassLoader.class, "classes", ArrayList.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static final ClassFile CLASS_FILE = ClassFile.of();
    private static final ClassFile DISPATCH_FILE = ClassFile.of(ClassFile.StackMapsOption.DROP_STACK_MAPS,
            ClassFile.DebugElementsOption.DROP_DEBUG, ClassFile.LineNumbersOption.DROP_LINE_NUMBERS);
    private static final String OBJECT = "java/lang/Object";
    private static final String MIXIN_PROXY = "org.spongepowered.asm.mixin.transformer.Proxy";
    private static final String SIDE_ONLY = "Lnet/minecraftforge/fml/relauncher/SideOnly;";
    private static final String SOUND_ENGINE_FIX = "net.minecraftforge.fml.common.asm.transformers.SoundEngineFixTransformer";
    private static final Set<String> SOUND_ENGINE_TARGETS = Set.of("paulscode/sound/Source", "paulscode/sound/Library",
            "paulscode/sound/StreamThread");
    private static final Predicate<ClassTarget> ALL_TARGETS = _ -> true;
    private static final CodeSigner[] NO_SIGNERS = new CodeSigner[0];
    /**
     * The shape of a class that matches the index
     */
    private static final Object UNCHANGED = new Object();
    private static final Object UNREADABLE = new Object();
    private static final IClassNameTransformer NO_RENAME = new IClassNameTransformer() {

        @Override
        public String unmapClassName(String name) {
            return name;
        }

        @Override
        public String remapClassName(String name) {
            return name;
        }

    };

    private final SourceIndex index;
    private final ResourceTable resources;
    /**
     * The sources with entries under a directory, by the directories asked for
     */
    private final Obj2ObjMap<String, List<SourceScan>> directories = Obj2ObjMap.concurrent();
    private final Set<Path> classpath;
    private final Predicate<String> parentOwns;
    private final Set<String> platform = new HashSet<>();
    private final Transforms transforms;
    private final SharedLoader shared;
    private final List<IClassTransformer> legacy = new CopyOnWriteArrayList<>();
    private final MixinStep mixin = new MixinStep();
    /**
     * Defines in flight by name
     */
    private final Obj2ObjMap<String, Integer> defining = Obj2ObjMap.concurrent();
    /**
     * Each package's signers, from its first class, empty when unsigned
     */
    private final Obj2ObjMap<String, CodeSigner[]> packageSigners = Obj2ObjMap.concurrent();
    /**
     * What the pipeline last produced, by runtime name. Holds {@link #UNCHANGED}, {@link #UNREADABLE}, a
     * {@link Shapes} skeleton, or the {@link ClassInfo} read from one once Mixin asks.
     */
    private final Obj2ObjMap<String, Object> shapes = Obj2ObjMap.concurrent();
    /**
     * Defined classes some step changed
     */
    private final ObjSet<String> rewritten = ObjSet.concurrent();
    /**
     * Hierarchy walks ask for the same few supertypes over and over
     */
    private final Obj2ObjMap<String, ClassInfo.Header> headers = Obj2ObjMap.concurrent();
    private final ReadWriteLock routing = new ReentrantReadWriteLock();

    private volatile boolean dispatchChanged;
    private volatile IClassNameTransformer rename = NO_RENAME;
    private volatile Slot slot = new Slot(ByteTransformer.Band.AFTER_MIXIN, 0);
    private volatile Map<String, byte[]> generatedClasses = Map.of();
    private volatile Function<IClassTransformer, @Nullable String> verdicts = _ -> null;

    /**
     * @param gameDir    where debug dumps go
     * @param classpath  the launch's classpath, whose classes the game already sees
     * @param parentOwns whether the parent defines an internal class name, so a copy a mod shades is never used
     */
    public GameLoader(SourceIndex index, Path gameDir, Set<Path> classpath, ClassLoader parent,
            Predicate<String> parentOwns) {
        super("cleanroom-game", new SharedLoader(parent, index));
        this.shared = (SharedLoader) getParent();
        this.shared.attach(this);
        this.index = index;
        this.resources = new ResourceTable(index.precedence());
        this.classpath = classpath;
        this.parentOwns = parentOwns;
        ModuleLayer.boot()
                .modules()
                .forEach(module -> module.getPackages().forEach(pkg -> platform.add(pkg.replace('.', '/'))));
        this.transforms = new Transforms(this, ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(this::hierarchy)),
                index, gameDir);
        index.game(this, this::stored, this::named);
    }

    /**
     * Whether this thread runs a transformer that comes before the rename, so it sees the names stored in the jars.
     */
    public static boolean beforeRename() {
        return Transforms.beforeRename();
    }

    public SourceIndex index() {
        return index;
    }

    /**
     * @throws IllegalStateException once {@link #closeRegistration()} ran, on a duplicate id, or on an ordering cycle
     */
    public void register(ClassTransformer transformer) {
        transforms.register(transformer);
    }

    /**
     * For Cleanroom's built-ins and the legacy bridge.
     *
     * @param number the sort key within the band
     */
    public void register(ByteTransformer transformer, ByteTransformer.Band band, int number) {
        transforms.register(transformer, band, number);
    }

    /**
     * Installs the rename once, at {@link #RENAME_ORDER} before every other step there.
     * From here on, a requested name is untransformed through the rename to find its stored bytes.
     *
     * @throws IllegalStateException when a rename is already installed
     */
    public synchronized <T extends ByteTransformer & IClassNameTransformer> void installRename(T step) {
        if (rename != NO_RENAME) {
            throw new IllegalStateException("The rename step is already installed");
        }
        transforms.registerRename(step);
        rename = step;
        headers.clear();
    }

    /**
     * Writes the class cache behind when it changed, once loading completes and at exit. The first call also ends the
     * load trace.
     *
     * @param flush whether to wait for the write, as at exit
     */
    public void persist(boolean flush) {
        transforms.persist(flush);
    }

    /**
     * Closes {@link ClassTransformer} registration, before the game's main class runs.
     */
    public void closeRegistration() {
        transforms.closeRegistration();
    }

    /**
     * A class as the pipeline last produced it, for Mixin's metadata. Only classes that have been defined or read
     * have one, because transformers can change any class.
     *
     * @param className internal name
     * @return null before the class has been defined or read
     */
    public @Nullable ClassInfo shape(String className) {
        Object recorded = shapes.get(className);
        if (recorded instanceof byte[] skeleton) {
            ClassInfo shape = Shapes.read(skeleton);
            shapes.computeIfPresent(className, (_, now) -> now == skeleton ? shape : now);
            return shape;
        }
        if (recorded == UNCHANGED) {
            return index.info(stored(className));
        }
        return recorded instanceof ClassInfo shape ? shape : null;
    }

    /**
     * Whether a defined class differs from its file, so the index may not describe its annotations and code.
     *
     * @param className internal name
     */
    public boolean rewritten(String className) {
        return rewritten.contains(className);
    }

    /**
     * Records the transformed class's shape. Uses {@code UNCHANGED} when it matches the index and {@code UNREADABLE}
     * when the shape cannot be read.
     *
     * @param original what the pipeline started from, null when a step changed that array in place
     * @param read     whether Mixin read the class, which never replaces the shape of a defined one
     */
    void recordShape(String internal, String stored, @Nullable SourceScan scan, byte @Nullable [] original,
            byte[] produced, boolean read) {
        boolean indexed = scan != null && index.holdsShape(stored);
        Object shape;
        if (indexed && original != null && (produced == original || Arrays.equals(produced, original))) {
            shape = UNCHANGED;
        } else {
            byte[] skeleton = Shapes.skeleton(produced);
            if (skeleton == null) {
                shape = UNREADABLE;
            } else {
                shape = indexed && matchesIndex(stored, original, skeleton) ? UNCHANGED : skeleton;
            }
        }
        if (read) {
            String name = internal.replace('/', '.');
            shapes.compute(internal, (_, now) -> now != null && loaded(name) != null ? now : shape);
        } else {
            shapes.put(internal, shape);
            if (original == null || produced != original && !Arrays.equals(produced, original)) {
                rewritten.add(internal);
            }
        }
    }

    private boolean matchesIndex(String stored, byte @Nullable [] original, byte[] skeleton) {
        if (original != null) {
            return Arrays.equals(Shapes.skeleton(original), skeleton);
        }
        ClassInfo recorded = index.info(stored);
        return recorded != null && recorded.sameShape(Shapes.read(skeleton));
    }

    /**
     * A recorded shape takes precedence over reading the active Mixin input.
     */
    public boolean isMixinInput(String internal, byte[] bytes) {
        return !shapes.containsKey(internal) && Transforms.mixinInput(internal) == bytes;
    }

    /**
     * Mixin reading a class without loading it, through every step except Mixin's.
     * A class the parent owns comes back as the parent defines it, which no step touches.
     *
     * @param className internal name
     * @return null when neither the parent nor the index holds it
     */
    public byte[] read(String className) throws IOException {
        SourceScan scan = lookup(className);
        String stored = stored(className);
        String name = className.replace('/', '.');
        if (scan == null) {
            if (parentFirst(className)) {
                return parentBytes(className);
            }
            if (shared.excludes(name) || !generatedClasses.containsKey(stored)) {
                return null;
            }
        }
        // An exclusion that arrived after this loader took the class leaves it here, transforms and all
        if (shared.excludes(name) && !owns(name)) {
            return bytes(scan, stored);
        }
        return transforms.transform(className, stored, scan, true, bytes(scan, stored));
    }

    private boolean owns(String name) {
        Class<?> loaded = findLoadedClass(name);
        return loaded == null ? defining.containsKey(name) : loaded.getClassLoader() == this;
    }

    /**
     * Whether a class can load without any class defined while the game runs, so stored output naming it stays loadable.
     *
     * @param className internal name
     */
    boolean holds(String className) {
        String stored = stored(className);
        return index.source(stored) != null
                || generatedClasses.containsKey(stored)
                || getParent().getResource(className + ".class") != null;
    }

    @Override
    public synchronized void registerGeneratedClasses(Map<String, byte[]> classes) {
        if (classes.isEmpty()) {
            return;
        }
        Map<String, byte[]> combined = new HashMap<>(generatedClasses);
        classes.forEach((name, bytes) -> combined.putIfAbsent(name.replace('.', '/'), bytes.clone()));
        generatedClasses = Map.copyOf(combined);
    }

    /**
     * Mixin's {@code Proxy} joins the Mixin band, replacing the one before it. Any other transformer takes the {@link #legacySlot}.
     * A legacy transformer already registered is skipped, so it neither runs twice nor constructs again.
     */
    @Override
    public void registerTransformer(String transformerClassName) {
        synchronized (legacy) {
            if (legacy.stream()
                    .anyMatch(transformer -> transformer.getClass().getName().equals(transformerClassName))) {
                CleanroomLog.boot().warn("Transformer {} is already registered, skipping it", transformerClassName);
                return;
            }
            try {
                IClassTransformer transformer = (IClassTransformer) Class.forName(transformerClassName, true, this)
                        .getConstructor()
                        .newInstance();
                if (transformerClassName.equals(MIXIN_PROXY)) {
                    if (mixin.offer(transformer)) {
                        transforms.register(mixin, ByteTransformer.Band.MIXIN, 0);
                    }
                    return;
                }
                registerTransformer(transformer);
            } catch (ReflectiveOperationException | ClassCastException e) {
                CleanroomLog.boot().error("Could not register transformer {}", transformerClassName, e);
            }
        }
    }

    public void registerTransformer(IClassTransformer transformer) {
        registerTransformer(transformer, defaultFilter(transformer));
    }

    /**
     * Registers a legacy transformer that only runs on classes matching {@code handles}.
     */
    public void registerTransformer(IClassTransformer transformer, Predicate<ClassTarget> handles) {
        Objects.requireNonNull(handles, "handles");
        synchronized (legacy) {
            String name = transformer.getClass().getName();
            if (legacy.stream().anyMatch(registered -> registered.getClass().getName().equals(name))) {
                CleanroomLog.boot().warn("Transformer {} is already registered, skipping it", name);
                return;
            }
            Slot at = slot;
            String signature = verdicts.apply(transformer);
            boolean serial = signature == null;
            if (signature == null && transforms.probing()) {
                signature = "probe";
            }
            register(new Legacy(transformer, this, signature, serial, handles), at.band, at.number);
            legacy.add(transformer);
        }
    }

    Predicate<ClassTarget> defaultFilter(IClassTransformer transformer) {
        return switch (transformer.getClass().getName()) {
            case SOUND_ENGINE_FIX -> target -> SOUND_ENGINE_TARGETS.contains(target.name());
            case Transforms.SIDE_TRANSFORMER ->
                    target -> {
                        Boolean annotated = index.hasAnnotation(stored(target.name()), SIDE_ONLY);
                        return annotated == null || annotated;
                    };
            default -> ALL_TARGETS;
        };
    }

    /**
     * Decides each legacy transformer registered from now on pure or not, by the {@link ByteTransformer#signature} it
     * returns.
     */
    public void legacyVerdicts(Function<IClassTransformer, @Nullable String> verdicts) {
        this.verdicts = verdicts;
    }

    /**
     * Starts a load pass and queues classes loaded by the start of the same pass on the previous launch. Passes count
     * up from 0, which starts once the launch has registered its transformers and early Mixin configs.
     */
    public void pass(int pass) {
        transforms.pass(pass);
    }

    /**
     * Keeps every other thread out of Mixin while {@code action} runs. A thread that holds the monitor of Mixin's
     * transformer instead can deadlock with one that loads a class.
     */
    public void inMixin(Runnable action) {
        transforms.inMixin(action);
    }

    /**
     * Counts the mixins queued since the last call as one more transformer step, so the classes the last launch defined
     * after them are defined ahead only once they are queued again. These are Mixin configs, or the rules a mod hands a
     * legacy transformer that already runs.
     */
    public void mixinsQueued() {
        transforms.mixinsQueued();
    }

    /**
     * Keeps a class that loaded before its mixins from loading ahead, in every later launch with the same mods.
     */
    public void loadedTooEarly(String name) {
        transforms.loadedTooEarly(name.replace('.', '/'));
    }

    /**
     * Where {@link #registerTransformer} places legacy transformers from now on.
     * The legacy module moves it through its launch, and it starts in the after-Mixin band at 0.
     */
    public void legacySlot(ByteTransformer.Band band, int number) {
        slot = new Slot(band, number);
    }

    @Override
    public List<IClassTransformer> getTransformers() {
        return Collections.unmodifiableList(legacy);
    }

    /**
     * Classes whose names start with {@code toExclude} skip every transformer from now on.
     * A class this loader already defined, or is defining, keeps its transforms.
     */
    @Override
    public void addTransformerExclusion(String toExclude) {
        addTransformerExclusion(toExclude,
                StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE).getCallerClass().getName(), false);
    }

    @Override
    protected void addTransformerExclusion(String toExclude, String owner) {
        addTransformerExclusion(toExclude, owner, false);
    }

    /**
     * @param owner  the class the exclusion belongs to
     * @param locked whether it can't be removed, because Cleanroom or a coremod's own classes need it
     */
    public void addTransformerExclusion(String toExclude, String owner, boolean locked) {
        transforms.exclude(toExclude, owner, locked);
        warnLate("Transformer exclusion", toExclude, owner, defining(toExclude), "they stay transformed");
    }

    /**
     * Classes the prefix matches transform from now on. One that Cleanroom or a coremod's own classes need stays.
     */
    @Override
    protected boolean removeTransformerExclusion(String toRemove, String owner) {
        List<String> owners = transforms.unexclude(toRemove);
        if (owners == null) {
            CleanroomLog.boot()
                    .warn("{} tried to remove the transformer exclusion '{}', which Cleanroom keeps", owner, toRemove);
            return false;
        }
        if (owners.isEmpty()) {
            return false;
        }
        SourceScan from = index.source(owner.replace('.', '/'));
        for (String added : owners) {
            if (index.source(added.replace('.', '/')) != from) {
                CleanroomLog.boot()
                        .warn("{} removed the transformer exclusion '{}' that {} added, so the classes it matches "
                                        + "transform",
                                owner, toRemove, added);
            }
        }
        warnLate("Removing transformer exclusion", toRemove, owner, defining(toRemove), "they stay untransformed");
        return true;
    }

    @Override
    protected List<String> transformerExclusions() {
        return transforms.exclusions();
    }

    private Set<String> defining(String prefix) {
        Set<String> late = new HashSet<>();
        defining.forEach((name, _) -> {
            if (name.startsWith(prefix)) {
                late.add(name);
            }
        });
        return late;
    }

    /**
     * @param className a binary name, such as {@code net.minecraft.item.Item}
     */
    public boolean isExcluded(String className) {
        return transforms.isExcluded(className);
    }

    /**
     * Classes whose names start with {@code toExclude} are defined by the shared loader from now on.
     * A class this loader already defined, or is defining, stays here, as LaunchWrapper's lock kept it.
     */
    @Override
    public void addClassLoaderExclusion(String toExclude) {
        addClassLoaderExclusion(toExclude,
                StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE).getCallerClass().getName());
    }

    @Override
    protected void addClassLoaderExclusion(String toExclude, String owner) {
        Set<String> late = new HashSet<>();
        routing.writeLock().lock();
        try {
            late.addAll(defining(toExclude));
            shared.exclude(toExclude, owner, Set.copyOf(late));
        } finally {
            routing.writeLock().unlock();
        }
        warnLate("Class loader exclusion", toExclude, owner, late, "they stay on the game loader");
        warnSplit(toExclude, owner);
    }

    /**
     * Warns when the prefix ends inside a package, so only some of its classes move. Every other package it reaches
     * moves whole.
     */
    private void warnSplit(String prefix, String owner) {
        String internal = prefix.replace('.', '/');
        String pkg = internal.substring(0, internal.lastIndexOf('/') + 1);
        boolean matched = false;
        boolean inside = false;
        boolean outside = internal.equals(pkg);
        // A prefix with slashes matches no binary name
        if (prefix.indexOf('/') < 0) {
            for (SourceScan scan : index.sources()) {
                matched |= scan.classes().holdsUnder(internal);
                if (!internal.equals(pkg)) {
                    for (String stored : scan.classes().under(pkg)) {
                        if (inside && outside) {
                            break;
                        }
                        if (stored.indexOf('/', pkg.length()) < 0) {
                            if (stored.startsWith(internal)) {
                                inside = true;
                            } else {
                                outside = true;
                            }
                        }
                    }
                }
            }
        }
        if (!matched) {
            CleanroomLog.boot().debug("Class loader exclusion '{}' from {} matches no class", prefix, owner);
        }
        if (inside && outside) {
            CleanroomLog.boot()
                    .warn("Class loader exclusion '{}' from {} matches only some classes of package '{}', which lose "
                                    + "package-private access to the rest",
                            prefix, owner, pkg.isEmpty() ? "" : pkg.substring(0, pkg.length() - 1).replace('/', '.'));
        }
    }

    /**
     * Always refused, because the shared loader can't give back a class it defined, and the game loader would define a
     * second copy.
     */
    @Override
    protected boolean removeClassLoaderExclusion(String toRemove, String owner) {
        CleanroomLog.boot()
                .warn("{} tried to remove the class loader exclusion '{}', which can't be removed", owner, toRemove);
        return false;
    }

    @Override
    protected List<String> classLoaderExclusions() {
        return shared.prefixes();
    }

    /**
     * Adds every class this loader defined whose name starts with {@code prefix} to {@code late}, and warns if any
     * besides the owner and its nested classes, which always load before the owner can call in.
     * A prefix need not end at a package or class boundary, so the defined classes are scanned instead of the index.
     */
    private void warnLate(String kind, String prefix, String owner, Set<String> late, String outcome) {
        List<?> classes = (List<?>) CLASSES.get(this);
        Object[] defined;
        // Every define waits on this monitor, so only the copy holds it
        synchronized (classes) {
            defined = classes.toArray();
        }
        for (Object type : defined) {
            String name = ((Class<?>) type).getName();
            if (name.startsWith(prefix)) {
                late.add(name);
            }
        }
        if (late.stream().anyMatch(name -> !name.equals(owner) && !name.startsWith(owner + '$'))) {
            CleanroomLog.boot()
                    .warn("{} '{}' from {} arrived after these classes it matches started loading, so {}: {}", kind,
                            prefix, owner, outcome, late);
        }
    }

    /**
     * @param className a binary name, such as {@code net.minecraft.item.Item}
     */
    public boolean isClassLoaderExcluded(String className) {
        return shared.excludes(className);
    }

    /**
     * A class's bytes by its stored name, with Forge's binary patches applied. JDK classes return null, because coremods
     * that walk a hierarchy stop on null and break on {@code java/lang/Object}.
     * A Minecraft class asked for by its runtime name returns null too, as coremods then ask for the stored one.
     */
    @Override
    public byte[] getClassBytes(String name) throws IOException {
        String internal = name.replace('.', '/');
        return platform.contains(SourceIndex.packageOf(internal)) ? null : getAnyClassBytes(internal);
    }

    @Override
    public byte[] getAnyClassBytes(String name) throws IOException {
        String internal = name.replace('.', '/');
        if (parentFirst(internal)) {
            return parentBytes(internal);
        }
        SourceScan scan = index.source(internal);
        // The index finds a Minecraft class by its runtime name too, which no jar holds a file for
        if (scan != null && !scan.classes().contains(internal) && !stored(internal).equals(internal)) {
            return null;
        }
        return bytes(scan, internal);
    }

    @Override
    public List<URL> getSources() {
        List<URL> urls = new ArrayList<>();
        for (SourceScan scan : index.sources()) {
            for (Path path : scan.source().paths()) {
                try {
                    urls.add(SourceFiles.location(path));
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
        }
        return urls;
    }

    @Override
    public URL[] getURLs() {
        return getSources().toArray(URL[]::new);
    }

    @Override
    public void addURL(URL url) {
        try {
            // A mod can hand back its own code source, as ZenUtils does
            Path path = Path.of(SourceFiles.file(url)).toAbsolutePath().normalize();
            // Forge's dummy containers name a minecraft.jar that doesn't exist, and CleanMix's names its boot library
            // Neither adds a class the game can't already see
            if (Files.notExists(path) || classpath.contains(path) || index.source(path) != null || indexedCopy(path)) {
                return;
            }
        } catch (URISyntaxException | IllegalArgumentException | FileSystemNotFoundException | IOException e) {
            // Not a file, so no source holds it
        }
        throw new UnsupportedOperationException("The game loader's sources are fixed once Bedrock scans, so " + url
                        + " can't be added");
    }

    /**
     * Whether a source holds the same bytes, as when a mod extracts a jar it nests on each launch.
     */
    private boolean indexedCopy(Path path) throws IOException {
        long size = Files.size(path);
        for (SourceScan scan : index.sources()) {
            for (Path held : scan.source().paths()) {
                if (Files.isRegularFile(held) && Files.size(held) == size && Files.mismatch(held, path) == -1) {
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    public boolean isClassLoaded(String name) {
        return findLoadedClass(name) != null;
    }

    @Override
    public boolean isClassExist(String name) {
        String internal = name.replace('.', '/');
        String stored = stored(internal);
        return findLoadedClass(name) != null
                || index.source(stored) != null
                || generatedClasses.containsKey(stored)
                || getResource(internal + ".class") != null;
    }

    @Override
    public String transformName(String name) {
        return rename.remapClassName(name);
    }

    @Override
    public String untransformName(String name) {
        return rename.unmapClassName(name);
    }

    @Override
    public byte[] runTransformers(String name, String transformedName, byte[] basicClass) {
        String internal = transformedName.replace('.', '/');
        String stored = stored(internal);
        return transforms.transform(internal, stored, index.source(stored), false, basicClass);
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        // A legacy transformer can ask for a stored obfuscated name, which LaunchWrapper answered with the renamed class
        String renamed = rename.remapClassName(name);
        if (!renamed.equals(name)) {
            return loadClass(renamed, resolve);
        }
        Class<?> loaded = findLoadedClass(name);
        if (loaded == null) {
            String internal = name.replace('.', '/');
            // `null` for a class this loader never defines
            String stored = shared.excludes(name) || parentFirst(internal) ? null : stored(name, internal);
            SourceScan scan = stored == null ? null : index.source(stored);
            if (scan != null || stored != null && generatedClasses.containsKey(stored)) {
                loaded = defineHere(name, internal, stored, scan);
            } else {
                loaded = stored == null ? null : generated(name);
                if (loaded == null) {
                    try {
                        loaded = getParent().loadClass(name);
                    } catch (ClassNotFoundException e) {
                        loaded = stored == null ? null : provided(name);
                        if (loaded == null) {
                            throw e;
                        }
                    }
                }
            }
        }
        if (resolve) {
            resolveClass(loaded);
        }
        return loaded;
    }

    @Override
    public Class<?> findClass(String name) throws ClassNotFoundException {
        String renamed = rename.remapClassName(name);
        if (!renamed.equals(name)) {
            return findClass(renamed);
        }
        if (shared.excludes(name)) {
            return getParent().loadClass(name);
        }
        String internal = name.replace('.', '/');
        // LaunchWrapper's classloader exclusions cover java., so it answered JDK classes from the parent
        if (platform.contains(SourceIndex.packageOf(internal))) {
            return getParent().loadClass(name);
        }
        // Mods call this directly for their shaded copy of a class in a parent-owned package, so the parent isn't asked
        String stored = stored(internal);
        SourceScan scan = index.source(stored);
        if (scan == null && (parentFirst(internal) || !generatedClasses.containsKey(stored))) {
            Class<?> provided = parentFirst(internal) ? null : provided(name);
            if (provided == null) {
                throw new ClassNotFoundException(name);
            }
            return provided;
        }
        return defineHere(name, internal, stored, scan);
    }

    /**
     * Checks the exclusions and claims {@code name} as one step against {@link #addClassLoaderExclusion},
     * which leaves a claimed class here.
     */
    private Class<?> defineHere(String name, String internal, String stored, SourceScan scan)
            throws ClassNotFoundException {
        boolean excluded;
        routing.readLock().lock();
        try {
            excluded = shared.excludes(name);
            if (!excluded) {
                defining.merge(name, 1, Integer::sum);
            }
        } finally {
            routing.readLock().unlock();
        }
        if (excluded) {
            return getParent().loadClass(name);
        }
        try {
            return transforms.define(name, internal, stored, scan);
        } catch (NoClassDefFoundError e) {
            // LaunchWrapper threw this for a missing supertype, and Forge's optional integrations catch only exceptions
            throw new ClassNotFoundException(name, e);
        } finally {
            defining.computeIfPresent(name, (_, count) -> count == 1 ? null : count - 1);
        }
    }

    /**
     * Asks the legacy transformers for a class nothing holds. LaunchWrapper passed them null for one, and ZenUtils
     * answers with classes it wrote itself. No other step runs on it.
     *
     * @return null when none of them has it
     */
    private @Nullable Class<?> provided(String name) {
        if (transforms.isExcluded(name)) {
            return null;
        }
        String untransformed = untransformName(name);
        byte[] bytes = null;
        for (IClassTransformer transformer : legacy) {
            byte[] input = bytes;
            try {
                bytes = transforms.serial(() -> transformer.transform(untransformed, name, input));
            } catch (RuntimeException e) {
                // Many transformers read the bytes without a null check
                if (input != null) {
                    throw e;
                }
            }
        }
        if (bytes == null) {
            return null;
        }
        // ZenUtils writes no max stack, which Forge's own transformers used to fill in for every class
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        new ClassReader(bytes).accept(writer, 0);
        return defineSourceless(name, writer.toByteArray());
    }

    /**
     * Defines a class Mixin generates. It has no source, and no step runs on it.
     *
     * @return null when Mixin generates no class of this name
     */
    private Class<?> generated(String name) {
        byte[] bytes = transforms.inMixin(name, () -> mixin.generate(name), null);
        return bytes == null ? null : defineSourceless(name, bytes);
    }

    private Class<?> defineSourceless(String name, byte[] bytes) {
        try {
            return defineClass(name, bytes, 0, bytes.length, (CodeSource) null);
        } catch (LinkageError e) {
            // Another thread defined it first
            Class<?> loaded = findLoadedClass(name);
            if (loaded == null) {
                throw e;
            }
            return loaded;
        }
    }

    /**
     * Skips the shared loader, which answers for its own classes and would put their sources ahead of the index's order.
     */
    @Override
    public URL getResource(String name) {
        URL url = shared.getParent().getResource(name);
        return url != null ? url : findResource(name);
    }

    @Override
    public Enumeration<URL> getResources(String name) throws IOException {
        List<URL> urls = Collections.list(shared.getParent().getResources(name));
        urls.addAll(Collections.list(findResources(name)));
        return Collections.enumeration(urls);
    }

    @Override
    protected String findLibrary(String libname) {
        return NativeLibraries.path(libname);
    }

    @Override
    public URL findResource(String name) {
        SourceScan scan = resources.first(name);
        if (scan == null && isDirectory(name)) {
            List<SourceScan> holders = directoryHolders(name);
            scan = holders.isEmpty() ? null : holders.getFirst();
        }
        return scan == null ? null : NativeLibraries.resource(name, source(scan).url(name));
    }

    @Override
    public Enumeration<URL> findResources(String name) {
        List<SourceScan> holders = resources.all(name);
        if (holders.isEmpty() && isDirectory(name)) {
            holders = directoryHolders(name);
        }
        List<URL> urls = new ArrayList<>(holders.size());
        for (SourceScan scan : holders) {
            urls.add(NativeLibraries.resource(name, source(scan).url(name)));
        }
        return Collections.enumeration(urls);
    }

    /**
     * Jars answer a directory without its trailing slash too. A name whose last part has a dot is taken as a file.
     */
    private static boolean isDirectory(String name) {
        return name.endsWith("/") || name.indexOf('.', name.lastIndexOf('/') + 1) < 0;
    }

    /**
     * The index holds files only, so a directory is found through the sources holding entries under it.
     */
    private List<SourceScan> directoryHolders(String name) {
        return directories.computeIfAbsent(name.endsWith("/") ? name : name + "/",
                directory -> index.sources()
                        .stream()
                        .filter(scan -> scan.resources().holdsUnder(directory) || scan.classes().holdsUnder(directory))
                        .toList());
    }

    /**
     * ASM's {@code getCommonSuperClass}, answered from the code index so no class loads.
     * Transformers before the rename stage pass stored names and get a stored name back.
     */
    public String commonSuperClass(String type1, String type2) {
        String named1 = named(type1);
        String named2 = named(type2);
        String common = namedCommonSuperClass(named1, named2);
        return named1.equals(type1) && named2.equals(type2) ? common : stored(common);
    }

    /**
     * Checks the superclass chain by internal name without loading classes.
     */
    public boolean isClassOrSubclass(String type, String superclass) {
        String base = named(superclass);
        Set<String> seen = new HashSet<>();
        String current = named(type);
        while (seen.add(current)) {
            if (current.equals(base)) {
                return true;
            }
            if (current.equals(OBJECT)) {
                return false;
            }
            Class<?> defined = loaded(current.replace('/', '.'));
            if (defined != null) {
                for (Class<?> parent = defined.getSuperclass(); parent != null; parent = parent.getSuperclass()) {
                    if (parent.getName().replace('.', '/').equals(base)) {
                        return true;
                    }
                }
                return false;
            }
            String parent = header(current).superName();
            if (parent == null) {
                return false;
            }
            current = named(parent);
        }
        return false;
    }

    private String namedCommonSuperClass(String type1, String type2) {
        if (type1.equals(OBJECT) || type2.equals(OBJECT)) {
            return OBJECT;
        }
        Set<String> above2 = supertypes(type2);
        if (above2.contains(type1)) {
            return type1;
        }
        Set<String> above1 = supertypes(type1);
        if (above1.contains(type2)) {
            return type2;
        }
        if (header(type1).isInterface() || header(type2).isInterface()) {
            return OBJECT;
        }
        String type = type1;
        do {
            String above = header(type).superName();
            type = above == null ? OBJECT : named(above);
        } while (!above2.contains(type) && !type.equals(OBJECT));
        return type;
    }

    /**
     * The source that defines {@code internal}, or null when the parent owns its package or no source holds it.
     */
    private SourceScan lookup(String internal) {
        return parentFirst(internal) ? null : index.source(stored(internal));
    }

    private boolean parentFirst(String internal) {
        return platform.contains(SourceIndex.packageOf(internal)) || parentOwns.test(internal);
    }

    private byte[] parentBytes(String internal) throws IOException {
        try (InputStream in = getParent().getResourceAsStream(internal + ".class")) {
            return in == null ? null : in.readAllBytes();
        }
    }

    Class<?> loaded(String name) {
        return findLoadedClass(name);
    }

    public boolean dispatchChanged() {
        return dispatchChanged;
    }

    static boolean dispatchEdited(byte @Nullable [] original, byte[] defined) {
        return original == null
                || !Arrays.equals(original, defined)
                        && !Arrays.equals(dispatchMethods(original), dispatchMethods(defined));
    }

    // Rebuild the methods with a fresh constant pool so unrelated accessors and debug edits do not count
    private static byte[] dispatchMethods(byte[] bytes) {
        var model = DISPATCH_FILE.parse(bytes);
        boolean event = model.thisClass().asInternalName().equals("net/minecraftforge/fml/common/eventhandler/Event");
        return DISPATCH_FILE.build(model.thisClass().asSymbol(), type -> {
            for (var method : model.methods()) {
                String name = method.methodName().stringValue();
                boolean guarded = event
                        ? name.equals("getListenerList")
                        : switch (name) {
                            case "post", "postLinked", "invoke", "invokeCold", "deliver", "directCallback", "<init>" ->
                                    true;
                            default -> false;
                        };
                if (guarded) {
                    type.withMethod(method.methodName(), method.methodType(),
                            method.flags().flagsMask() & (ClassFile.ACC_STATIC | ClassFile.ACC_SYNCHRONIZED),
                            builder -> method.code().ifPresent(builder::with));
                }
            }
        });
    }

    Class<?> define(String name, String stored, byte[] bytes, SourceScan scan) {
        // Check the final bytes, including cache hits and transformers that leave no Mixin annotations
        switch (name) {
            case "net.minecraftforge.fml.common.eventhandler.Event",
                    "net.minecraftforge.fml.common.eventhandler.EventBus",
                    "net.minecraftforge.fml.common.eventhandler.ASMEventHandler",
                    "net.minecraftforge.fml.common.eventhandler.ASMEventHandler$Handler" -> {
                try {
                    if (dispatchEdited(getAnyClassBytes(name), bytes)) {
                        dispatchChanged = true;
                        CleanroomLog.boot().info("Using the Forge listener loop because {} changed", name);
                    }
                } catch (IOException | RuntimeException failure) {
                    dispatchChanged = true;
                    CleanroomLog.boot().warn("Could not verify event dispatch in {}", name, failure);
                }
            }
            default -> { }
        }
        if (scan == null) {
            return defineClass(name, bytes, 0, bytes.length, (CodeSource) null);
        }
        int dot = name.lastIndexOf('.');
        String pkg = dot > 0 ? name.substring(0, dot) : "";
        if (dot > 0) {
            definePackage(pkg, scan);
        }
        // Forge's patches rewrite the signed Minecraft jar and add unsigned classes to its packages, so none load signed
        SourceFiles files = source(scan);
        String entry = stored + ".class";
        CodeSource codeSource = forgeMod(scan) ? files.legacyCodeSource(entry) : files.codeSource();
        // Only a jar read through JarFile can hold signed classes, and asking it takes its monitor
        if (scan.source().origin() != Source.Origin.GAME && files.jarClasses()) {
            codeSource = files.signed(codeSource, entry);
        }
        CodeSigner[] signers = Objects.requireNonNullElse(codeSource.getCodeSigners(), NO_SIGNERS);
        CodeSigner[] first = packageSigners.computeIfAbsent(pkg, _ -> signers);
        // A jar can bundle a signed copy of another mod's class, as DankNull does with MouseTweaks' API
        if (!Arrays.equals(first, signers)) {
            codeSource = new CodeSource(codeSource.getLocation(), first);
        }
        return defineClass(name, bytes, 0, bytes.length, codeSource);
    }

    /**
     * Whether a jar holds Forge mods, or a coremod or tweaker without one.
     */
    private static boolean forgeMod(SourceScan scan) {
        return scan.facet(Facets.FORGE_MOD) != null
                || scan.manifest().containsKey(ManifestKeys.CORE_PLUGIN)
                || scan.manifest().containsKey(ManifestKeys.TWEAK_CLASS);
    }

    /**
     * The internal name the jars store {@code internal} under, which differs from it only once the rename is installed.
     */
    String stored(String internal) {
        return stored(internal.replace('/', '.'), internal);
    }

    private String stored(String binaryName, String internal) {
        String unmapped = rename.unmapClassName(binaryName);
        return unmapped.equals(binaryName) ? internal : unmapped.replace('.', '/');
    }

    /**
     * The runtime name of a name {@code stored} in the jars, the inverse of {@link #stored}.
     */
    private String named(String stored) {
        return rename.remapClassName(stored.replace('/', '.')).replace('.', '/');
    }

    /**
     * Every read of a class from the index goes through here, so Forge's binary patches apply before any step.
     */
    byte[] bytes(SourceScan scan, String stored) throws IOException {
        if (scan == null) {
            byte[] generated = generatedClasses.get(stored);
            return generated == null ? null : generated.clone();
        }
        BinPatches patches = index.patches();
        return patches == null ? source(scan).read(stored + ".class") : patches.read(stored, source(scan));
    }

    /**
     * The ClassFile stage's stack maps resolve hierarchy here, from the code index.
     */
    private ClassHierarchyResolver.ClassHierarchyInfo hierarchy(ClassDesc type) {
        String internal = type.descriptorString();
        internal = internal.substring(1, internal.length() - 1);
        try {
            ClassInfo.Header header = header(internal);
            if (header.isInterface()) {
                return ClassHierarchyResolver.ClassHierarchyInfo.ofInterface();
            }
            return ClassHierarchyResolver.ClassHierarchyInfo.ofClass(header.superName() == null
                            ? null
                            : ClassDesc.ofInternalName(named(header.superName())));
        } catch (TypeNotPresentException e) {
            return null;
        }
    }

    private void definePackage(String pkg, SourceScan scan) {
        if (getDefinedPackage(pkg) != null) {
            return;
        }
        Obj2ObjMap<String, String> manifest = scan.manifest();
        try {
            definePackage(pkg, manifest.get("Specification-Title"), manifest.get("Specification-Version"),
                    manifest.get("Specification-Vendor"), manifest.get("Implementation-Title"),
                    manifest.get("Implementation-Version"), manifest.get("Implementation-Vendor"), null);
        } catch (IllegalArgumentException e) {
            // Another thread defined it first
        }
    }

    /**
     * Whether loading {@code type} would load one of {@code types}, which can be {@code type} itself or a supertype.
     */
    boolean wouldLoad(String type, ObjSet<String> types) {
        Set<String> seen = new HashSet<>();
        List<String> pending = new ArrayList<>(List.of(type));
        while (!pending.isEmpty()) {
            String next = pending.removeLast();
            if (!seen.add(next) || loaded(next.replace('/', '.')) != null || lookup(next) == null) {
                continue;
            }
            if (types.contains(next)) {
                return true;
            }
            ClassInfo.Header header = header(next);
            if (header.superName() != null) {
                pending.add(named(header.superName()));
            }
            header.interfaces().forEach(name -> pending.add(named(name)));
        }
        return false;
    }

    /**
     * @return {@code type} and everything above it, read without loading a class
     * @throws TypeNotPresentException when no source and no parent holds one of them
     */
    Set<String> supertypes(String type) {
        Set<String> out = new LinkedHashSet<>();
        List<String> pending = new ArrayList<>(List.of(type));
        while (!pending.isEmpty()) {
            String next = pending.removeLast();
            if (out.add(next) && !next.equals(OBJECT)) {
                ClassInfo.Header header = header(next);
                if (header.superName() != null) {
                    pending.add(named(header.superName()));
                }
                header.interfaces().forEach(name -> pending.add(named(name)));
            }
        }
        return out;
    }

    /**
     * A class's header by its runtime name, whose supertypes are stored names until {@link #named} maps them.
     * Classes the index couldn't read, and classes the parent loads, are read from their bytes.
     */
    private ClassInfo.Header header(String type) {
        ClassInfo.Header header = headers.get(type);
        if (header == null) {
            header = readHeader(type);
            headers.put(type, header);
        }
        return header;
    }

    private ClassInfo.Header readHeader(String type) {
        try {
            SourceScan scan = lookup(type);
            if (scan != null) {
                String stored = stored(type);
                ClassInfo.Header indexed = index.header(stored);
                return indexed != null ? indexed : ClassInfo.Header.of(CLASS_FILE.parse(bytes(scan, stored)));
            }
            byte[] bytes = parentFirst(type) ? null : bytes(null, stored(type));
            if (bytes == null) {
                bytes = parentBytes(type);
            }
            if (bytes == null) {
                throw new TypeNotPresentException(type.replace('/', '.'), null);
            }
            return ClassInfo.Header.of(CLASS_FILE.parse(bytes));
        } catch (IOException e) {
            throw new TypeNotPresentException(type.replace('/', '.'), e);
        }
    }

    SourceFiles source(SourceScan scan) {
        return index.files(scan);
    }

    /**
     * A legacy {@code IClassTransformer}, narrowed by {@code filter} when its targets are known.
     *
     * @param signature from its verdict, null unless it is pure
     * @param serial    whether no verdict calls it pure, so it runs one at a time
     * @param filter    which classes the transformer may handle
     */
    record Legacy(IClassTransformer transformer,
            GameLoader loader,
            @Nullable String signature,
            boolean serial,
            Predicate<ClassTarget> filter) implements ByteTransformer {

        @Override
        public String id() {
            return transformer.getClass().getName();
        }

        @Override
        public boolean handles(ClassTarget target) {
            return filter.test(target);
        }

        @Override
        public byte[] transform(String className, byte[] bytes) {
            String name = Transforms.binaryName(className);
            return serial
                    ? loader.transforms.serial(() -> loader.transforms.once(this, () -> transformer.transform(
                                    loader.untransformName(name), name, bytes)))
                    : transformer.transform(loader.untransformName(name), name, bytes);
        }

    }

    private record Slot(ByteTransformer.Band band, int number) { }

}
