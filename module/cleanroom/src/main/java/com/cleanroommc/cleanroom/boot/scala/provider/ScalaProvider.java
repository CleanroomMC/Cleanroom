/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.scala.provider;

import com.cleanroommc.cleanroom.boot.scala.ScalaRuntimes;
import com.cleanroommc.cleanroom.boot.scala.ScalaRuntimes.Jar;
import com.cleanroommc.cleanroom.boot.scala.ScalaRuntimes.Provided;
import com.cleanroommc.cleanroom.boot.util.Parallelism;
import com.cleanroommc.cleanroom.cache.Cache;
import com.cleanroommc.cleanroom.cache.CacheException;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.vectra.api.map.objs.Obj2BooleanMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;

import com.google.common.hash.Hashing;
import com.google.common.io.MoreFiles;
import org.jspecify.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.cert.Certificate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * Provides Scala to mods without Scala mods of their own. Scala 2.11 lives in {@code scala211}, so mods written in it
 * are rewritten to match, and Scala 3 keeps {@code scala} untouched. Both runtimes and the rewritten jars are cached.
 */
public final class ScalaProvider {

    /**
     * Packages the game loader never transforms
     */
    public static final List<String> EXCLUSIONS = List.of("scala.", "scala211.");

    // Bump when ScalaRemapper's output changes, so cached jars are rewritten again
    private static final String REMAPPER_VERSION = "3";
    private static final String CENTRAL = "https://repo1.maven.org/maven2/";
    private static final Artifact SCALA_211 = new Artifact(
            "https://maven.cleanroommc.com/com/cleanroommc/scala211/1.0.0/scala211-1.0.0.jar",
            "99e99f89d3a36d354e48787d22a2ee57bb6c254ac856f29d54132a9f00685490");
    private static final List<Artifact> SCALA_3 = List.of(new Artifact(CENTRAL
                            + "org/scala-lang/scala-library/3.10.0/scala-library-3.10.0.jar",
                    "b47befb29e02bbc08a10bbd387b35cf80ff9bf04fda8fdf3dda6c8ad6895f325"),
            new Artifact(CENTRAL
                            + "org/scala-lang/modules/scala-parser-combinators_3/2.5.0/scala-parser-combinators_3-2.5.0.jar",
                    "b0bd92c899104db8ce82b675a6bc54cfd9da80b81a6ce4c15451819dfd5b12cc"));
    private static final Artifact CONFIG = new Artifact(CENTRAL + "com/typesafe/config/1.2.1/config-1.2.1.jar",
            "c160fbd78f51a0c2375a794e435ce2112524a6871f64d0331895e9e26ee8b9ee");
    private static final Obj2ObjMap<Path, Path> ORIGINALS = Obj2ObjMap.concurrent();

    private ScalaProvider() { }

    /**
     * Implements {@link ScalaRuntimes}.
     *
     * @throws MissingRuntimes when a runtime is neither cached nor put by hand, and can't be downloaded
     */
    public static Provided provide(List<Jar> jars, boolean hasScala, boolean config) {
        Set<String> modernMods = new HashSet<>();
        boolean legacy = false;
        boolean modern = false;
        for (Jar jar : jars) {
            if (jar.modern()) {
                modern = true;
                modernMods.addAll(jar.modIds());
            }
            legacy |= jar.swappable() && jar.legacy() && !jar.modern();
        }
        modern &= !hasScala;

        Obj2BooleanMap<Jar> rewrites = Obj2BooleanMap.linked();
        for (Jar jar : jars) {
            if (!jar.swappable() || jar.modern()) {
                continue;
            }
            // Java addons follow the mods they were written against
            boolean addsOnModern = jar.dependencies().stream().anyMatch(modernMods::contains);
            if (jar.legacy() || (jar.linked() ? legacy && !addsOnModern : jar.shim())) {
                rewrites.put(jar, jar.legacy() || jar.linked());
            }
        }
        List<Artifact> runtimes = new ArrayList<>();
        if (legacy) {
            runtimes.add(SCALA_211);
        }
        if (modern) {
            runtimes.addAll(SCALA_3);
        }
        if (config) {
            runtimes.add(CONFIG);
        }
        if (runtimes.isEmpty() && rewrites.isEmpty()) {
            return new Provided(List.of(), Map.of());
        }

        long start = System.nanoTime();
        Cache cache = Cache.global().namespace("scala");
        List<Path> fetched = new ArrayList<>();
        Obj2ObjMap<Path, Path> rewritten = Obj2ObjMap.create();
        // Each rewrite holds its whole jar in memory
        Semaphore rewriteSlots = new Semaphore(Parallelism.threads());
        try (ExecutorService executor = Executors.newThreadPerTaskExecutor(Thread.ofVirtual()
                        .name("cleanroom-scala-", 0)
                        .factory())) {
            Obj2ObjOrderedMap<Artifact, Future<Path>> fetching = Obj2ObjMap.linked();
            runtimes.forEach(runtime -> fetching.put(runtime, executor.submit(() -> runtime.fetch(cache))));
            Obj2ObjMap<Path, Future<Path>> rewriting = Obj2ObjMap.create();
            rewrites.forEach((jar, toLegacy) -> rewriting.put(jar.path(), executor.submit(() -> rewrite(cache,
                            rewriteSlots, jar.path(), toLegacy))));
            List<Throwable> missing = new ArrayList<>();
            fetching.forEach((_, future) -> {
                try {
                    fetched.add(Parallelism.join(future, "A Scala runtime could not be fetched"));
                } catch (RuntimeException e) {
                    missing.add(e.getCause());
                }
            });
            if (!missing.isEmpty()) {
                throw new MissingRuntimes(missing);
            }
            rewriting.forEach((original, future) -> {
                try {
                    Path path = Parallelism.join(future, "The rewrite failed");
                    rewritten.put(original, path);
                    ORIGINALS.put(path, original);
                } catch (RuntimeException e) {
                    CleanroomLog.scala()
                            .error("Failed to rewrite {} for Scala, loading it as is", original.getFileName(), e);
                }
            });
        }
        CleanroomLog.scala()
                .info("Provided Scala in {} ms. Scala 2.11: {}, Scala 3: {}, rewritten jars: {}",
                        (System.nanoTime() - start) / 1_000_000L, legacy, modern, rewritten.size());
        return new Provided(fetched, rewritten.asMap());
    }

