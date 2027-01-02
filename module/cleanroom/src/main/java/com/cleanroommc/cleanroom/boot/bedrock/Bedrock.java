/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.bedrock;

import com.cleanroommc.cleanroom.boot.args.LaunchContext;
import com.cleanroommc.cleanroom.boot.bedrock.Source.Origin;
import com.cleanroommc.cleanroom.boot.scala.ScalaRuntimes;
import com.cleanroommc.cleanroom.boot.util.LaunchProgress;
import com.cleanroommc.cleanroom.boot.util.Parallelism;
import com.cleanroommc.cleanroom.cache.Cache;
import com.cleanroommc.cleanroom.cache.Instance;
import com.cleanroommc.cleanroom.util.AtomicFiles;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.Digests;
import com.cleanroommc.cleanroom.util.RelativelyOrdered;
import com.cleanroommc.cleanroom.util.Walk;
import com.cleanroommc.vectra.api.map.objs.Obj2BooleanMap;
import com.cleanroommc.vectra.api.map.objs.Obj2LongMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;
import com.cleanroommc.vectra.api.multimap.longs.Long2ObjMultimap;
import com.cleanroommc.vectra.api.set.objs.ObjOrderedSet;
import com.cleanroommc.vectra.api.set.objs.ObjSet;
import com.cleanroommc.vectra.map.objs.Obj2ObjLinkedMap;

import com.google.common.util.concurrent.Uninterruptibles;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import it.unimi.dsi.fastutil.objects.Object2ObjectArrayMap;
import org.apache.commons.io.IOUtils;
import org.apache.maven.artifact.versioning.ComparableVersion;
import org.jspecify.annotations.Nullable;

