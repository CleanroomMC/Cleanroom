/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.cache;

import com.cleanroommc.cleanroom.util.BytesReader;
import com.cleanroommc.cleanroom.util.BytesWriter;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.Digests;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjSortedMap;
import com.cleanroommc.vectra.api.set.objs.ObjSet;
import com.cleanroommc.vectra.api.set.objs.ObjSortedSet;

import com.google.common.base.Preconditions;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemLoopException;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * The named inputs a launch's persisted work depends on, each reduced to a digest that changes when the input does.
 * <ul>
 *     <li>{@link #CLEANROOM}, Cleanroom's build, the JVM's feature version and the side</li>
 *     <li>{@link #MODS}, every source the scan read</li>
 *     <li>{@link #CONFIGS}, the {@code config} directory</li>
 *     <li>{@link #CLASSES}, the configs that change how classes transform, besides the mods themselves</li>
 *     <li>a mod id, the paths the mod lists in its {@code mod.json}'s {@code instance}, or passes to {@link #declare}</li>
 * </ul>
 * A path input is digested from each file's path and SHA-256. A file keeps the SHA-256 recorded for it while its size
 * and modification time are unchanged, so a start with no edits hashes no file. Only inputs that something names are
 * digested.
 * <p>
 * The digests are recorded once loading completes and again at exit, and compared at the next start. Writes to the
 * launch's own inputs during loading preserve their starting digest, so a mod that rewrites its config on every launch
 * changes nothing. Changes after loading or between launches produce a new digest.
 */
public final class Instance {

    public static final String CLEANROOM = "cleanroom";
    public static final String MODS = "mods";
    public static final String CONFIGS = "configs";
    public static final String CLASSES = "classes";

    private static final String RECORD = "record";
    private static final int MAGIC = 0x454E5652;
    private static final int FORMAT = 1;
    private static final Executor VIRTUAL = Executors.newThreadPerTaskExecutor(Thread.ofVirtual()
                    .name("cleanroom-cache-instance-", 0)
                    .factory());
    // `crafttweaker` and `groovyscript` until they list their paths in a mod.json
    private static final Map<String, List<String>> BUILTIN = Map.of(CONFIGS, List.of("config"), CLASSES,
            List.of("config/cleanroom/compatibility.cfg"), "crafttweaker", List.of("scripts"), "groovyscript",
            List.of("groovy"));

    private static volatile @Nullable Instance current;

    private final Cache instanceCache;
    private final Cache cache;
    private final Cache stores;
    private final Path gameDir;
    private final Map<String, Supplier<String>> computed;
    private final Obj2ObjMap<String, ObjSortedSet<String>> paths = Obj2ObjMap.create();
    private final Map<String, Input> previous;
    private final Map<String, CompletableFuture<Input>> inputs = new ConcurrentHashMap<>();
    private final ObjSet<String> named = ObjSet.concurrent();
    private final Obj2ObjMap<String, Input> recorded = Obj2ObjMap.concurrent();
    private final Obj2ObjMap<String, ObjSet<String>> declared = Obj2ObjMap.concurrent();
    private final AtomicInteger hashed = new AtomicInteger();
    private final Set<Path> usedStores = new HashSet<>();

    private volatile CompletableFuture<?> loaded = CompletableFuture.completedFuture(null);
    private boolean storesSwept;

    private Instance(Path gameDir, Map<String, Supplier<String>> computed,
            Map<String, ? extends Collection<String>> declarations) {
        this.instanceCache = Cache.instance(gameDir);
        this.cache = instanceCache.namespace("instance");
        this.stores = instanceCache.namespace("bedrock").persisted();
        this.gameDir = gameDir.toAbsolutePath().normalize();
        this.computed = Map.copyOf(computed);
        Record record = read(cache);
        this.previous = new ConcurrentHashMap<>(record.inputs);
        BUILTIN.forEach((name, list) -> list.forEach(paths.computeIfAbsent(name, _ -> ObjSet.tree())::add));
        record.declared.forEach((name, list) -> list.forEach(paths.computeIfAbsent(name, _ -> ObjSet.tree())::add));
        declarations.forEach((name, list) -> list.forEach(paths.computeIfAbsent(name, _ -> ObjSet.tree())::add));

        // What the last launch named is digested before anything this launch can write to it
        record.inputs.keySet().forEach(this::input);
    }

    /**
     * Opens this launch's instance, called by the scan before any game class loads.
     *
     * @param computed     inputs whose digest the caller computes, such as {@link #CLEANROOM} and {@link #MODS}
     * @param declarations paths relative to the game directory by input name, from each mod's {@code mod.json}
     */
    public static Instance open(Path gameDir, Map<String, Supplier<String>> computed,
            Map<String, ? extends Collection<String>> declarations) {
        Instance instance = new Instance(gameDir, computed, declarations);
        current = instance;
        return instance;
    }

    public static Instance current() {
        Instance instance = current;
        Preconditions.checkState(instance != null, "The instance opens with the scan");
        return instance;
    }

    private static Record read(Cache cache) {
        try {
            byte[] bytes = cache.readPersisted(RECORD, Files::readAllBytes);
            if (bytes != null) {
                BytesReader in = new BytesReader(bytes);
                if (in.int32() == MAGIC && in.varUnsignedInt() == FORMAT) {
                    Map<String, List<String>> declared = in.map(BytesReader::text,
                            from -> from.list(BytesReader::text));
                    Map<String, Input> inputs = in.map(BytesReader::text, Input::read);
                    in.expectEnd();
                    return new Record(declared, inputs);
                }
            }
        } catch (IOException | RuntimeException e) {
            CleanroomLog.cache().warn("Dropping the instance record, because it can't be read", e);
        }
        return new Record(Map.of(), Map.of());
    }

    private static byte[] sha256(Path file, byte[] buffer) throws IOException {
        MessageDigest digest = Digests.sha256();
        try (InputStream in = Files.newInputStream(file)) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
        }
        return digest.digest();
    }

    /**
     * A name nothing declares digests as an empty input, and changes once a declaration gives it paths.
     *
     * @return the digest this launch's work is stored under, the same for the whole launch
     */
    public String digest(String name) {
        named.add(name);
        return input(name).join().effective;
    }

    /**
     * The names in sorted order, each with its digest, for a store's signature.
     */
    public String signature(Collection<String> names) {
        return names.stream()
                .distinct()
                .sorted()
                .map(name -> name + "=" + digest(name))
                .collect(Collectors.joining(" "));
    }

    /**
     * Declares the paths a mod's input covers, for a Forge mod without a {@code mod.json}. Each launch that still
     * reads them declares them again, and they take effect from the next launch.
     *
     * @param paths files or directories inside the game directory, relative ones resolved against it
     */
    public void declare(String name, Path... paths) {
        Preconditions.checkArgument(!computed.containsKey(name), "%s is computed by Cleanroom", name);
        ObjSet<String> into = declared.computeIfAbsent(name, _ -> ObjSet.concurrent());
        for (Path path : paths) {
            Path absolute = gameDir.resolve(path).normalize();
            Preconditions.checkArgument(absolute.startsWith(gameDir) && !absolute.equals(gameDir),
                    "%s is not inside the game directory", path);
            into.add(relative(absolute));
        }
    }

    /**
     * Records the digests once loading completes, keeping each one's digest as the launch started under it.
     *
     * @return completes once the record is written
     */
    public CompletableFuture<?> loaded() {
        loaded = CompletableFuture.runAsync(() -> record(true), VIRTUAL);
        return loaded;
    }

    /**
     * Records the digests again as the game exits. An input that changed since loading completed gets a new digest.
     */
    public void exited() {
        loaded.join();
        record(false);
        synchronized (usedStores) {
            if (!storesSwept) {
                Persist.sweep(stores, usedStores);
                storesSwept = true;
            }
        }
    }

    /**
     * Files hashed so far, those that were new or whose size or modification time changed.
     */
    public int hashed() {
        return hashed.get();
    }

    Cache instanceCache() {
        return instanceCache;
    }

    Cache stores() {
        return stores;
    }

    void useStore(Path version) {
        synchronized (usedStores) {
            if (usedStores.add(version)) {
                Persist.used(stores, version);
            }
        }
    }

    private CompletableFuture<Input> input(String name) {
        return inputs.computeIfAbsent(name, key -> CompletableFuture.supplyAsync(() -> start(key), VIRTUAL));
    }

    private Input start(String name) {
        Supplier<String> supplier = computed.get(name);
        if (supplier != null) {
            String digest = supplier.get();
            return new Input(digest, digest, Obj2ObjMap.of());
        }
        // Only compared against here, so its file stamps leave the heap
        Input before = previous.remove(name);
        int hashedBefore = hashed.get();
        Input now = files(name, before == null ? Obj2ObjMap.of() : before.files);
        CleanroomLog.cache()
                .debug("Digested {} over {} files, hashing {}", name, now.files.size(), hashed.get() - hashedBefore);
        Input started = now.withEffective(before != null && before.digest.equals(now.digest)
                        ? before.effective
                        : now.digest);
        recorded.put(name, started);
        // The future outlives the launch's later records, which replace the files
        return new Input(started.digest, started.effective, Obj2ObjMap.of());
    }

    private synchronized void record(boolean absorb) {
        long start = System.nanoTime();
        int hashedBefore = hashed.get();
        for (String name : named) {
            Input before = recorded.get(name);
            if (before != null) {
                Input now = files(name, before.files);
                recorded.put(name,
                        now.withEffective(absorb || now.digest.equals(before.digest) ? before.effective : now.digest));
            }
        }
        BytesWriter out = new BytesWriter().int32(MAGIC).varUnsignedInt(FORMAT);
        Obj2ObjSortedMap<String, ObjSet<String>> sorted = Obj2ObjMap.tree();
        sorted.putAll(declared);
        out.map(sorted.asMap(), BytesWriter::text, (to, list) -> to.list(list.stream().sorted().toList(),
                        BytesWriter::text));
        Obj2ObjSortedMap<String, Input> written = Obj2ObjMap.tree();
        recorded.forEach((name, input) -> {
            if (named.contains(name)) {
                written.put(name, input);
            }
        });
        out.map(written.asMap(), BytesWriter::text, (to, input) -> input.write(to));
        try {
            cache.fromBytes(out.toArray()).put(RECORD);
        } catch (IOException e) {
            CleanroomLog.cache().warn("Could not record the instance", e);
        }
        CleanroomLog.cache()
                .debug("Recorded {} inputs in {} ms, hashing {} files", written.size(),
                        (System.nanoTime() - start) / 1_000_000L, hashed.get() - hashedBefore);
    }

    /**
     * Digests the input's paths, taking each file's SHA-256 from {@code known} while its size and modification time
     * match. A file that can't be read gives a digest no later launch matches.
     */
    private Input files(String name, Obj2ObjMap<String, Stamp> known) {
        Obj2ObjMap<String, Stamp> files = Obj2ObjMap.tree();
        try {
            for (String path : paths.getOrDefault(name, ObjSortedSet.of())) {
                Path root = gameDir.resolve(path);
                if (Files.exists(root)) {
                    walk(root, known, files);
                }
            }
        } catch (IOException e) {
            CleanroomLog.cache().warn("Could not digest the input {}, so what was stored under it is dropped", name, e);
            String digest = UUID.randomUUID().toString();
            return new Input(digest, digest, Obj2ObjMap.of());
        }
        MessageDigest digest = Digests.sha256();
        files.forEach((path, stamp) -> {
            digest.update(path.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update(stamp.sha256);
        });
        String hex = HexFormat.of().formatHex(digest.digest());
        return new Input(hex, hex, files);
    }

    private void walk(Path root, Obj2ObjMap<String, Stamp> known, Obj2ObjMap<String, Stamp> into) throws IOException {
        byte[] buffer = new byte[8192];
        Files.walkFileTree(root, EnumSet.of(FileVisitOption.FOLLOW_LINKS), Integer.MAX_VALUE,
                new SimpleFileVisitor<>() {

                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                        if (attributes.isRegularFile()) {
                            String path = relative(file);
                            long size = attributes.size();
                            long modified = attributes.lastModifiedTime().to(TimeUnit.NANOSECONDS);
                            Stamp stamp = known.get(path);
                            if (stamp == null || stamp.size != size || stamp.modified != modified) {
                                byte[] hash;
                                try {
                                    hash = sha256(file, buffer);
                                } catch (NoSuchFileException e) {
                                    // A mod's temporary file, gone between listing and reading
                                    return FileVisitResult.CONTINUE;
                                }
                                hashed.incrementAndGet();
                                stamp = new Stamp(size, modified, hash);
                            }
                            into.put(path, stamp);
                        }
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFileFailed(Path file, IOException e) throws IOException {
                        if (e instanceof FileSystemLoopException || e instanceof NoSuchFileException) {
                            return FileVisitResult.CONTINUE;
                        }
                        throw e;
                    }

                });
    }

    private String relative(Path path) {
        return gameDir.relativize(path).toString().replace(path.getFileSystem().getSeparator(), "/");
    }

    private record Record(Map<String, List<String>> declared, Map<String, Input> inputs) { }

    /**
     * @param digest    the files as they are now
     * @param effective the digest stored work is keyed by, which survives the launch's own writes while loading
     */
    private record Input(String digest, String effective, Obj2ObjMap<String, Stamp> files) {

        static Input read(BytesReader in) {
            String digest = in.text();
            String effective = in.text();
            Obj2ObjMap<String, Stamp> files = Obj2ObjMap.create();
            files.putAll(in.map(BytesReader::text, from -> new Stamp(from.varUnsignedLong(), from.varSignedLong(),
                            from.raw(32))));
            return new Input(digest, effective, files);
        }

        Input withEffective(String effective) {
            return new Input(digest, effective, files);
        }

        void write(BytesWriter out) {
            out.text(digest)
                    .text(effective)
                    .map(files.asMap(), BytesWriter::text, (to, stamp) -> to.varUnsignedLong(stamp.size)
                                    .varSignedLong(stamp.modified)
                                    .raw(stamp.sha256));
        }

    }

    private record Stamp(long size, long modified, byte[] sha256) { }

}
