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

import com.cleanroommc.cleanroom.boot.bedrock.AssetName;
import com.cleanroommc.cleanroom.boot.bedrock.Facets;
import com.cleanroommc.cleanroom.boot.bedrock.SourceIndex;
import com.cleanroommc.cleanroom.boot.bedrock.SourceScan;
import com.cleanroommc.cleanroom.boot.util.Parallelism;
import com.cleanroommc.cleanroom.strata.source.AssetPacks;
import com.cleanroommc.cleanroom.strata.source.AssetPacks.AssetPack;
import com.cleanroommc.cleanroom.strata.source.Discovery;
import com.cleanroommc.cleanroom.strata.source.StratumIndex;
import com.cleanroommc.cleanroom.strata.source.StratumProviders;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.Mapping;
import com.cleanroommc.cleanroom.util.Namespaced;
import com.cleanroommc.vectra.api.list.ints.IntList;
import com.cleanroommc.vectra.api.map.objs.Obj2BooleanMap;
import com.cleanroommc.vectra.api.map.objs.Obj2IntMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.apache.commons.io.IOUtils;
import org.apache.commons.io.function.IOSupplier;
import org.apache.commons.lang3.ArrayUtils;
import org.jspecify.annotations.Nullable;

import net.minecraft.client.resources.AbstractResourcePack;
import net.minecraft.client.resources.DefaultResourcePack;
import net.minecraft.client.resources.FallbackResourceManager;
import net.minecraft.client.resources.FileResourcePack;
import net.minecraft.client.resources.FolderResourcePack;
import net.minecraft.client.resources.IResource;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.client.resources.IResourcePack;
import net.minecraft.client.resources.LegacyV2Adapter;
import net.minecraft.client.resources.ResourceIndex;
import net.minecraft.client.resources.SimpleReloadableResourceManager;
import net.minecraft.client.resources.SimpleResource;
import net.minecraft.client.resources.data.IMetadataSection;
import net.minecraft.client.resources.data.MetadataSerializer;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.client.FMLFileResourcePack;
import net.minecraftforge.fml.client.FMLFolderResourcePack;
import net.minecraftforge.fml.common.FMLContainerHolder;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.lang.ref.Cleaner;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.SequencedSet;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

/**
 * The lookups behind one {@code SimpleReloadableResourceManager}, answered from name indexes.
 * <p>
 * Each pack is a layer. A pack Strata can list answers from its index, the default pack from the asset index and
 * Bedrock's inventory, and any other pack through {@link IResourcePack} as vanilla asks it. Lookups read one immutable
 * layer set from any thread, and a reload swaps the set whole.
 * <p>
 * Mods also add and remove packs in the lists of vanilla's {@code FallbackResourceManager}s. A lookup in a namespace
 * whose list changed takes the change in first.
 * <p>
 * A returned resource keeps its layer set open until it closes, or until nothing references it, so its data and
 * metadata come from the archives it was found in even when a reload replaces them.
 */
public final class StrataResourceManager implements IResourceManager {

    // Releases the layer sets of resources that callers drop without closing
    private static final Cleaner CLEANER = Cleaner.create(Thread.ofPlatform()
                    .name("cleanroom-strata-cleaner-0")
                    .priority(Thread.MAX_PRIORITY - 2)
                    .factory());
    private static final Set<Class<?>> LISTED = Set.of(FileResourcePack.class, FolderResourcePack.class,
            FMLFileResourcePack.class, FMLFolderResourcePack.class);
    // Guarded by itself, since indexing reads the whole asset index
    private static final Obj2ObjMap<ResourceIndex, StratumIndex> ASSET_INDEXES = Obj2ObjMap.weakIdentity();
    private static final Set<String> COSMETIC_METHODS = Set.of(Mapping.name("getPackImage", "func_110586_a"),
            Mapping.name("getPackName", "func_130077_b"), Mapping.name("getPackMetadata", "func_135058_a"));
    // Such as GroovyScript's, which only names and decorates a folder pack
    private static final ClassValue<Boolean> COSMETIC_SUBCLASSES = new ClassValue<>() {

        @Override
        protected Boolean computeValue(Class<?> type) {
            Class<?> current = type;
            while (current != null && !LISTED.contains(current)) {
                for (Method method : current.getDeclaredMethods()) {
                    if (!Modifier.isStatic(method.getModifiers())
                            && !method.isSynthetic()
                            && !COSMETIC_METHODS.contains(method.getName())) {
                        return false;
                    }
                }
                current = current.getSuperclass();
            }
            return current != null;
        }

    };

    private final Map<String, FallbackResourceManager> domains;
    private final MetadataSerializer serializer;
    private final Object lock = new Object();

    private volatile Generation current = new Generation(Layers.EMPTY);
    /**
     * How many times the layers changed
     */
    private volatile long published;
    /**
     * The packs of each namespace that the layers hold, written after the layers
     */
    private volatile Obj2ObjMap<String, IResourcePack[]> seen = Obj2ObjMap.concurrent();
    /**
     * Whether this manager feeds the ASSETS root
     */
    private volatile boolean feedsAssets;
    /**
     * The packs added since the reload began, null outside a reload.
     */
    private @Nullable List<Added> pending;
    /**
     * From {@link #begin} until {@link #publish} swapped the layers
     */
    private volatile boolean reloading;