import net.minecraft.launchwrapper.ITweaker;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.CRC32C;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Finds every source of the instance, reads what each holds and freezes one index, before the game loader exists.
 * A primer reads the index through {@link com.cleanroommc.cleanroom.boot.primer.StartContext#index()}.
 * Other callers use {@link SourceIndex#current()}, which returns null until the scan succeeds.
 * The launcher owns the index and its open files. Leave them open.
 * <p>
 * Use {@link SourceFiles#open} to open a separate source or implement {@link SourceDigestService} to
 * contribute to the scan.
 * <p>
 * The {@code cleanroom.bedrock.*} and {@code cleanroom.threads} system properties configure the scan.
 */
public final class Bedrock {

    private static final String MC_VERSION = "1.12.2";
    private static final String FILE_DIRECTOR = "net.jan.moddirector.core.ModDirector";
    private static final String CONTAINED_DEPS = "ContainedDeps";
    private static final String JIJ = "META-INF/jij/";
    private static final String VERSION_RANGE = "Version-Range";
    private static final String REQUIRED_BY = "Required-By";
    private static final String SHA_256 = "SHA-256";
    private static final String READER_SERVICE = "META-INF/services/" + SourceDigestService.class.getName();
    // By name, since crash digesters read the index and so sit above Bedrock
    private static final String CRASH_SERVICE = "META-INF/services/com.cleanroommc.cleanroom.boot.crash.CrashDigestService";
    // 2000-01-01, which FAT's two-second resolution keeps exactly
    private static final Pattern SNAPSHOT_TIMESTAMP = Pattern.compile("\\d{8}\\.\\d{6}");

    private static volatile CompletableFuture<?> persisted = CompletableFuture.completedFuture(null);

    private static volatile ClassLoader serviceLoader = Bedrock.class.getClassLoader();

    private static final ExecutorService POOL = pool();

    private Bedrock() { }

    /**
     * @param classpath the classpath {@code Main} built, without the boot libraries
     * @param scala     where the Scala that the mods need comes from
     * @throws ScanReport when a scan root holds broken files, a mod id is in more than one jar,
     *                    or participants can't be ordered, naming each one
     */
    public static SourceIndex scan(LaunchContext launch, List<Path> classpath, ScalaRuntimes scala) {
        long start = System.nanoTime();
        serviceLoader = Bedrock.class.getClassLoader();
        LaunchProgress.stage(LaunchProgress.Stage.LOCATE);
        Path gameDir = launch.gameDir();
        int depth = Integer.getInteger("cleanroom.bedrock.depth", 1);
        ObjSet<String> skip = ObjSet.create();
        split(System.getProperty("cleanroom.bedrock.skip", "")).forEach(skip::add);

        List<Path> roots = split(System.getProperty("cleanroom.bedrock.roots",
                "mods" + File.pathSeparator + "mods/" + MC_VERSION))
                .stream()
                .map(root -> gameDir.resolve(root).toAbsolutePath().normalize())
                .toList();

        List<String> problems = broken(roots, depth, skip);
        Map<Path, JsonObject> lists = modLists(gameDir, launch.arguments().value(LaunchContext.MOD_LIST_FILE));
        ObjOrderedSet<Path> repositories = repositories(gameDir, lists.values());
        moveListedModsBack(gameDir, lists, repositories);

        Supplier<Obj2ObjOrderedMap<Path, Source>> locate = () -> {
            Obj2ObjOrderedMap<Path, Source> located = Obj2ObjMap.linked();
            locateClasspath(classpath, located);
            locateDevNested(located);
            for (Path root : roots) {
                locateRoot(root, depth, skip, located);
            }
            locateArguments(gameDir, launch.arguments().value(LaunchContext.MODS), located);
            locateModList(gameDir, launch.arguments().value(LaunchContext.MOD_LIST_FILE), lists, repositories, located);
            return distinct(located);
        };
        Obj2ObjOrderedMap<Path, Source> sources = locate.get();

        boolean development = sources.valueStream()
                .anyMatch(source -> source.origin() == Origin.GAME && Files.isDirectory(source.path()));
        boolean persist = Boolean.parseBoolean(System.getProperty("cleanroom.bedrock.cache",
                Boolean.toString(!development)));

        Cache packs = Cache.instance(gameDir).namespace("bedrock");
        Cache global = Cache.global().namespace("bedrock");
        PackStore store = new PackStore(packs, persist);

        LaunchProgress.stage(LaunchProgress.Stage.READ);
        List<SourceScan> scans = read(sources.valueStream().toList(), store);
        Obj2BooleanMap<Path> installed = fileDirector(gameDir, scans);
        if (!installed.isEmpty()) {
            // File Director writes into the folders listed above, and may replace a file in place
            sources = locate.get();
            Obj2ObjOrderedMap<Path, Source> located = sources;
            installed.forEach((file, inject) -> {
                if (inject) {
                    located.putIfAbsent(file, new Source(file, Origin.MOD));
                }
            });
            scans = read(sources.valueStream().toList(), store);
        }
        LaunchProgress.stage(LaunchProgress.Stage.EXPAND);
        scans = sided(scans, launch.client());
        scans = bansoukou(scans, store);
        ObjSet<Path> scanned = ObjSet.create();
        scans.forEach(scan -> scanned.add(scan.source().path()));
        scans = new ArrayList<>(scans);
        scans.addAll(read(ModLoadedJars.sources(scans, gameDir, launch.client(), global)
                        .stream()
                        .filter(source -> scanned.add(source.path()))
                        .toList(),
                store));
        scans = expand(scans, global, launch.client(), store);
        BinPatches patches;
        try {
            // A dev workspace's Minecraft is patched when it's built
            patches = development ? null : BinPatches.open(scans, global, launch.client());
        } catch (IOException e) {
            throw new UncheckedIOException("Bedrock could not open the binary patches", e);
        }
        try {
            if (!development && patches == null) {
                CleanroomLog.bedrock()
                        .warn("No game source holds {}, so Minecraft runs unpatched", BinPatches.RESOURCE);
            }
            // The inventory runs Cleanroom's own readers only, so no mod code runs before selection
            List<SourceDigestService> builtins = RelativelyOrdered.sort(List.of(BuiltinReader.values()),
                    "SourceDigestServices");
            Set<IndexPart> parts = IndexPart.configured(builtins);
            LaunchProgress.stage(LaunchProgress.Stage.INDEX);
            scans = store.check(scans, builtins, parts, patches == null ? null : patches.id());
            List<SourceScan> collected = new ArrayList<>(collect(scans, builtins, parts, patches));
            Instance instance = instance(gameDir, launch.client(), store.build(), collected);
            if (store.instanceChanged(instance, builtins)) {
                collected = new ArrayList<>(collect(collected.stream().map(SourceScan::uncollected).toList(), builtins,
                        parts, patches));
            }
            scans = scala(scala, collected, store, builtins, parts, patches);
            Obj2ObjMap<Source, SourceScan> copies = copies(scans);
            Requesters requesters = new Requesters(scans);
            scans = dropCopies(SourceSelect.select(scans, launch.client(), copies, requesters, problems), copies);
            ScanLoader scanLoader = scanLoader(scans);
            List<SourceDigestService> provided = scanLoader.readers()
                    .stream()
                    .filter(reader -> !(reader instanceof BuiltinReader))
                    .toList();
            Set<IndexPart> wanted = provided.isEmpty() ? parts : IndexPart.configured(scanLoader.readers());
            // A persisted code index records what an earlier launch's readers wanted, which can differ from these
            boolean reindexed = scans.stream().anyMatch(scan -> !scan.code().parts().equals(wanted));
            if (!provided.isEmpty()) {
                store.provided(instance, provided, wanted,
                        scans.stream().filter(scan -> scan.has(READER_SERVICE)).toList());
            }
            if (reindexed || !provided.isEmpty()) {
                scans = digest(scans, provided, wanted, patches, store);
            }
            if (reindexed) {
                // By key, since the pack keeps one code index for every source of a file, and merges the new ones
                Obj2ObjMap<SourceScan.Key, CodeIndex> codes = Obj2ObjMap.create();
                scans.stream().filter(scan -> scan.key() != null).forEach(scan -> codes.put(scan.key(), scan.code()));
                collected.replaceAll(scan -> {
                    CodeIndex code = scan.key() == null ? null : codes.get(scan.key());
                    return code == null || code == scan.code() ? scan : scan.with(scan.facets(), code);
                });
                store.changed();
            }
            List<SourceScan> ordered = scans.stream()
                    .sorted(Comparator.comparing(scan -> scan.source().origin()))
                    .toList();
            CodeIndex.Frozen frozen = reindexed
                    ? CodeIndex.freeze(ordered.stream().map(SourceScan::code).toList())
                    : store.frozen(ordered);
            SourceIndex index = SourceIndex.freeze(ordered, frozen, development, patches, wanted, scanLoader, gameDir,
                    launch.client(), requesters.byKey(), problems);
            HiddenApi.check(index, problems);
            if (!problems.isEmpty()) {
                problems.forEach(CleanroomLog.bedrock()::error);
                // Windows can't delete an open jar, close the scan loader while the splash shows the report
                // It stays open when it holds crash digesters that run for this report
                if (scanLoader.loader() instanceof URLClassLoader loader
                        && loader != Bedrock.class.getClassLoader()
                        && scans.stream().noneMatch(scan -> scan.has(CRASH_SERVICE))) {
                    try {
                        loader.close();
                    } catch (IOException e) {
                        CleanroomLog.bedrock().debug("Could not close the scan loader", e);
                    }
                }
                throw new ScanReport(problems);
            }
            CleanroomLog.bedrock()
                    .info("Bedrock scanned {} sources holding {} classes in {} ms", index.sources().size(),
                            index.size(), (System.nanoTime() - start) / 1_000_000L);
            persisted = store.finish(index, collected, frozen);
            SourceIndex.publish(index);
            return index;
        } catch (RuntimeException | Error e) {
            if (patches != null) {
                IOUtils.closeQuietlySuppress(patches::close, e);
            }
            throw e;
        }
    }

    /**
     * The loader of the jars that provide services to the last scan, even one that failed. Cleanroom's own when that
     * scan found none.
     */
    public static ClassLoader serviceLoader() {
        return serviceLoader;
    }

    /**
     * Completes once the last scan's pack is written, at once when it needed no writing.
     */
    public static CompletableFuture<?> persisted() {
        return persisted;
    }

    /**
     * Copies a nested jar to {@code cache/<sha-256>/<file name>}, unless the cache already holds it.
     * The copy's own bytes name its directory, and {@code sha256} only finds an existing copy without reading the entry.
     */
    static Path extractNested(ZipFile zip, ZipEntry entry, Cache cache, @Nullable String sha256) throws IOException {
        String file = entry.getName().substring(entry.getName().lastIndexOf('/') + 1);
        if (sha256 != null) {
            Path stored = cache.stored(sha256.toLowerCase(Locale.ROOT), file, entry.getSize(), entry.getCrc());
            if (stored != null) {
                return stored;
            }
        }
        Path path = cache.store(null, file, entry.getSize(), entry.getCrc(), () -> zip.getInputStream(entry));
        String actual = name(path.getParent());
        if (sha256 != null && !sha256.equalsIgnoreCase(actual)) {
            CleanroomLog.bedrock()
                    .warn("{} in {} has SHA-256 {}, though its sidecar says {}", entry.getName(), zip.getName(), actual,
                            sha256);
        }
        return path;
    }

    /**
     * Archives require no special handling, while directories that
     * share a build directory and source set name join as one source.
     * <p>
     * Such as {@code build/classes/java/main} with {@code build/resources/main}.
     * With classes taking priority in classpath order.
     * A joined source takes the classpath position of its first directory.
     */
    private static void locateClasspath(List<Path> classpath, Obj2ObjOrderedMap<Path, Source> out) {
        List<Path> paths = classpath.stream().map(entry -> entry.toAbsolutePath().normalize()).toList();
        Obj2ObjMap<Path, Path> sourceSetOf = Obj2ObjMap.create();
        Obj2ObjMap<Path, List<Path>> sourceSets = Obj2ObjMap.create();
        for (Path path : paths) {
            if (!Files.isDirectory(path)) {
                continue;
            }
            Path parent = path.getParent();
            Path build = null;
            if (parent != null && "resources".equals(name(parent))) {
                build = parent.getParent();
            } else if (parent != null && parent.getParent() != null && "classes".equals(name(parent.getParent()))) {
                build = parent.getParent().getParent();
            }
            Path sourceSet = build == null ? path : build.resolve(path.getFileName());
            sourceSetOf.put(path, sourceSet);
            sourceSets.computeIfAbsent(sourceSet, _ -> new ArrayList<>()).add(path);
        }
        for (Path path : paths) {
            Path sourceSet = sourceSetOf.get(path);
            if (sourceSet == null) {
                out.putIfAbsent(path, new Source(path, Origin.GAME));
                continue;
            }
            List<Path> dirs = sourceSets.remove(sourceSet);
            if (dirs == null) {
                continue;
            }
            dirs.sort(Comparator.comparing(dir -> "resources".equals(name(dir.getParent()))));
            out.putIfAbsent(dirs.getFirst(), new Source(dirs.getFirst(), dirs.subList(1, dirs.size()), Origin.GAME,
                            null, null));
        }
    }

    /**
     * A dev run's Jar-in-Jar libraries sit on the classpath. The build lists them in the manifest
     * {@code cleanroom.bedrock.jij} names, one section per jar with its {@code Parent} and the sidecar's attributes, so
     * each becomes a {@link Origin#NESTED} source of its parent, read in place.
     */
    private static void locateDevNested(Obj2ObjOrderedMap<Path, Source> out) {
        String list = System.getProperty("cleanroom.bedrock.jij");
        if (list == null) {
            return;
        }
        Manifest manifest;
        try (InputStream in = Files.newInputStream(Path.of(list))) {
            manifest = new Manifest(in);
        } catch (IOException e) {
            throw new UncheckedIOException("Bedrock could not read the Jar-in-Jar list " + list, e);
        }
        manifest.getEntries().forEach((name, section) -> {
            Path path = Path.of(name).toAbsolutePath().normalize();
            String parentPath = section.getValue("Parent");
            Source parent = parentPath == null ? null : out.get(Path.of(parentPath).toAbsolutePath().normalize());
            if (!out.containsKey(path) || parent == null) {
                CleanroomLog.bedrock()
                        .warn("Leaving {} of the Jar-in-Jar list as it is, because it or its parent is not on the "
                                        + "classpath",
                                path);
                return;
            }
            out.put(path, new Source(path, Origin.NESTED, parent, nest(section.getValue(SourceScan.MAVEN_ARTIFACT),
                                    section, true)));
        });
    }

    private static Source.Nest nest(@Nullable String artifact, Attributes sidecar, boolean jij) {
        String requiredBy = sidecar.getValue(REQUIRED_BY);
        return new Source.Nest(MavenArtifact.parse(artifact), sidecar.getValue(VERSION_RANGE),
                requiredBy == null || requiredBy.isBlank() ? List.of() : List.of(requiredBy.strip().split("\\s+")),
                jij);
    }

    /**
     * Keeps the first of the sources that link to one file, such as two links into a shared store.
     */
    private static Obj2ObjOrderedMap<Path, Source> distinct(Obj2ObjOrderedMap<Path, Source> located) {
        Obj2ObjOrderedMap<Path, Source> out = Obj2ObjMap.linked();
        Obj2ObjMap<Path, Path> firsts = Obj2ObjMap.create();
        located.forEach((path, source) -> {
            Path real;
            try {
                real = path.toRealPath();
            } catch (IOException e) {
                real = path;
            }
            Path first = firsts.putIfAbsent(real, path);
            if (first == null) {
                out.put(path, source);
            } else {
                CleanroomLog.bedrock()
                        .warn("Skipping {}, because it is {} again, which {} already provides", path, real, first);
            }
        });
        return out;
    }

    private static void locateRoot(Path root, int depth, ObjSet<String> skip, Obj2ObjOrderedMap<Path, Source> out) {
        if (!Files.isDirectory(root)) {
            return;
        }
        try (Stream<Path> walk = Walk.walk(root, depth)) {
            walk.filter(Files::isRegularFile)
                    .filter(Bedrock::isArchive)
                    .filter(path -> !skip.contains(name(path)))
                    .sorted(Comparator.comparing(path -> root.relativize(path).toString().toLowerCase(Locale.ENGLISH)))
                    .forEach(path -> out.putIfAbsent(path, new Source(path, Origin.MOD)));
        } catch (IOException e) {
            throw new UncheckedIOException("Bedrock could not list scan root " + root, e);
        }
    }

    /**
     * Forge's {@code --mods}, files separated by commas and relative to the game directory.
     */
    private static void locateArguments(Path gameDir, @Nullable String mods, Obj2ObjOrderedMap<Path, Source> out) {
        if (mods == null) {
            return;
        }
        for (String mod : mods.split(",")) {
            Path path = gameDir.resolve(mod.strip()).toAbsolutePath().normalize();
            if (Files.exists(path)) {
                out.putIfAbsent(path, new Source(path, Origin.MOD));
            } else {
                CleanroomLog.bedrock().warn("Skipping --mods entry '{}', because {} does not exist", mod, path);
            }
        }
    }

    /**
     * Forge's {@code --modListFile}, a launcher's list of mods in a Maven repository, read on every launch.
     */
    private static void locateModList(Path gameDir, @Nullable String list, Map<Path, JsonObject> lists,
            ObjOrderedSet<Path> repositories, Obj2ObjOrderedMap<Path, Source> out) {
        if (list != null) {
            for (Path mod : listedMods(gameDir, listPath(gameDir, list), lists, repositories, new ArrayList<>())) {
                out.putIfAbsent(mod, new Source(mod, Origin.MOD));
            }
        }
    }

    /**
     * Forge's auto mod movement moved maven-tagged mods into a repository and listed them in
     * {@code mods/mod_list.json} or {@code mods/1.12.2/mod_list.json}.
     * <p>
     * Each listed jar is copied back next to its list once. The list is deleted only after every listed jar is in place.
     * The repository may be the launcher's shared one, so nothing is deleted from it.
     */
    private static void moveListedModsBack(Path gameDir, Map<Path, JsonObject> lists,
            ObjOrderedSet<Path> repositories) {
        Path mods = gameDir.resolve("mods").toAbsolutePath().normalize();
        for (Path root : List.of(mods, mods.resolve(MC_VERSION))) {
            Path list = root.resolve("mod_list.json");
            if (!Files.isRegularFile(list)) {
                continue;
            }
            try {
                List<MavenArtifact> missing = new ArrayList<>();
                boolean moved = true;
                for (Path mod : listedMods(gameDir, list, lists, repositories, missing)) {
                    Path target = root.resolve(mod.getFileName());
                    if (!Files.exists(target)) {
                        // A copy cut short would be read as a broken mod next launch
                        AtomicFiles.write(target, temp -> Files.copy(mod, temp));
                    } else if (Files.mismatch(mod, target) != -1L) {
                        CleanroomLog.bedrock()
                                .warn("Keeping the mod list {}, because {} differs from the listed {}", list, target,
                                        mod);
                        moved = false;
                    }
                }
                if (!missing.isEmpty() || !moved) {
                    continue;
                }
                Files.delete(list);
            } catch (IOException e) {
                throw new UncheckedIOException("Bedrock could not move the mods " + list + " lists back", e);
            }
            CleanroomLog.bedrock()
                    .warn("Copied the mods {} lists back into {} and deleted the list, because Cleanroom has no "
                                    + "auto mod movement",
                            list, root);
        }
    }

    /**
     * Reads the mod lists Forge read in order (including their parents if applicable):
     * <ol>
     *     <li>{@code mods/mod_list.json}</li>
     *     <li>{@code mods/1.12.2/mod_list.json}</li>
     *     <li>value of the launch argument: {@code --modListFile}</li>
     * </ol>
     * Paths are relative to the game directory, or absolute after {@code absolute:}.
     */
    private static Map<Path, JsonObject> modLists(Path gameDir, @Nullable String modListFile) {
        Map<Path, JsonObject> out = new Object2ObjectArrayMap<>(3);
        for (String list : new String[] {
                "mods/mod_list.json", "mods/" + MC_VERSION + "/mod_list.json", modListFile
        }) {
            Path path = list == null ? null : listPath(gameDir, list);
            while (path != null && !out.containsKey(path) && Files.isRegularFile(path)) {
                JsonObject json;
                try (Reader reader = Files.newBufferedReader(path)) {
                    json = JsonParser.parseReader(reader).getAsJsonObject();
                } catch (IOException | RuntimeException e) {
                    CleanroomLog.bedrock().warn("Skipping the mod list {}, because it can't be read", path, e);
                    break;
                }
                out.put(path, json);
                path = parentList(gameDir, json);
            }
        }
        return out;
    }

    private static @Nullable Path parentList(Path gameDir, JsonObject list) {
        String parent = string(list, "parentList");
        return parent == null ? null : listPath(gameDir, parent);
    }

    /**
     * @return null when the list has no such key, or holds no string under it
     */
    private static @Nullable String string(JsonObject list, String key) {
        JsonElement value = list.get(key);
        if (value == null) {
            return null;
        }
        if (!value.isJsonPrimitive()) {
            CleanroomLog.bedrock().warn("Skipping the {} of a mod list, because it is no string: {}", key, value);
            return null;
        }
        return value.getAsString();
    }

    /**
     * Every repository Forge resolved a listed mod against, in Forge's order.
     * <ol>
     *     <li> Main libraries folder can be denoted in three unique ways
     *         <ul>
     *             <li>System property: {@code forge.lib_folder}</li>
     *             <li>{@code org/apache/maven/maven-artifact} directory</li>
     *             <li>{@code libraries/} directory in the game directory.</li>
     *         </ul>
     *     </li>
     *     <li>{@code mods/memory_repo}.</li>
     *     <li>The {@code repositoryRoot} of each list.</li>
     * </ol>
     * Differences from Forge:
     * <ul>
     *     <li>Forge's memory repository resolved a coordinate to a jar in {@code mods}
     *     whose {@code Maven-Artifact} names it, but it would be a source already
     *     hence now only the folder is searched.</li>
     * </ul>
     */
    private static ObjOrderedSet<Path> repositories(Path gameDir, Collection<JsonObject> lists) {
        Path libraries = gameDir.resolve("libraries");
        String override = System.getProperty("forge.lib_folder");
        if (override != null) {
            libraries = Path.of(override);
        } else {
            CodeSource source = ComparableVersion.class.getProtectionDomain().getCodeSource();
            Path jar = null;
            if (source != null && source.getLocation() != null) {
                try {
                    URI uri = SourceFiles.file(source.getLocation());
                    if ("file".equalsIgnoreCase(uri.getScheme())) {
                        jar = Path.of(uri);
                    }
                } catch (URISyntaxException | IllegalArgumentException ignored) { }
            }
            // <libraries>/org/apache/maven/maven-artifact/<version>/<jar>
            Path artifact = jar == null || jar.getNameCount() < 6 ? null : jar.getParent().getParent();
            if (artifact != null
                    && artifact.toString()
                            .toLowerCase(Locale.ENGLISH)
                            .replace('\\', '/')
                            .endsWith("/org/apache/maven/maven-artifact")) {
                libraries = artifact.getParent().getParent().getParent().getParent();
            }
        }
        ObjOrderedSet<Path> out = ObjSet.linked();
        out.add(libraries.toAbsolutePath().normalize());
        out.add(gameDir.resolve("mods/memory_repo").toAbsolutePath().normalize());
        for (JsonObject list : lists) {
            String root = string(list, "repositoryRoot");
            if (root != null) {
                out.add(listPath(gameDir, root));
            }
        }
        return out;
    }

    /**
     * The files a mod list and its {@code parentList} chain name, resolved as Forge's {@code LibraryManager} did.
     * <ul>
     *     <li>Of the versions listed for one {@code group:name[:classifier]}, the highest is kept, in the place of the first.</li>
     *     <li>A release is the first file found across the repositories.</li>
     *     <li>A SNAPSHOT is the newest build found in any repository, see {@link #snapshot}.</li>
     * </ul>
     * Differences from Forge:
     * <ul>
     *     <li>Forge also kept one version of an artifact across {@code mods/mod_list.json},
     *     {@code mods/1.12.2/mod_list.json} and {@code --modListFile}. The first two are copied back into
     *     {@code mods} instead, where Select picks between the copies.</li>
     *     <li>Forge compared the builds of a SNAPSHOT in different repositories as dates parsed with a 12-hour clock,
     *     which read 12 o'clock as 0. Timestamps compare as text here, as Forge compared them inside one repository.</li>
     *     <li>A coordinate that {@link MavenArtifact#parse} rejects is skipped, because it could step out of the
     *     repository. Forge took any text.</li>
     * </ul>
     */
    private static List<Path> listedMods(Path gameDir, Path list, Map<Path, JsonObject> lists,
            ObjOrderedSet<Path> repositories, List<MavenArtifact> missing) {
        List<JsonObject> chain = new ArrayList<>();
        ObjSet<Path> visited = ObjSet.create();
        Path next = list;
        while (lists.containsKey(next) && visited.add(next)) {
            JsonObject json = lists.get(next);
            chain.addFirst(json);
            next = parentList(gameDir, json);
        }
        Obj2ObjOrderedMap<String, MavenArtifact> highest = Obj2ObjMap.linked();
        for (JsonObject json : chain) {
            if (!(json.get("modRef") instanceof JsonArray refs)) {
                if (json.has("modRef")) {
                    CleanroomLog.bedrock().warn("Skipping the modRef of the mod list {}, because it is no array", list);
                }
                continue;
            }
            for (JsonElement ref : refs) {
                MavenArtifact artifact = ref.isJsonPrimitive() ? MavenArtifact.parse(ref.getAsString()) : null;
                if (artifact == null) {
                    CleanroomLog.bedrock()
                            .warn("Skipping {} in the mod list {}, because it is no Maven coordinate", ref, list);
                    continue;
                }
                highest.merge(artifact.key(), artifact, (kept,
                                listed) -> new ComparableVersion(kept.version()).compareTo(
                                        new ComparableVersion(listed.version()))
                                < 0
                                ? listed
                                : kept);
            }
        }
        List<Path> out = new ArrayList<>();
        for (MavenArtifact artifact : highest.asMap().values()) {
            Path path = null;
            String newest = null;
            for (Path repository : repositories) {
                if (artifact.snapshot()) {
                    String timestamp = snapshot(repository, artifact);
                    if (timestamp != null && (newest == null || timestamp.compareTo(newest) > 0)) {
                        newest = timestamp;
                        path = repository.resolve(artifact.path(timestamp));
                    }
                } else if (Files.isRegularFile(repository.resolve(artifact.path()))) {
                    path = repository.resolve(artifact.path());
                    break;
                }
            }
            if (path == null) {
                CleanroomLog.bedrock()
                        .warn("Skipping {} in the mod list {}, because it isn't in any of {}", artifact, list,
                                repositories);
                missing.add(artifact);
            } else {
                out.add(path);
            }
        }
        return out;
    }

    /**
     * Forge names each build of a snapshot by its timestamp, {@code name-version-timestamp[-classifier].extension}, and
     * lists the timestamps in {@code maven-metadata.json} next to the builds.
     * A snapshot without that file resolves to nothing, as in Forge, even when a plain {@code name-version} file exists.
     * <p>
     * Differences from Forge:
     * <ul>
     *     <li>When the newest listed build is missing, the next one is tried. Forge meant to do that and threw an
     *     {@code IllegalStateException} instead, because {@code SnapshotJson.remove} always returns false.</li>
     *     <li>A timestamp must read {@code yyyyMMdd.hhmmss} in digits, because any other text could step out of the
     *     repository. Forge took any text that starts with a date.</li>
     * </ul>
     *
     * @return the timestamp of the newest listed build that exists in {@code repository}
     */
    @Nullable
    private static String snapshot(Path repository, MavenArtifact artifact) {
        Path meta = repository.resolve(artifact.path()).resolveSibling("maven-metadata.json");
        if (!Files.isRegularFile(meta)) {
            return null;
        }
        List<String> timestamps = new ArrayList<>();
        try (Reader reader = Files.newBufferedReader(meta)) {
            JsonObject json = JsonParser.parseReader(reader).getAsJsonObject();
            if (json.has("versions")) {
                for (JsonElement version : json.getAsJsonArray("versions")) {
                    timestamps.add(version.getAsJsonObject().get("timestamp").getAsString());
                }
            }
        } catch (IOException | RuntimeException e) {
            CleanroomLog.bedrock().warn("Skipping the snapshot list {}, because it can't be read", meta, e);
            return null;
        }
        return timestamps.stream()
                .filter(timestamp -> SNAPSHOT_TIMESTAMP.matcher(timestamp).matches())
                .sorted(Comparator.reverseOrder())
                .filter(timestamp -> Files.isRegularFile(repository.resolve(artifact.path(timestamp))))
                .findFirst()
                .orElse(null);
    }

    private static Path listPath(Path gameDir, String path) {
        return (path.startsWith("absolute:") ? Path.of(path.substring("absolute:".length())) : gameDir.resolve(path))
                .toAbsolutePath()
                .normalize();
    }

    private static List<String> broken(List<Path> roots, int depth, ObjSet<String> skip) {
        List<String> broken = new ArrayList<>();
        for (Path root : roots) {
            if (!Files.isDirectory(root)) {
                continue;
            }
            try (Stream<Path> walk = Walk.walk(root, depth + 1)) {
                walk.forEach(path -> {
                    String name = name(path);
                    if (name.toLowerCase(Locale.ENGLISH).endsWith(".jar.zip")
                            && path.getNameCount() - root.getNameCount() <= depth
                            && !skip.contains(name)) {
                        broken.add(path + " is a jar saved as a zip. Download it again as a .jar");
                    } else if ("META-INF".equals(name)
                            && Files.isDirectory(path)
                            && !skip.contains(name(path.getParent()))) {
                        broken.add(path.getParent() + " is an extracted jar. Put the jar itself in its place");
                    }
                });
            } catch (IOException e) {
                throw new UncheckedIOException("Bedrock could not list scan root " + root, e);
            }
        }
        return broken;
    }

    /**
     * Opens the launch's {@link Instance}, with the paths each mod's descriptor lists.
     */
    private static Instance instance(Path gameDir, boolean client, String build, List<SourceScan> scans) {
        Obj2ObjMap<String, List<String>> declarations = Obj2ObjMap.create();
        List<String> keys = new ArrayList<>();
        List<Path> directories = new ArrayList<>();
        for (SourceScan scan : scans) {
            ModDescriptor mod = scan.facet(Facets.MOD);
            if (mod != null && !mod.instance().isEmpty()) {
                declarations.computeIfAbsent(mod.id(), _ -> new ArrayList<>()).addAll(mod.instance());
            }
            if (scan.key() != null) {
                keys.add(line(scan.key()));
            } else {
                for (Path path : scan.source().paths()) {
                    if (Files.isDirectory(path)) {
                        directories.add(path);
                    } else {
                        keys.add(archive(path));
                    }
                }
            }
        }
        return Instance.open(gameDir, Map.of(Instance.CLEANROOM, () -> build + (client ? " client" : " server"),
                        Instance.MODS, () -> mods(keys, directories)),
                declarations.asMap());
    }

    // Leaves the modification time out
    // so a mod that rewrites a jar with the same bytes each launch, as OpenFM does, keeps what was stored
    private static String line(SourceScan.Key key) {
        return key.path() + " " + key.size() + " " + key.crc();
    }

    private static String archive(Path path) {
        try {
            return line(Pack.key(path, 0L));
        } catch (IOException e) {
            CleanroomLog.bedrock()
                    .warn("Could not digest {}, so what was stored under the sources is dropped", path, e);
            return UUID.randomUUID().toString();
        }
    }

    /**
     * Every archive by its path, size and central directory CRC, and a directory by the CRCs of its classes, since
     * directories have no key. The central directory holds each entry's CRC, so a modification time adds nothing.
     */
    private static String mods(List<String> keys, List<Path> directories) {
        MessageDigest digest = Digests.sha256();
        keys.stream().sorted().forEach(key -> digest.update((key + '\n').getBytes(StandardCharsets.UTF_8)));
        for (Path directory : directories.stream().sorted().toList()) {
            try (Stream<Path> walk = Walk.walk(directory)) {
                for (Path file : walk.filter(file -> file.toString().endsWith(".class")).sorted().toList()) {
                    CRC32C crc = new CRC32C();
                    crc.update(Files.readAllBytes(file));
                    digest.update((file + " " + crc.getValue() + '\n').getBytes(StandardCharsets.UTF_8));
                }
            } catch (IOException e) {
                CleanroomLog.bedrock()
                        .warn("Could not digest {}, so what was stored under the sources is dropped", directory, e);
                return UUID.randomUUID().toString();
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static List<SourceScan> read(List<Source> sources, PackStore store) {
        return parallel("reading", sources, source -> source, source -> () -> store.scan(source));
    }

    /**
     * Reads every class once, into the code index and for the readers that asked, then runs the readers.
     * A persisted scan is already collected.
     */
    private static List<SourceScan> collect(List<SourceScan> scans, List<SourceDigestService> readers,
            Set<IndexPart> parts, @Nullable BinPatches patches) {
        CleanroomLog.bedrock().info("The code index records {}", parts);
        return perFile(scans, SourceScan::source, distinct -> parallel("collecting", distinct, SourceScan::source,
                        scan -> () -> {
                            if (scan.collected()) {
                                return scan;
                            }
                            try (Content.Opened content = new Content.Opened(scan, patches)) {
                                content.code(CodeIndex.read(content, parts, readers));
                                content.run(readers);
                                return scan.with(content.facets(), content.code());
                            }
                        }));
    }

    /**
     * Reads each file once, however many sources name it, such as a jar several parents nest.
     *
     * @return a scan for each input whose file was read, in input order
     */
    private static <T> List<SourceScan> perFile(List<T> inputs, Function<T, Source> sourceOf,
            Function<List<T>, List<SourceScan>> read) {
        Obj2ObjOrderedMap<Path, T> distinct = Obj2ObjMap.linked();
        inputs.forEach(input -> distinct.putIfAbsent(sourceOf.apply(input).path(), input));
        Obj2ObjMap<Path, SourceScan> scans = Obj2ObjMap.create();
        read.apply(distinct.valueStream().toList()).forEach(scan -> scans.put(scan.source().path(), scan));
        List<SourceScan> out = new ArrayList<>(inputs.size());
        for (T input : inputs) {
            Source source = sourceOf.apply(input);
            SourceScan scan = scans.get(source.path());
            if (scan != null) {
                out.add(scan.source() == source ? scan : scan.withSource(source));
            }
        }
        return out;
    }

    /**
     * Runs the readers that selected sources provide over every selected source. Their facets join the built-ins', and
     * persist, so a warm launch reads a source again only when it, the readers or an instance input they name changed.
     * Classes are read again only when a source's code index records other parts than the readers ask for, or the
     * readers ask for classes by their strings. A reader that fails on a source only loses its own facets there, and
     * reads that source again on the next launch.
     */
    private static List<SourceScan> digest(List<SourceScan> scans, List<SourceDigestService> readers,
            Set<IndexPart> parts, @Nullable BinPatches patches, PackStore store) {
        if (!readers.isEmpty()) {
            CleanroomLog.bedrock()
                    .info("Provided source digest services {} read the selected sources",
                            readers.stream().map(SourceDigestService::id).toList());
        }
        boolean classReaders = readers.stream()
                .anyMatch(reader -> !reader.classStrings().isEmpty() || !reader.classSubstrings().isEmpty());
        return parallel("digesting", scans, SourceScan::source,
                scan -> () -> {
                    try (Content.Opened content = new Content.Opened(scan, patches)) {
                        Map<String, SourceScan.Facet> added = store.digested(scan);
                        boolean fresh = added == null;
                        boolean reindex = !scan.code().parts().equals(parts);
                        CodeIndex code;
                        if (!fresh) {
                            code = reindex ? CodeIndex.read(content, parts, List.of()) : scan.code();
                        } else {
                            CodeIndex read = reindex || classReaders ? CodeIndex.read(content, parts, readers) : null;
                            code = reindex ? read : scan.code();
                            content.code(code);
                            content.run(readers);
                            added = content.facets();
                        }
                        Obj2ObjMap<String, SourceScan.Facet> facets = new Obj2ObjLinkedMap<>(scan.facets());
                        added.forEach(facets::putIfAbsent);
                        if (fresh && content.complete()) {
                            store.digested(scan, added);
                        }
                        return scan.with(facets.asMap(), code);
                    } catch (IOException | RuntimeException e) {
                        if (scan.source().origin() != Origin.GAME) {
                            throw e;
                        }
                        CleanroomLog.bedrock()
                                .error("Could not read {} again for the provided source digest services, so it keeps "
                                                + "only the built-in facets",
                                        scan.source(), e);
                        return scan;
                    }
                });
    }

    /**
     * The services pass, over the sources selection kept. Sources that name a {@link SourceDigestService} or a
     * {@code CrashDigestService} service go on the scan loader, a child of the library loader, and their readers run
     * after the built-ins they don't order themselves against. The scan loader owns every package of a reader's source,
     * and only the digesters' packages of a source that names digesters alone, so the rest of a mod loads as usual.
     */
    private static ScanLoader scanLoader(List<SourceScan> scans) {
        int running = Runtime.version().feature();
        List<SourceScan> providers = scans.stream()
                .filter(scan -> scan.has(READER_SERVICE) || scan.has(CRASH_SERVICE))
                .filter(scan -> {
                    ModDescriptor mod = scan.facet(Facets.MOD);
                    return mod == null || mod.java() <= running;
                })
                .toList();
        if (providers.isEmpty()) {
            return new ScanLoader(Bedrock.class.getClassLoader(), Set.of(), RelativelyOrdered.sort(
                            List.of(BuiltinReader.values()), "SourceDigestServices"));
        }
        List<URL> urls = new ArrayList<>();
        ObjSet<String> packages = ObjSet.create();
        Obj2ObjMap<String, Source> named = Obj2ObjMap.create();
        List<String> problems = new ArrayList<>();
        for (SourceScan provider : providers) {
            for (String reader : services(provider, READER_SERVICE)) {
                Source other = named.putIfAbsent(reader, provider.source());
                if (other != null && !sameFile(other, provider.source())) {
                    problems.add(other + " and " + provider.source() + " both provide the source digest service "
                                    + reader + ". Keep only one of them");
                }
            }
            for (Path path : provider.source().paths()) {
                try {
                    urls.add(path.toUri().toURL());
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
            if (provider.has(READER_SERVICE)) {
                provider.classes().forEach(name -> packages.add(SourceIndex.packageOf(name)));
            } else {
                for (String name : services(provider, CRASH_SERVICE)) {
                    packages.add(SourceIndex.packageOf(name.replace('.', '/')));
                }
            }
        }
        if (!problems.isEmpty()) {
            problems.forEach(CleanroomLog.bedrock()::error);
            throw new ScanReport(problems);
        }
        ClassLoader loader = new URLClassLoader("cleanroom-scan", urls.toArray(URL[]::new),
                Bedrock.class.getClassLoader());
        List<SourceDigestService> readers = new ArrayList<>(List.of(BuiltinReader.values()));
        Iterator<SourceDigestService> found = ServiceLoader.load(SourceDigestService.class, loader).iterator();
        while (true) {
            try {
                if (!found.hasNext()) {
                    break;
                }
                SourceDigestService reader = found.next();
                for (BuiltinReader builtin : BuiltinReader.values()) {
                    if (reader.before().contains(builtin.id())) {
                        CleanroomLog.bedrock()
                                .error("Source digest service '{}' asks to run before the built-in '{}', "
                                                + "which can't be met. Built-ins read every source before selection, "
                                                + "and provided services only read the selected sources after them",
                                        reader.id(), builtin.id());
                    }
                }
                readers.add(reader);
                CleanroomLog.bedrock()
                        .info("Source digest service '{}' from {}", reader.id(),
                                reader.getClass().getProtectionDomain().getCodeSource().getLocation());
            } catch (ServiceConfigurationError | LinkageError e) {
                CleanroomLog.bedrock().error("Skipping a source digest service that failed to load", e);
            }
        }
        serviceLoader = loader;
        CleanroomLog.bedrock().info("The scan loader holds {}", providers.stream().map(SourceScan::source).toList());
        return new ScanLoader(loader, packages.asSet(), RelativelyOrdered.sort(readers, "SourceDigestServices"));
    }

    private static List<String> services(SourceScan provider, String service) {
        byte[] bytes;
        try (Content.Opened content = new Content.Opened(provider, null)) {
            bytes = content.read(service);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        if (bytes == null) {
            return List.of();
        }
        return new String(bytes, StandardCharsets.UTF_8)
                .lines()
                .map(line -> line.indexOf('#') < 0 ? line : line.substring(0, line.indexOf('#')))
                .map(String::strip)
                .filter(line -> !line.isEmpty())
                .toList();
    }

    /**
     * A mod jar and its nested copy hold the same reader, so loading either is the same.
     */
    private static boolean sameFile(Source a, Source b) {
        try {
            return Files.isRegularFile(a.path())
                    && Files.isRegularFile(b.path())
                    && Files.mismatch(a.path(), b.path()) == -1L;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Every stage's tasks, on one pool of {@link Parallelism#threads()} platform threads that end once idle.
     */
    private static ExecutorService pool() {
        int threads = Parallelism.threads();
        ThreadPoolExecutor pool = new ThreadPoolExecutor(threads, threads, 1, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(), Thread.ofPlatform().daemon().name("cleanroom-bedrock-", 0).factory());
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    /**
     * One task per source, a lone one on the calling thread. Largest go first. A failed game source or an
     * {@link Error} aborts the scan. Other failures are reported and left out.
     */
    private static <T> List<SourceScan> parallel(String stage, List<T> inputs, Function<T, Source> sourceOf,
            Function<T, Callable<SourceScan>> task) {
        if (inputs.isEmpty()) {
            return new ArrayList<>();
        }
        Obj2LongMap<T> sizes = Obj2LongMap.identity(inputs.size());
        for (T input : inputs) {
            Path path = sourceOf.apply(input).path();
            try {
                sizes.put(input, Files.isRegularFile(path) ? Files.size(path) : 0L);
            } catch (IOException e) {
                sizes.put(input, 0L);
            }
        }
        Obj2ObjMap<T, FutureTask<SourceScan>> futures = Obj2ObjMap.identity();
        AtomicInteger done = new AtomicInteger();
        LaunchProgress.progress(0, inputs.size());
        inputs.stream().sorted(Comparator.comparingLong(sizes::get).reversed()).forEach(input -> {
            Callable<SourceScan> call = task.apply(input);
            FutureTask<SourceScan> future = new FutureTask<>(() -> {
                try {
                    return call.call();
                } finally {
                    LaunchProgress.progress(done.incrementAndGet(), inputs.size());
                }
            });
            futures.put(input, future);
            if (inputs.size() == 1 || Parallelism.serial()) {
                future.run();
            } else {
                POOL.execute(future);
            }
        });

        // Every task ends before a failure is thrown, since the caller then closes what they read
        for (FutureTask<SourceScan> future : futures.valueStream().toList()) {
            try {
                Uninterruptibles.getUninterruptibly(future);
            } catch (ExecutionException e) {
                // Reported below
            }
        }
        List<SourceScan> out = new ArrayList<>(inputs.size());
        for (T input : inputs) {
            FutureTask<SourceScan> future = futures.get(input);
            if (future.state() == Future.State.SUCCESS) {
                out.add(future.resultNow());
            } else {
                Source source = sourceOf.apply(input);
                Throwable cause = future.exceptionNow();
                // A stack overflow is one class nested too deep, which only costs its source
                if (cause instanceof Error error && !(error instanceof StackOverflowError)) {
                    throw error;
                }
                if (source.origin() == Origin.GAME) {
                    throw new IllegalStateException("Bedrock failed while " + stage + " game source " + source, cause);
                }
                CleanroomLog.bedrock().error("Bedrock failed while {} {}, leaving it out", stage, source, cause);
            }
        }
        return out;
    }

    /**
     * File Director downloads and replaces mods from its tweaker, which has to run before anything reads them.
     * Its jar runs on a throwaway loader.
     *
     * @return each file it installed, and whether it asked for the file to be injected
     */
    private static Obj2BooleanMap<Path> fileDirector(Path gameDir, List<SourceScan> scans) {
        SourceScan director = scans.stream()
                .filter(scan -> scan.source().origin() == Origin.MOD
                        && ManifestKeys.FILE_DIRECTOR_TWEAKER.equals(scan.manifest().get(ManifestKeys.TWEAK_CLASS)))
                .findFirst()
                .orElse(null);
        if (director == null) {
            return Obj2BooleanMap.of();
        }
        LaunchProgress.stage(LaunchProgress.Stage.FILE_DIRECTOR);
        Obj2BooleanMap<Path> installed = Obj2BooleanMap.linked();
        try (URLClassLoader loader = new URLClassLoader("file-director",
                new URL[] { director.source().path().toUri().toURL() }, Bedrock.class.getClassLoader())) {
            ITweaker tweaker = (ITweaker) loader.loadClass(ManifestKeys.FILE_DIRECTOR_TWEAKER)
                    .getConstructor()
                    .newInstance();
            tweaker.acceptOptions(List.of(), gameDir.toFile(), null, null);
            Class<?> type = loader.loadClass(FILE_DIRECTOR);
            Object instance = type.getMethod("getInstance").invoke(null);
            if (!(boolean) type.getMethod("activate", long.class, TimeUnit.class)
                    .invoke(instance, Long.MAX_VALUE, TimeUnit.DAYS)) {
                type.getMethod("errorExit").invoke(instance);
            }
            for (Object mod : (List<?>) type.getMethod("getInstalledMods").invoke(instance)) {
                Path file = ((Path) mod.getClass().getMethod("getFile").invoke(mod)).toAbsolutePath().normalize();
                installed.put(file, (boolean) mod.getClass().getMethod("shouldInject").invoke(mod));
            }
        } catch (ReflectiveOperationException | IOException e) {
            throw new IllegalStateException("File Director failed to run", e);
        }
        CleanroomLog.bedrock().info("File Director installed {} files", installed.size());
        return installed;
    }

    /**
     * Drops the sources for the other side before anything reads or runs them, so a server never extracts, scans or
     * loads a reader from a client-only mod. {@link SourceSelect} drops them again once the full descriptors are read.
     */
    private static List<SourceScan> sided(List<SourceScan> scans, boolean client) {
        List<SourceScan> kept = new ArrayList<>(scans.size());
        for (SourceScan scan : scans) {
            if (scan.source().origin() == Origin.GAME || loadsOn(scan, client)) {
                kept.add(scan);
            } else {
                CleanroomLog.bedrock()
                        .info("Dropping {}, because it loads only on the {}", scan.source(),
                                client ? "server" : "client");
            }
        }
        return kept;
    }

    /**
     * A {@code mod.json} that does not parse loads, so the scan reports its problems.
     */
    private static boolean loadsOn(SourceScan scan, boolean client) {
        if (!scan.has(ModDescriptor.MOD_FILE)) {
            return scan.loadsOn(client);
        }
        try (Content.Opened content = new Content.Opened(scan, null)) {
            byte[] bytes = content.read(ModDescriptor.MOD_FILE);
            ModDescriptor mod = bytes == null
                    ? null
                    : ModDescriptors.parse(bytes, ModDescriptor.MOD_FILE, scan.source(), new ArrayList<>());
            return mod == null || mod.loadsOn(client);
        } catch (IOException e) {
            return true;
        }
    }

    /**
     * Bansoukou swaps mod jars for its patched copies, which are read in their place.
     */
    private static List<SourceScan> bansoukou(List<SourceScan> scans, PackStore store) {
        SourceScan holder = scans.stream()
                .filter(scan -> scan.source().origin() == Origin.MOD
                        && scan.manifest().containsKey(ManifestKeys.BANSOUKOU))
                .findFirst()
                .orElse(null);
        if (holder == null) {
            return scans;
        }
        List<SourceScan> mods = scans.stream()
                .filter(scan -> scan.source().origin() == Origin.MOD && !Files.isDirectory(scan.source().path()))
                .toList();
        List<File> files = new ArrayList<>(mods.stream().map(scan -> scan.source().path().toFile()).toList());
        try (URLClassLoader loader = new URLClassLoader("bansoukou",
                new URL[] { holder.source().path().toUri().toURL() }, Bedrock.class.getClassLoader())) {
            loader.loadClass(holder.manifest().get(ManifestKeys.BANSOUKOU))
                    .getMethod("bansoukou", List.class)
                    .invoke(null, files);
        } catch (ReflectiveOperationException | IOException e) {
            throw new IllegalStateException("Bansoukou failed to run", e);
        }
        Obj2ObjMap<SourceScan, Source> replaced = Obj2ObjMap.identity();
        for (int i = 0; i < mods.size(); i++) {
            Path path = files.get(i).toPath().toAbsolutePath().normalize();
            if (!path.equals(mods.get(i).source().path())) {
                replaced.put(mods.get(i), new Source(path, Origin.MOD));
            }
        }
        Obj2ObjMap<Source, SourceScan> reread = Obj2ObjMap.create();
        read(replaced.valueStream().toList(), store).forEach(scan -> reread.put(scan.source(), scan));
        List<SourceScan> out = new ArrayList<>(scans.size());
        for (SourceScan scan : scans) {
            Source replacement = replaced.get(scan);
            SourceScan next = replacement == null ? scan : reread.get(replacement);
            if (next != null) {
                next = replacement == null ? next : next.patchedCopy();
                out.add(scan == holder ? next.ranTool() : next);
            }
        }
        CleanroomLog.bedrock().info("Bansoukou replaced {} mods", replaced.size());
        return out;
    }

    /**
     * Scala's runtimes join as game sources, and the jars {@code scala} rewrites are read in place of theirs.
     *
     * @param collected gains the scans read here, so the pack persists them beside the jars they replace
     */
    private static List<SourceScan> scala(ScalaRuntimes scala, List<SourceScan> collected, PackStore store,
            List<SourceDigestService> readers, Set<IndexPart> parts, @Nullable BinPatches patches) {
        List<ScalaRuntimes.Jar> jars = new ArrayList<>();
        boolean hasScala = false;
        boolean hasConfig = false;
        boolean config = false;
        for (SourceScan scan : collected) {
            boolean bundled = scan.has("scala/Predef.class");
            hasScala |= bundled;
            hasConfig |= scan.has("com/typesafe/config/Config.class");
            config |= scan.facet(Facets.SCALA_CONFIG) != null;
            boolean modern = scan.facet(Facets.SCALA_MODERN) != null;
            boolean legacy = scan.facet(Facets.SCALA_LEGACY) != null;
            boolean linked = scan.facet(Facets.SCALA_LINKED) != null;
            boolean shim = scan.facet(Facets.SCALA_SHIM) != null;
            if (!bundled && (modern || legacy || linked || shim)) {
                jars.add(new ScalaRuntimes.Jar(scan.source().path(), modern, legacy, linked, shim,
                        scan.mods().stream().map(Facets.ModInfo::id).toList(),
                        scan.mods().stream().flatMap(mod -> mod.dependencies().stream()).toList(),
                        scan.source().origin() != Origin.GAME && Files.isRegularFile(scan.source().path())));
            }
        }
        if (jars.isEmpty() && !config) {
            return collected;
        }
        ScalaRuntimes.Provided provided = scala.provide(jars, hasScala, config && !hasConfig);
        List<Source> sources = new ArrayList<>();
        provided.runtimes().forEach(path -> sources.add(new Source(path, Origin.GAME)));
        Obj2ObjOrderedMap<Source, Source> replaced = Obj2ObjMap.linked();
        for (SourceScan scan : collected) {
            Source source = scan.source();
            Path rewritten = provided.rewritten().get(source.path());
            if (rewritten != null) {
                replaced.put(source, new Source(rewritten, source.origin(), source.parent(), source.nest()));
            }
        }
        replaced.valueStream().forEach(sources::add);
        if (sources.isEmpty()) {
            return collected;
        }
        List<SourceScan> read = store.check(read(sources, store), readers, parts,
                patches == null ? null : patches.id());
        Obj2ObjOrderedMap<Source, SourceScan> added = Obj2ObjMap.linked();
        collect(read, readers, parts, patches).forEach(scan -> added.put(scan.source(), scan));
        List<SourceScan> out = new ArrayList<>(collected.size() + provided.runtimes().size());
        for (SourceScan scan : collected) {
            Source replacement = replaced.get(scan.source());
            SourceScan kept = replacement == null ? scan : added.getOrDefault(replacement, scan);
            // Jars nested in a rewritten jar keep loading with it
            Source rebased = rebase(kept.source(), replaced);
            out.add(rebased == kept.source() ? kept : kept.withSource(rebased));
        }
        for (Path runtime : provided.runtimes()) {
            out.add(added.get(new Source(runtime, Origin.GAME)));
        }
        added.valueStream().forEach(collected::add);
        return out;
    }

    private static Source rebase(Source source, Obj2ObjMap<Source, Source> replaced) {
        Source parent = source.parent();
        if (parent == null) {
            return source;
        }
        Source rebased = rebase(replaced.getOrDefault(parent, parent), replaced);
        return rebased == parent
                ? source
                : new Source(source.path(), source.rest(), source.origin(), rebased, source.nest());
    }

    /**
     * The jars a mod nests, each read as a {@link Origin#NESTED} source, then their own nested jars, until none are new.
     * <ul>
     *     <li>Forge's {@code ContainedDeps} lists jars at the root or under {@code META-INF/libraries/}.</li>
     *     <li>Cleanroom's Jar-in-Jar nests jars at any depth under {@code META-INF/jij/}, each with a {@code .meta}
     *         sidecar. An entry needs a {@code Maven-Artifact} or a {@code mod.json}.</li>
     *     <li>Legacy mods extract jars of their own to add them to {@code LaunchClassLoader}, see {@link ModLoadedJars}.</li>
     * </ul>
     * Both extract into {@code global} cache as {@code nested/<sha-256>/<file name>}, so one file serves every instance
     * and every parent that nests the same bytes.
     * <p>
     * A parent's nested entries persist with its scan, so a warm launch opens a parent only to extract a missing jar.
     * A source a build's dev list made nested is never expanded.
     * <p>
     * {@code fml.skipContainedDeps} names jars to leave out, by entry or file name.
     */
    private static List<SourceScan> expand(List<SourceScan> scans, Cache global, boolean client, PackStore store) {
        ObjSet<String> skip = ObjSet.create();
        List.of(System.getProperty("fml.skipContainedDeps", "").split(",")).forEach(skip::add);
        Cache cache = global.namespace("nested");

        // Each parent keeps its own source of a shared jar, with its own sidecar and survival
        ObjSet<Source> seen = ObjSet.create();
        List<SourceScan> out = new ArrayList<>(scans);
        int from = 0;
        int to = out.size();
        while (from < to) {
            List<Source> nested = new ArrayList<>();
            for (int i = from; i < to; i++) {
                SourceScan parent = out.get(i);
                String deps = parent.manifest().get(CONTAINED_DEPS);
                List<String> jij = parent.resources()
                        .under(JIJ)
                        .stream()
                        .filter(name -> name.endsWith(".jar"))
                        .toList();
                if (deps == null && jij.isEmpty() && !ModLoadedJars.nests(parent)
                        || parent.source().origin() == Origin.GAME
                        || parent.source().origin() == Origin.NESTED && from == 0
                        || Files.isDirectory(parent.source().path())
                        || !parent.loadsOn(client)) {
                    continue;
                }
                List<String> names = new ArrayList<>(jij);
                names.addAll(ModLoadedJars.entries(parent));
                for (String dep : deps == null ? new String[0] : deps.split(" ")) {
                    if (dep.isBlank()) {
                        continue;
                    }
                    String name = parent.has(dep) ? dep : "META-INF/libraries/" + dep;
                    if (!dep.endsWith(".jar") || !parent.has(name)) {
                        CleanroomLog.bedrock()
                                .warn("{} lists contained dep {}, which is not a jar it holds", parent.source(), dep);
                    } else if (!names.contains(name)) {
                        names.add(name);
                    }
                }
                ZipFile zip = null;
                try {
                    List<SourceScan.Nested> jars = parent.nested();
                    if (jars == null) {
                        zip = new ZipFile(parent.source().path().toFile());
                        names.addAll(ModLoadedJars.opened(parent, zip, cache));
                        jars = new ArrayList<>(names.size());
                        for (String name : names) {
                            jars.add(name.contains("!/")
                                            ? ModLoadedJars.nested(zip, name, cache)
                                            : nested(zip, name, cache));
                        }
                        out.set(i, parent.withNested(jars));
                    }
                    for (SourceScan.Nested jar : jars) {
                        String name = jar.name();
                        if (skip.contains(name) || skip.contains(name.substring(name.lastIndexOf('/') + 1))) {
                            CleanroomLog.bedrock()
                                    .info("Skipping nested jar {} of {}, as fml.skipContainedDeps asks", name,
                                            parent.source());
                            continue;
                        }
                        Path path = cache.stored(jar.sha256(), name.substring(name.lastIndexOf('/') + 1), jar.size(),
                                jar.crc());
                        if (path == null) {
                            if (zip == null) {
                                zip = new ZipFile(parent.source().path().toFile());
                            }
                            path = name.contains("!/")
                                    ? ModLoadedJars.extract(zip, name, cache)
                                    : extractNested(zip, zip.getEntry(name), cache, jar.sha256());
                        }
                        if (holds(parent.source(), path)) {
                            CleanroomLog.bedrock()
                                    .warn("Skipping nested jar {} of {}, because it nests itself", name,
                                            parent.source());
                            continue;
                        }
                        Source source = new Source(path, Origin.NESTED, parent.source(), jar.nest());
                        if (seen.add(source)) {
                            nested.add(source);
                        }
                    }
                } catch (IOException e) {
                    throw new UncheckedIOException("Bedrock could not extract the nested jars of " + parent.source(),
                            e);
                } finally {
                    // Windows locks a jar while a handle to it is open
                    if (zip != null) {
                        try {
                            zip.close();
                        } catch (IOException e) {
                            CleanroomLog.bedrock().debug("Could not close {}", parent.source(), e);
                        }
                    }
                }
            }
            for (SourceScan scan : perFile(nested, source -> source, distinct -> read(distinct, store))) {
                Source.Nest nest = scan.source().nest();
                if (nest != null && nest.jij() && scan.artifact() == null && !scan.has(ModDescriptor.MOD_FILE)) {
                    CleanroomLog.bedrock()
                            .warn("Skipping {} in {}, because a Jar-in-Jar entry needs a Maven-Artifact or a mod.json",
                                    scan.source(), scan.source().parent());
                    continue;
                }
                out.add(scan);
            }
            from = to;
            to = out.size();
        }
        return out;
    }

    /**
     * Extracted jars are named by their content, so a jar that nests itself, or a jar that nests it, meets its own path
     * again on the way to its outermost parent.
     */
    private static boolean holds(Source source, Path path) {
        for (Source at = source; at != null; at = at.parent()) {
            if (at.path().equals(path)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Reads an entry's sidecar and extracts it, the sidecar's {@code SHA-256} saving the read when the copy exists.
     */
    private static SourceScan.Nested nested(ZipFile zip, String name, Cache cache) throws IOException {
        ZipEntry entry = zip.getEntry(name);
        ZipEntry meta = zip.getEntry(name + ".meta");
        Attributes sidecar = new Attributes();
        if (meta != null) {
            try (InputStream in = zip.getInputStream(meta)) {
                sidecar = new Manifest(in).getMainAttributes();
            }
        }
        Path path = extractNested(zip, entry, cache, sidecar.getValue(SHA_256));
        String artifact = sidecar.getValue(SourceScan.MAVEN_ARTIFACT);
        if (artifact == null) {
            try (ZipFile nestedZip = new ZipFile(path.toFile())) {
                ZipEntry manifest = nestedZip.getEntry(JarFile.MANIFEST_NAME);
                if (manifest != null) {
                    try (InputStream in = nestedZip.getInputStream(manifest)) {
                        artifact = new Manifest(in).getMainAttributes().getValue(SourceScan.MAVEN_ARTIFACT);
                    }
                }
            }
        }
        return new SourceScan.Nested(name, entry.getCrc(), entry.getSize(), name(path.getParent()), nest(artifact,
                        sidecar, name.startsWith(JIJ)));
    }

    /**
     * Each top-level jar that holds a nested jar's bytes, such as Forge's old extraction into {@code mods/} or a library
     * a player installed beside a mod that nests it. Compared by size, then bytes. A jar that nests others is no copy.
     */
    private static Obj2ObjMap<Source, SourceScan> copies(List<SourceScan> scans) {
        Long2ObjMultimap<SourceScan> nested = Long2ObjMultimap.list();
        ObjSet<Source> parents = ObjSet.create();
        for (SourceScan scan : scans) {
            Source source = scan.source();
            if (source.origin() == Origin.NESTED && source.parent() != null && Files.isRegularFile(source.path())) {
                parents.add(source.parent());
                nested.put(size(source.path()), scan);
            }
        }
        Obj2ObjMap<Source, SourceScan> out = Obj2ObjMap.create();
        if (nested.isEmpty()) {
            return out;
        }
        for (SourceScan scan : scans) {
            Source source = scan.source();
            if (source.origin() != Origin.MOD || parents.contains(source) || !Files.isRegularFile(source.path())) {
                continue;
            }
            try {
                for (SourceScan copy : nested.get(size(source.path()))) {
                    if (Files.mismatch(source.path(), copy.source().path()) == -1L) {
                        out.put(source, copy);
                        break;
                    }
                }
            } catch (IOException | UncheckedIOException e) {
                CleanroomLog.bedrock().warn("Could not compare {} to its nested copies", source, e);
            }
        }
        return out;
    }

    /**
     * Leaves a copy on disk and omits it when its nested jar survives selection.
     */
    private static List<SourceScan> dropCopies(List<SourceScan> scans, Obj2ObjMap<Source, SourceScan> copies) {
        if (copies.isEmpty()) {
            return scans;
        }
        ObjSet<Path> kept = ObjSet.create();
        scans.forEach(scan -> kept.add(scan.source().path()));
        List<SourceScan> out = new ArrayList<>(scans.size());
        for (SourceScan scan : scans) {
            SourceScan copy = copies.get(scan.source());
            if (copy != null && kept.contains(copy.source().path())) {
                CleanroomLog.bedrock()
                        .info("Using nested jar {} in place of duplicate {}", copy.source(), scan.source());
            } else {
                out.add(scan);
            }
        }
        return out;
    }

    private static long size(Path path) {
        try {
            return Files.size(path);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static List<String> split(String value) {
        return Stream.of(value.split(File.pathSeparator)).map(String::strip).filter(part -> !part.isEmpty()).toList();
    }

    private static boolean isArchive(Path path) {
        String name = name(path).toLowerCase(Locale.ENGLISH);
        // CleanLiteLoader adds the litemods beside the mods
        return name.endsWith(".jar") || name.endsWith(".zip") || name.endsWith(".litemod");
    }

    private static String name(Path path) {
        Path name = path.getFileName();
        return name == null ? "" : name.toString();
    }

}