    /**
     * Rewritten jars carry no signatures, so mods expecting a fingerprint get the certificates of the original jar.
     */
    public static Certificate @Nullable [] certificates(Class<?> clazz, File source) {
        java.security.CodeSource codeSource = clazz.getProtectionDomain().getCodeSource();
        Certificate[] certificates = codeSource == null ? null : codeSource.getCertificates();
        Path original = ORIGINALS.get(source.toPath().toAbsolutePath().normalize());
        if (certificates != null || original == null) {
            return certificates;
        }
        try (JarFile jar = new JarFile(original.toFile(), true)) {
            JarEntry entry = jar.getJarEntry(clazz.getName().replace('.', '/') + ".class");
            if (entry == null) {
                return null;
            }
            // Certificates are only known once the entry has been read through
            try (InputStream in = jar.getInputStream(entry)) {
                in.transferTo(OutputStream.nullOutputStream());
            }
            return entry.getCertificates();
        } catch (IOException | SecurityException e) {
            CleanroomLog.scala().warn("Failed to read the certificates of {}", original.getFileName(), e);
            return null;
        }
    }

    private static Path rewrite(Cache cache, Semaphore slots, Path jar, boolean legacy) throws IOException {
        String hash = MoreFiles.asByteSource(jar).hash(Hashing.sha256()).toString();
        // An older build would take a newer build's jar at the same path, so each version has its own
        return cache.fromBytes(() -> {
            slots.acquireUninterruptibly();
            try {
                return ScalaRemapper.remap(jar.toFile(), legacy);
            } finally {
                slots.release();
            }
        }).get((legacy ? "legacy-" : "shim-") + REMAPPER_VERSION + "/" + hash + "/" + jar.getFileName());
    }

    private record Artifact(String url, String sha256) {

        /**
         * @throws IOException telling the player what to do, a file put by hand at the path it names is taken
         */
        private Path fetch(Cache cache) throws IOException {
            String name = url.substring(url.lastIndexOf('/') + 1);
            Path placed = cache.root().resolve(name);
            try {
                return cache.fromUrl(URI.create(url)).expectSha256(sha256).get(name);
            } catch (IOException | RuntimeException | LinkageError e) {
                // Java's HTTP client can fail to start with an Error, which leaves a file put by hand as good as before
                CacheException cached = e instanceof CacheException failure ? failure : null;
                if (e instanceof IOException && (cached == null || cached.kind() == CacheException.Kind.UNSAFE_PATH)) {
                    throw new IOException(name + " can't be saved in " + cache.root() + ". " + e, e);
                }
                if (Files.isRegularFile(placed)) {
                    try {
                        return cache.fromFile(placed).expectSha256(sha256).get(name);
                    } catch (IOException unusable) {
                        unusable.addSuppressed(e);
                        throw new IOException(placed
                                        + " can't be used, it may be damaged or another file. Delete it, then download "
                                        + url + " again and save it there. " + unusable.getMessage(),
                                unusable);
                    }
                }
                String reason = switch (cached == null ? null : cached.kind()) {
                    case OFFLINE ->
                            "there is no connection to " + URI.create(url).getHost() + " ("
                                    + (e.getCause() == null ? "the option cleanroom.cache.offline is on" : e.getCause())
                                    + "). Connect to the internet and start Minecraft again";
                    case HASH_MISMATCH ->
                            "its download was damaged or changed on the way, with a wrong checksum. "
                                    + "Start Minecraft again";
                    case null -> "its download failed with " + e + ". Start Minecraft again";
                    default -> "its download failed with " + e.getMessage() + ". Start Minecraft again";
                };
                throw new IOException(name + " is missing, and " + reason + ", or download " + url
                                + " yourself and save it as " + placed,
                        e);
            }
        }

    }

    /**
     * Runtimes the installed mods need and boot can't go on without.
     */
    public static final class MissingRuntimes extends RuntimeException {

        private final List<String> problems;

        private MissingRuntimes(List<Throwable> failures) {
            List<String> problems = failures.stream().map(Throwable::getMessage).toList();
            super("Mods need files that Cleanroom could not get:\n" + String.join("\n", problems), failures.getFirst());
            this.problems = problems;
            failures.stream().skip(1).forEach(this::addSuppressed);
        }

        /**
         * @return what the player can do about each file
         */
        public List<String> problems() {
            return problems;
        }

    }

}