    /**
     * @param domains vanilla's manager of each namespace, the live map, which other threads read during a reload
     */
    public StrataResourceManager(Map<String, FallbackResourceManager> domains, MetadataSerializer serializer) {
        this.domains = domains;
        this.serializer = serializer;
    }

    /**
     * The manager {@code manager} reads through, null for a manager outside Strata.
     */
    public static @Nullable StrataResourceManager of(IResourceManager manager) {
        if (manager instanceof StrataResourceManager strata) {
            return strata;
        }
        return manager instanceof SimpleReloadableResourceManager reloadable ? reloadable.strata() : null;
    }

    static StratumIndex indexed(ResourceIndex index) {
        Obj2ObjMap<String, Path> files = Obj2ObjMap.create();
        Path objects = null;
        for (String name : index.getResourceNames()) {
            int colon = name.indexOf(':');
            File file = colon < 0 ? null : index.getFile(new ResourceLocation(name));
            if (file != null) {
                files.put("assets/" + name.substring(0, colon) + '/' + name.substring(colon + 1), file.toPath());
                objects = objects != null ? objects : file.toPath().getParent().getParent();
            }
        }
        return StratumIndex.indexed(objects != null ? objects : Path.of("assets", "objects"), files.asMap());
    }

    /**
     * Runs every opener on workers and waits for them all. When the wait is interrupted, it closes what opened.
     */
    private static Obj2ObjMap<Path, Future<StratumIndex>> open(Obj2ObjMap<Path, Callable<StratumIndex>> opening) {
        Obj2ObjMap<Path, Future<StratumIndex>> opened = Obj2ObjMap.create();
        Semaphore budget = new Semaphore(Parallelism.threads());
        // Closing waits for the tasks, and an interrupt then cancels them and stays set
        try (ExecutorService executor = Executors.newThreadPerTaskExecutor(Thread.ofVirtual()
                        .name("cleanroom-strata-assets-", 0)
                        .factory())) {
            opening.forEach((path, open) -> opened.put(path,
                    executor.submit(() -> {
                        budget.acquire();
                        try {
                            return open.call();
                        } finally {
                            budget.release();
                        }
                    })));
        }
        if (Thread.currentThread().isInterrupted()) {
            opened.forEach((_, files) -> {
                if (files.state() == Future.State.SUCCESS) {
                    IOUtils.closeQuietly(files.resultNow());
                }
            });
            throw new IllegalStateException("Interrupted while opening resource packs");
        }
        return opened;
    }

    /**
     * One layer per pack, lowest first. Copies of one jar keep their positions and share one open file, and the listed
     * packs open in parallel. {@code mountedFolders} are folders the active layers already serve.
     */
    private static List<Layer> build(List<Added> all, ObjSet<Path> mountedFolders, @Nullable SourceIndex index) {
        ObjSet<Path> folders = ObjSet.create();
        folders.addAll(mountedFolders);
        for (Added pack : all) {
            if (pack.pack() instanceof NamespaceFolderPack folder) {
                folders.add(StratumProviders.canonical(folder.getResourcePackFile()));
            }
        }
        List<Added> added = all.stream()
                .filter(pack -> !NamespaceFolderPack.replaces(unadapted(pack.pack()), folders))
                .toList();
        Path[] paths = new Path[added.size()];
        for (int i = 0; i < added.size(); i++) {
            IResourcePack listed = listed(added.get(i).pack());
            File file = listed == null ? null : ((AbstractResourcePack) listed).getResourcePackFile();
            if (file != null && file.exists()) {
                paths[i] = StratumProviders.canonical(file);
            }
        }
        Obj2ObjMap<Path, Callable<StratumIndex>> opening = Obj2ObjMap.create();
        for (int i = 0; i < paths.length; i++) {
            Path path = paths[i];
            if (path != null) {
                boolean mounted = listed(added.get(i).pack()) instanceof NamespaceFolderPack;
                opening.putIfAbsent(path, () -> mounted
                                ? StratumIndex.mounted(path)
                                : StratumIndex.openPack(path, true));
            }
        }
        Obj2ObjMap<Path, Future<StratumIndex>> opened = open(opening);
        List<Layer> layers = new ArrayList<>(added.size());
        for (int i = 0; i < added.size(); i++) {
            Added pack = added.get(i);
            Future<StratumIndex> files = paths[i] == null ? null : opened.get(paths[i]);
            if (files == null || files.state() != Future.State.SUCCESS) {
                if (files != null) {
                    CleanroomLog.strata()
                            .warn("Couldn't list resource pack {}, so it is asked file by file: {}", paths[i],
                                    files.exceptionNow().toString());
                }
                layers.add(unlisted(pack, index));
                continue;
            }
            String modId = listed(pack.pack()) instanceof FMLContainerHolder holder
                    ? holder.getFMLContainer().getModId()
                    : null;
            layers.add(new Listed(pack.pack(), pack.pack().getPackName(), pack.domains(), files.resultNow(),
                    pack.pack() instanceof LegacyV2Adapter, modId));
        }
        return layers;
    }

    /**
     * Sorts the mods' packs into the order the mods band holds in DATA, within the slots they already fill, so the
     * resource packs above them and the game's own packs below keep their places.
     */
    private static List<Added> ordered(List<Added> added) {
        Obj2IntMap<String> ranks = Obj2IntMap.create();
        List<Set<String>> mods = StratumProviders.modOrder();
        for (int i = 0; i < mods.size(); i++) {
            for (String id : mods.get(i)) {
                ranks.put(id, i);
            }
        }
        IntList slots = IntList.create();
        List<Added> packs = new ArrayList<>();
        for (int i = 0; i < added.size(); i++) {
            if (rank(added.get(i), ranks) >= 0) {
                slots.add(i);
                packs.add(added.get(i));
            }
        }
        packs.sort(Comparator.comparingInt(pack -> rank(pack, ranks)));
        List<Added> out = new ArrayList<>(added);
        for (int i = 0; i < slots.size(); i++) {
            out.set(slots.get(i), packs.get(i));
        }
        return out;
    }

    /**
     * @return -1 for a pack no ranked mod owns
     */
    private static int rank(Added added, Obj2IntMap<String> ranks) {
        return listed(added.pack()) instanceof FMLContainerHolder holder
                ? ranks.getOrDefault(holder.getFMLContainer().getModId(), -1)
                : -1;
    }

    /**
     * The pack itself, or the one {@code LegacyV2Adapter} wraps, when it is a {@link NamespaceFolderPack}, its class is
     * one Strata can list, or a subclass of one that overrides only its image, metadata and name.
     */
    private static @Nullable IResourcePack listed(IResourcePack pack) {
        IResourcePack inner = unadapted(pack);
        return inner instanceof NamespaceFolderPack
                || LISTED.contains(inner.getClass())
                || COSMETIC_SUBCLASSES.get(inner.getClass())
                ? inner
                : null;
    }

    private static IResourcePack unadapted(IResourcePack pack) {
        return pack instanceof LegacyV2Adapter adapter ? adapter.getUnadaptedPack() : pack;
    }

    private static Layer unlisted(Added added, @Nullable SourceIndex index) {
        if (index != null
                && added.pack().getClass() == DefaultResourcePack.class
                && ((DefaultResourcePack) added.pack()).getResourceIndex().getClass() == ResourceIndex.class) {
            DefaultResourcePack pack = (DefaultResourcePack) added.pack();
            Obj2ObjMap<String, List<SourceScan>> sources = Obj2ObjMap.create();
            for (SourceScan scan : index.sources()) {
                Set<String> namespaces = scan.facet(Facets.ASSETS);
                if (namespaces != null) {
                    for (String namespace : added.domains()) {
                        if (namespaces.contains(namespace)) {
                            sources.computeIfAbsent(namespace, _ -> new ArrayList<>()).add(scan);
                        }
                    }
                }
            }
            return new Default(pack, added.domains(), pack.getResourceIndex(), index, sources);
        }
        return new Foreign(added.pack(), added.domains());
    }

    private static Domain domain(Obj2ObjMap<String, Domain> byDomain, Namespaced location) throws IOException {
        Domain domain = byDomain.get(location.namespace());
        if (domain == null) {
            throw new FileNotFoundException(location.toString());
        }
        if (location.path().contains("..")) {
            throw new IOException("Invalid relative path to resource: " + location);
        }
        return domain;
    }

    /**
     * The start of {@code reloadResources}. Packs added from here on wait for {@link #publish}.
     */
    public void begin() {
        synchronized (lock) {
            pending = new ArrayList<>();
            reloading = true;
        }
    }

    /**
     * {@code reloadResourcePack}, with the namespaces the pack reported. Outside a reload, the pack goes on top at once,
     * and the ASSETS root sees it from its next reload.
     */
    public void add(IResourcePack pack, Set<String> domains) {
        Added added = new Added(pack, Set.copyOf(domains));
        synchronized (lock) {
            if (pending != null) {
                pending.add(added);
                return;
            }
            Obj2ObjMap<String, IResourcePack[]> next = Obj2ObjMap.create();
            for (String namespace : added.domains()) {
                IResourcePack[] packs = packs(namespace);
                if (packs != null) {
                    // Vanilla's list holds the pack already, but its layer goes on top below
                    int own = ArrayUtils.lastIndexOf(packs, pack);
                    IResourcePack[] others = own < 0 ? packs : ArrayUtils.remove(packs, own);
                    adopt(namespace, others);
                    next.put(namespace, ArrayUtils.add(others, pack));
                }
            }
            List<Layer> built = build(List.of(added), mounted(), SourceIndex.current());
            if (!built.isEmpty()) {
                replace(current.layers().with(built.getFirst()));
            }
            seen.putAll(next);
        }
    }

    /**
     * Opens every pack added since {@link #begin}, swaps in the new layers and closes the old ones.
     *
     * @param publishAssets whether the ASSETS root reads these packs, which only the game's own manager feeds
     */
    public void publish(boolean publishAssets) {
        List<Added> added;
        synchronized (lock) {
            added = pending == null ? List.of() : pending;
            pending = null;
        }
        Obj2ObjMap<String, IResourcePack[]> packs = Obj2ObjMap.concurrent();
        for (Added pack : added) {
            for (String namespace : pack.domains()) {
                packs.put(namespace, ArrayUtils.add(packs.getOrDefault(namespace, DomainPacks.NONE), pack.pack()));
            }
        }
        Layers next = Layers.of(build(publishAssets ? ordered(added) : added, ObjSet.of(), SourceIndex.current()));
        Generation previous;
        synchronized (lock) {
            previous = current;
            current = new Generation(next);
            // A list a mod edited during the reload differs from these packs, so the next lookup takes the edit in
            seen = packs;
            reloading = false;
            published++;
            feedsAssets = publishAssets;
            if (publishAssets) {
                AssetPacks.update(assetPacks(), assetIndex());
            }
        }
        previous.retire();
    }

    /**
     * Changes each time the layers change, by a reload or a pack added outside one.
     */
    public long published() {
        adoptAll();
        return published;
    }

    /**
     * The listed packs, lowest first, which the ASSETS root borrows. Copies of one jar merge at their highest position.
     */
    public List<AssetPack> assetPacks() {
        Obj2ObjMap<StratumIndex, Listed> highest = Obj2ObjMap.identity();
        Obj2ObjMap<StratumIndex, SequencedSet<String>> modIds = Obj2ObjMap.identity();
        List<Layer> order = current.layers().served();
        for (Layer layer : order) {
            if (layer instanceof Listed listed) {
                highest.put(listed.files(), listed);
                SequencedSet<String> ids = modIds.computeIfAbsent(listed.files(), _ -> new LinkedHashSet<>());
                if (listed.modId() != null) {
                    ids.add(listed.modId());
                }
            }
        }
        List<AssetPack> packs = new ArrayList<>();
        for (Layer layer : order) {
            if (layer instanceof Listed listed && highest.get(listed.files()) == listed) {
                packs.add(new AssetPack(listed.packName(), listed.files(), modIds.get(listed.files()),
                        listed.legacy()));
            }
        }
        return packs;
    }

    /**
     * The launcher's asset index, when the default pack reads it.
     */
    public @Nullable StratumIndex assetIndex() {
        for (Layer layer : current.layers().order()) {
            if (layer instanceof Default fallback) {
                synchronized (ASSET_INDEXES) {
                    return ASSET_INDEXES.computeIfAbsent(fallback.assets(), StrataResourceManager::indexed);
                }
            }
        }
        return null;
    }

    /**
     * The namespaces that packs Strata can't list declare, which the ASSETS root never sees.
     */
    public Set<String> foreignDomains() {
        adoptAll();
        return current.layers().foreignDomains();
    }

    /**
     * Whether a pack Strata can't list holds {@code location}.
     */
    public boolean foreignHolds(ResourceLocation location) {
        try (Generation generation = acquire(location.getNamespace())) {
            Layers layers = generation.layers();
            if (layers.foreignDomains().contains(location.getNamespace())) {
                for (Layer layer : layers.byDomain().get(location.getNamespace()).layers) {
                    if (layer instanceof Foreign && layer.find(location, null) >= 0) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    @Override
    public Set<String> getResourceDomains() {
        adoptAll();
        return current.layers().byDomain().asMap().keySet();
    }

    @Override
    public IResource getResource(ResourceLocation location) throws IOException {
        return resource(location);
    }

    /**
     * Whether any pack holds {@code location}, without opening it.
     */
    public boolean has(ResourceLocation location) {
        try (Generation generation = acquire(location.getNamespace())) {
            Domain domain = generation.layers().byDomain().get(location.getNamespace());
            if (domain == null) {
                return false;
            }
            AssetName name = new AssetName(location.getNamespace(), location.getPath());
            for (int i = domain.top(location.getPath()); i >= 0; i = domain.below(i, location.getPath())) {
                if (domain.layers[i].find(location, name) >= 0) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Whether any pack may hold a file under {@code directory}, which ends with {@code /}. A pack Strata can't list
     * always may. Answered once per namespace and directory until the packs change.
     */
    public boolean hasUnder(String namespace, String directory) {
        try (Generation generation = acquire(namespace)) {
            Layers layers = generation.layers();
            return layers.directories().computeIfAbsent(namespace + ':' + directory, _ -> {
                Domain domain = layers.byDomain().get(namespace);
                if (domain != null) {
                    for (Layer layer : domain.layers) {
                        if (layer.holdsUnder(namespace, directory)) {
                            return true;
                        }
                    }
                }
                return false;
            });
        }
    }

    @Override
    public List<IResource> getAllResources(ResourceLocation location) throws IOException {
        return location instanceof LoadedLang ? List.of() : resources(location);
    }

    private ObjSet<Path> mounted() {
        ObjSet<Path> mounted = ObjSet.create();
        for (Layer layer : current.layers().order()) {
            if (layer instanceof Listed listed && listed.files().mounted()) {
                mounted.add(listed.files().path());
            }
        }
        return mounted;
    }

    private void replace(Layers layers) {
        current.replace(layers);
        published++;
        if (feedsAssets) {
            AssetPacks.update(assetPacks(), assetIndex());
        }
    }

    private IResourcePack @Nullable [] packs(String namespace) {
        FallbackResourceManager domain = domains.get(namespace);
        return domain == null ? null : domain.packs();
    }

    private void adoptAll() {
        domains.keySet().forEach(this::adopt);
    }

    /**
     * Rebuilds {@code namespace}'s layers when a mod changed its pack list. A reload replaces every layer anyway.
     */
    private void adopt(String namespace) {
        if (reloading || holds(namespace, packs(namespace))) {
            return;
        }
        synchronized (lock) {
            if (!reloading) {
                adopt(namespace, packs(namespace));
            }
        }
    }

    private void adopt(String namespace, IResourcePack @Nullable [] packs) {
        if (holds(namespace, packs)) {
            return;
        }
        List<Added> added = new ArrayList<>(packs.length);
        for (IResourcePack pack : packs) {
            if (pack != null) {
                added.add(new Added(pack, Set.of(namespace)));
            }
        }
        List<Layer> order = new ArrayList<>(current.layers().order());
        List<Layer> layers = new ArrayList<>(added.size());
        int above = order.size();
        for (Added pack : (feedsAssets ? ordered(added) : added).reversed()) {
            int known = order.size() - 1;
            while (known >= 0 && order.get(known).pack() != pack.pack()) {
                known--;
            }
            if (known < 0) {
                List<Layer> built = build(List.of(pack), mounted(), SourceIndex.current());
                if (built.isEmpty()) {
                    continue;
                }
                known = above;
                order.add(known, built.getFirst());
            }
            above = known;
            layers.addFirst(order.get(known));
        }
        replace(current.layers().with(order, namespace, layers));
        seen.put(namespace, packs);
    }

    /**
     * Whether the layers hold {@code packs} for {@code namespace}, true also when vanilla has no list for it.
     */
    private boolean holds(String namespace, IResourcePack @Nullable [] packs) {
        Obj2ObjMap<String, IResourcePack[]> seen = this.seen;
        IResourcePack[] last = seen.getOrDefault(namespace, DomainPacks.NONE);
        if (packs == null || packs == last) {
            return true;
        }
        if (!Arrays.equals(packs, last)) {
            return false;
        }
        // The next lookup then only compares the arrays by identity
        seen.computeIfPresent(namespace, (_, now) -> now == last ? packs : now);
        return true;
    }

    private IResource resource(ResourceLocation location) throws IOException {
        try (Generation generation = acquire(location.getNamespace())) {
            Domain domain = domain(generation.layers().byDomain(), location);
            AssetName name = new AssetName(location.getNamespace(), location.getPath());
            for (int i = domain.top(location.getPath()); i >= 0; i = domain.below(i, location.getPath())) {
                long found = domain.layers[i].find(location, name);
                if (found >= 0) {
                    return new Resource(location, domain.layers[i].open(location, name, found), domain, i,
                            domain.layers.length - 1, generation);
                }
            }
        }
        throw new FileNotFoundException(location.toString());
    }

    private List<IResource> resources(ResourceLocation location) throws IOException {
        List<IResource> resources = new ArrayList<>();
        try (Generation generation = acquire(location.getNamespace())) {
            Domain domain = domain(generation.layers().byDomain(), location);
            Layer[] layers = domain.layers;
            AssetName name = new AssetName(location.getNamespace(), location.getPath());
            for (int i = 0; i < layers.length; i++) {
                long found = layers[i].find(location, name);
                if (found >= 0) {
                    resources.add(new Resource(location, layers[i].open(location, name, found), domain, i, i,
                            generation));
                }
            }
        } catch (IOException | RuntimeException | Error e) {
            resources.forEach(resource -> IOUtils.closeQuietlySuppress(resource, e));
            throw e;
        }
        if (resources.isEmpty()) {
            throw new FileNotFoundException(location.toString());
        }
        return resources;
    }

    /**
     * Counts a reader of {@code namespace} in on the current generation. A retired generation takes no new readers, and
     * the next one is already current by the time it retires.
     */
    private Generation acquire(String namespace) {
        adopt(namespace);
        while (true) {
            Generation generation = current;
            int state = generation.state.get();
            if (state >= 0 && generation.state.compareAndSet(state, state + 1)) {
                return generation;
            }
            Thread.onSpinWait();
        }
    }

    private sealed interface Layer {

        IResourcePack pack();

        String packName();

        Set<String> domains();

        /**
         * @param name {@code location} as an archive entry name
         * @return where the layer holds {@code location} for {@link #open}, or -1 when it doesn't
         */
        long find(ResourceLocation location, AssetName name);

        InputStream open(ResourceLocation location, AssetName name, long found) throws IOException;

        /**
         * Opens {@code location} when the layer holds it, also after a reload closed the layer.
         */
        default @Nullable InputStream openIfHeld(ResourceLocation location, AssetName name) throws IOException {
            long found = find(location, name);
            return found < 0 ? null : open(location, name, found);
        }

        /**
         * False only when the layer surely holds nothing under {@code directory}.
         */
        boolean holdsUnder(String namespace, String directory);

    }

    /**
     * A lang file whose lines {@code Locale} already took from Strata, so {@link #getAllResources} finds nothing for it. A
     * mod that asks the packs themselves still reads the file.
     */
    public static final class LoadedLang extends ResourceLocation {

        public LoadedLang(Namespaced file) {
            super(file.namespace(), file.path());
        }

    }

    private record Added(IResourcePack pack, Set<String> domains) { }

    /**
     * A namespace's layers, lowest first. Once two or more of them list their files under the names they are asked for,
     * the first lookup indexes which of those layers holds each file highest, so a lookup skips the rest.
     */
    private static final class Domain {

        final Layer[] layers;
        private final String prefix;
        private final int[] unindexed;

        private volatile @Nullable Obj2IntMap<String> highest;

        Domain(String name, Layer[] layers) {
            this.layers = layers;
            this.prefix = "assets/" + name + '/';
            this.unindexed = IntStream.range(0, layers.length).filter(i -> !indexed(layers[i])).toArray();
        }

        private static boolean indexed(Layer layer) {
            return layer instanceof Listed listed && !listed.legacy();
        }

        /**
         * The highest layer that may hold {@code path}, or -1.
         */
        int top(String path) {
            return below(layers.length, path);
        }

        /**
         * The highest layer below {@code layer} that may hold {@code path}, or -1.
         */
        int below(int layer, String path) {
            if (layers.length - unindexed.length < 2) {
                return layer - 1;
            }
            int listed = highest().getOrDefault(path, -1);
            // The index names the highest layer alone, so any layer below that one may hold the file too
            if (listed >= layer) {
                return layer - 1;
            }
            for (int i = unindexed.length - 1; i >= 0; i--) {
                if (unindexed[i] < layer) {
                    return Math.max(listed, unindexed[i]);
                }
            }
            return listed;
        }

        private Obj2IntMap<String> highest() {
            Obj2IntMap<String> built = highest;
            if (built != null) {
                return built;
            }
            synchronized (this) {
                if (highest == null) {
                    Obj2IntMap<String> index = Obj2IntMap.create();
                    for (int i = 0; i < layers.length; i++) {
                        if (indexed(layers[i])) {
                            for (String file : ((Listed) layers[i]).files().files(prefix)) {
                                index.put(file.substring(prefix.length()), i);
                            }
                        }
                    }
                    highest = index;
                }
                return highest;
            }
        }

    }

    /**
     * @param byDomain       each namespace's layers, lowest first
     * @param foreignDomains the namespaces packs Strata can't list declare
     * @param edited         {@code byDomain} for the namespaces whose pack list a mod changed
     * @param directories    {@link #hasUnder}'s answers for these layers
     */
    private record Layers(List<Layer> order,
            Obj2ObjMap<String, Domain> byDomain,
            Set<String> foreignDomains,
            Map<String, List<Layer>> edited,
            Obj2BooleanMap<String> directories) implements AutoCloseable {

        static final Layers EMPTY = of(List.of());

        static Layers of(List<Layer> order) {
            return of(order, Map.of());
        }

        private static Layers of(List<Layer> order, Map<String, List<Layer>> edited) {
            Obj2ObjMap<String, List<Layer>> byDomain = Obj2ObjMap.create();
            for (Layer layer : order) {
                for (String domain : layer.domains()) {
                    byDomain.computeIfAbsent(domain, _ -> new ArrayList<>()).add(layer);
                }
            }
            edited.forEach(byDomain::put);
            Obj2ObjMap<String, Domain> all = Obj2ObjMap.create();
            Set<String> foreignDomains = new HashSet<>();
            byDomain.forEach((domain, layers) -> {
                if (!layers.isEmpty()) {
                    Layer[] array = layers.toArray(Layer[]::new);
                    all.put(domain, new Domain(domain, array));
                    for (Layer layer : array) {
                        if (layer instanceof Foreign) {
                            foreignDomains.add(domain);
                            break;
                        }
                    }
                }
            });
            return new Layers(order, Obj2ObjMap.copyOf(all), Set.copyOf(foreignDomains), edited,
                    Obj2BooleanMap.concurrent());
        }

        @Override
        public void close() {
            ObjSet<StratumIndex> closed = ObjSet.create();
            for (Layer layer : order) {
                if (layer instanceof Listed listed && closed.add(listed.files())) {
                    try {
                        listed.files().close();
                    } catch (IOException e) {
                        CleanroomLog.strata().warn("Could not close {}: {}", listed.files(), e.toString());
                    }
                }
            }
        }

        Layers with(Layer layer) {
            List<Layer> order = new ArrayList<>(this.order);
            order.add(layer);
            Map<String, List<Layer>> edited = new HashMap<>(this.edited);
            for (String domain : layer.domains()) {
                edited.computeIfPresent(domain, (_, layers) -> {
                    List<Layer> topped = new ArrayList<>(layers);
                    topped.add(layer);
                    return topped;
                });
            }
            return of(order, edited);
        }

        Layers with(List<Layer> order, String domain, List<Layer> layers) {
            Map<String, List<Layer>> edited = new HashMap<>(this.edited);
            edited.put(domain, layers);
            return of(order, edited);
        }

        /**
         * The layers in {@code order} that a namespace still reads. One a mod removed stays in {@code order}, which
         * closes its files.
         */
        List<Layer> served() {
            if (edited.isEmpty()) {
                return order;
            }
            ObjSet<Layer> served = ObjSet.identity();
            byDomain.forEach((_, domain) -> List.of(domain.layers).forEach(served::add));
            return order.stream().filter(served::contains).toList();
        }

    }

    /**
     * @param legacy whether the pack sits behind {@code LegacyV2Adapter}, which renames lang files
     * @param modId  the mod whose pack it is, null for a resource pack
     */
    private record Listed(IResourcePack pack,
            String packName,
            Set<String> domains,
            StratumIndex files,
            boolean legacy,
            @Nullable String modId) implements Layer {

        @Override
        public long find(ResourceLocation location, AssetName name) {
            return files.find(entry(location, name));
        }

        @Override
        public InputStream open(ResourceLocation location, AssetName name, long found) {
            AssetName entry = entry(location, name);
            // A reload may close the files before the stream is read, which then reads a fresh copy
            return new Deferred(() -> files.readEvenIfClosed(entry, found));
        }

        @Override
        public @Nullable InputStream openIfHeld(ResourceLocation location, AssetName name) throws IOException {
            AssetName entry = entry(location, name);
            try {
                long found = files.find(entry);
                return found < 0 ? null : new Deferred(() -> files.readEvenIfClosed(entry, found));
            } catch (IllegalStateException closed) {
                try {
                    return new ByteArrayInputStream(files.readEvenIfClosed(entry.toString()));
                } catch (NoSuchFileException missing) {
                    return null;
                }
            }
        }

        @Override
        public boolean holdsUnder(String namespace, String directory) {
            return !files.files("assets/" + namespace + "/" + directory).isEmpty();
        }

        private AssetName entry(Namespaced location, AssetName name) {
            return legacy ? new AssetName(location.namespace(), Discovery.legacyLang(location.path())) : name;
        }

    }

    /**
     * {@code DefaultResourcePack}: the asset index, then the game loader's sources, which answer for
     * {@code Class.getResource} in the same order. A namespace no indexed source holds is asked of the pack.
     */
    private record Default(DefaultResourcePack pack,
            Set<String> domains,
            ResourceIndex assets,
            SourceIndex index,
            Obj2ObjMap<String, List<SourceScan>> sources) implements Layer {

        private static @Nullable SourceScan source(List<SourceScan> scans, String name) {
            for (SourceScan scan : scans) {
                if (scan.has(name)) {
                    return scan;
                }
            }
            return null;
        }

        @Override
        public String packName() {
            return pack.getPackName();
        }

        @Override
        public long find(ResourceLocation location, AssetName name) {
            List<SourceScan> scans = sources.get(location.getNamespace());
            if (scans == null) {
                return pack.resourceExists(location) ? 0 : -1;
            }
            return assets.isFileExisting(location) || source(scans, name.toString()) != null ? 0 : -1;
        }

        @Override
        public boolean holdsUnder(String namespace, String directory) {
            List<SourceScan> scans = sources.get(namespace);
            if (scans == null) {
                return true;
            }
            for (SourceScan scan : scans) {
                if (!scan.files("assets/" + namespace + "/" + directory).isEmpty()) {
                    return true;
                }
            }
            String prefix = namespace + ':' + directory;
            for (String indexed : assets.getResourceNames()) {
                if (indexed.startsWith(prefix)) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public InputStream open(ResourceLocation location, AssetName asset, long found) throws IOException {
            String name = asset.toString();
            List<SourceScan> scans = sources.get(location.getNamespace());
            if (scans == null) {
                return pack.getInputStream(location);
            }
            File file = assets.getFile(location);
            if (file != null && file.isFile()) {
                return new FileInputStream(file);
            }
            SourceScan scan = source(scans, name);
            if (scan == null) {
                throw new FileNotFoundException(location.getPath());
            }
            return new Deferred(() -> index.files(scan).read(name));
        }

    }

    /**
     * A pack only {@link IResourcePack} can answer. Every thread asks these packs under one lock, since they may not be
     * thread-safe.
     */
    private record Foreign(IResourcePack pack, Set<String> domains) implements Layer {

        // A caller may hold a mod's lock, so these never wait on the client thread
        private static final Object LOCK = new Object();

        @Override
        public String packName() {
            return pack.getPackName();
        }

        @Override
        public long find(ResourceLocation location, @Nullable AssetName name) {
            synchronized (LOCK) {
                return pack.resourceExists(location) ? 0 : -1;
            }
        }

        @Override
        public InputStream open(ResourceLocation location, AssetName name, long found) throws IOException {
            // Read whole, since two streams of one pack may share a channel
            synchronized (LOCK) {
                try (InputStream in = pack.getInputStream(location)) {
                    return new ByteArrayInputStream(in.readAllBytes());
                }
            }
        }

        @Override
        public boolean holdsUnder(String namespace, String directory) {
            return true;
        }

    }

    /**
     * Reads its file whole on the first read.
     */
    private static final class Deferred extends InputStream {

        private final IOSupplier<byte[]> bytes;

        private @Nullable InputStream in;
        private boolean closed;

        Deferred(IOSupplier<byte[]> bytes) {
            this.bytes = bytes;
        }

        @Override
        public int read() throws IOException {
            return in().read();
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            return in().read(b, off, len);
        }

        @Override
        public long skip(long n) throws IOException {
            return in().skip(n);
        }

        @Override
        public int available() throws IOException {
            return in().available();
        }

        /**
         * Hands the bytes over whole when nothing was read yet.
         */
        @Override
        public synchronized byte[] readAllBytes() throws IOException {
            if (closed || in != null) {
                return in().readAllBytes();
            }
            byte[] all = bytes.get();
            in = InputStream.nullInputStream();
            return all;
        }

        @Override
        public byte[] readNBytes(int len) throws IOException {
            return in().readNBytes(len);
        }

        @Override
        public int readNBytes(byte[] b, int off, int len) throws IOException {
            return in().readNBytes(b, off, len);
        }

        @Override
        public long transferTo(OutputStream out) throws IOException {
            return in().transferTo(out);
        }

        @Override
        public synchronized void close() {
            closed = true;
            in = null;
        }

        private synchronized InputStream in() throws IOException {
            if (closed) {
                throw new IOException("Stream is closed");
            }
            if (in == null) {
                in = new ByteArrayInputStream(bytes.get());
            }
            return in;
        }

    }

    /**
     * The reader count, with the sign bit set once retired. One Cleaner registration per generation avoids per-resource
     * Cleaner contention while still closing packs if callers drop resources without closing them.
     */
    private static final class Generation implements AutoCloseable {

        private static final int RETIRED = Integer.MIN_VALUE;

        private final AtomicInteger state = new AtomicInteger();
        // The Cleaner's action holds this alone, since holding the generation would keep it reachable
        private final AtomicReference<Layers> layers;
        private final Cleaner.Cleanable cleanable;

        Generation(Layers layers) {
            AtomicReference<Layers> held = new AtomicReference<>(layers);
            this.layers = held;
            this.cleanable = CLEANER.register(this, () -> held.get().close());
        }

        @Override
        public void close() {
            if (state.decrementAndGet() == RETIRED) {
                cleanable.clean();
            }
        }

        Layers layers() {
            return layers.get();
        }

        void replace(Layers next) {
            layers.set(next);
        }

        void retain() {
            state.incrementAndGet();
        }

        void retire() {
            if (state.getAndUpdate(readers -> readers | RETIRED) == 0) {
                cleanable.clean();
            }
        }

    }

    /**
     * Looks up its metadata only when asked, in the layers from {@code top} down to its own as vanilla orders them, since
     * few kinds of resource have any.
     */
    private final class Resource extends SimpleResource {

        private final Domain domain;
        private final int bottom;
        private final int top;
        private final Generation generation;

        private boolean released;
        private boolean looked;
        private @Nullable InputStream metadata;
        private boolean parsed;
        private @Nullable JsonObject json;

        Resource(ResourceLocation location, InputStream stream, Domain domain, int bottom, int top,
                Generation generation) {
            super(domain.layers[bottom].packName(), location, stream, null, serializer);
            this.domain = domain;
            this.bottom = bottom;
            this.top = top;
            this.generation = generation;
            generation.retain();
        }

        @Override
        public boolean hasMetadata() {
            return metadata() != null;
        }

        @Override
        public <T extends IMetadataSection> @Nullable T getMetadata(String sectionName) {
            JsonObject json = json();
            return json == null ? null : serializer.parseMetadataSection(sectionName, json);
        }

        @Override
        public void close() throws IOException {
            try (InputStream _ = metadata) {
                super.close();
            } finally {
                release();
            }
        }

        private synchronized void release() {
            if (!released) {
                released = true;
                generation.close();
            }
        }

        private synchronized @Nullable InputStream metadata() {
            if (!looked) {
                looked = true;
                String namespace = getResourceLocation().getNamespace();
                String path = getResourceLocation().getPath() + ".mcmeta";
                int i = domain.below(top + 1, path);
                if (i < bottom) {
                    return null;
                }
                ResourceLocation location = new ResourceLocation(namespace, path);
                AssetName name = new AssetName(namespace, path);
                try {
                    for (; i >= bottom && metadata == null; i = domain.below(i, path)) {
                        metadata = domain.layers[i].openIfHeld(location, name);
                    }
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
            return metadata;
        }

        private synchronized @Nullable JsonObject json() {
            if (!parsed) {
                parsed = true;
                InputStream metadata = metadata();
                if (metadata != null) {
                    try (Reader reader = new InputStreamReader(metadata, StandardCharsets.UTF_8)) {
                        json = JsonParser.parseReader(reader).getAsJsonObject();
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                }
            }
            return json;
        }

    }

}
