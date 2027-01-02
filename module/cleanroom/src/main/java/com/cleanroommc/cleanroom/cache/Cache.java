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

import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import com.google.common.base.Preconditions;
import org.apache.commons.io.function.IOFunction;
import org.apache.commons.io.function.IOSupplier;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.Callable;

/**
 * A file cache confined to a root directory.
 * <p>
 * Pick a cache with {@link #instance()} or {@link #global()}, optionally narrow it with {@link #namespace},
 * describe the content with a {@code from} method, then fetch it under an entry name:
 * <pre>{@code
 * Path jar = Cache.global()
 *         .namespace("mymod")
 *         .fromUrl(URI.create("https://example.com/lib-1.2.jar"))
 *         .expectSha256("2cf24d...")        // optional, the hash is otherwise pinned on first ingestion
 *         .version("1.2")                   // optional, re-ingests when greater than the cached version
 *         .revalidateIf(Duration.ofDays(1)) // optional, URLs only
 *         .get("libs/lib.jar");
 * }</pre>
 * {@link CacheRequest#get} only ingests when it has to, {@link CacheRequest#put} always does.
 * {@link CacheRequest#extract()} caches an archive as its extracted content.
 * Both have async variants that run on a virtual thread.
 * <p>
 * Entries are named by relative paths that may never leave the root, or pass through a symbolic link.
 * <p>
 * Every entry pins its SHA-256. A stored file is hashed again on access only when its size or modification time
 * changed since it was last verified.
 * <p>
 * Each content version has its own path, so updates never replace a file that may be open.
 * Treat returned paths as read-only, and fetch again instead of keeping one across an update.
 * <p>
 * {@link #store} and {@link #stored} keep files named by a hash of their content instead, for content a launch
 * extracts from jars it already holds.
 * <p>
 * Use {@link Persist#store} to reuse computed results across launches while the inputs tracked by
 * {@link Instance} stay the same.
 * <p>
 * Every launch touches the entries it uses. {@link #evict} deletes those left untouched, and the global cache does so
 * once per launch after {@code cleanroom.cache.evictDays} days, 14 by default, never when 0.
 * <p>
 * Failures are {@link java.io.IOException}s, the cache's own are {@link CacheException}s told apart by {@link CacheException#kind()}.
 * Setting {@code cleanroom.cache.offline} to {@code true} stops all URL fetches, cached entries are still served.
 */
public final class Cache {

    static final String META = ".meta";
    static final String LOCK = ".lock";
    static final String VERSIONS = ".versions";
    static final String CONTENT = ".content";

    private static final ObjSet<Path> EVICTING = ObjSet.concurrent();

    private final Path base;
    private final Path root;
    private final boolean persisted;

    private Cache(Path base, Path root, boolean persisted) {
        this.base = base;
        this.root = root;
        this.persisted = persisted;
    }

    /**
     * @return the cache of the open instance
     * @throws IllegalStateException before the scan opens the instance
     * @see #instance(Path)
     */
    public static Cache instance() {
        return Instance.current().instanceCache();
    }

    /**
     * Resolves an instance cache by directory, including before the scan opens the instance.
     *
     * @return the cache of the instance in {@code gameDir}, {@code <gameDir>/.cleanroom/cache} unless {@code cleanroom.cache.root.instance} is set
     */
    public static Cache instance(Path gameDir) {
        String override = System.getProperty("cleanroom.cache.root.instance");
        return at(override != null ? Path.of(override) : gameDir.resolve(".cleanroom").resolve("cache"));
    }

    /**
     * @return the cache shared by every instance, {@code ~/.cleanroom/cache} unless {@code cleanroom.cache.root.global} is set
     */
    public static Cache global() {
        String override = System.getProperty("cleanroom.cache.root.global");
        Cache global = at(override != null
                        ? Path.of(override)
                        : Path.of(System.getProperty("user.home"), ".cleanroom", "cache"));
        long days = Long.getLong("cleanroom.cache.evictDays", 14);
        if (days > 0 && EVICTING.add(global.root())) {
            Thread.ofVirtual().name("cleanroom-cache-evict-0").start(() -> global.evict(Duration.ofDays(days)));
        }
        return global;
    }

    /**
     * Whether a path segment ends in a suffix entries keep their files beside them under, which no name may use.
     */
    public static boolean reserved(String segment) {
        return segment.endsWith(META)
                || segment.endsWith(LOCK)
                || segment.endsWith(VERSIONS)
                || segment.endsWith(CONTENT);
    }

    private static Cache at(Path root) {
        Path absolute = root.toAbsolutePath().normalize();
        // `checkLinks` rejects links at or below the root, so a root the player linked elsewhere starts at its target
        try {
            absolute = absolute.toRealPath();
        } catch (IOException ignored) { }
        return new Cache(absolute, absolute, false);
    }

    private static byte[] bytes(ByteBuffer buffer) {
        byte[] bytes = new byte[buffer.remaining()];
        buffer.duplicate().get(bytes);
        return bytes;
    }

    /**
     * @return a cache rooted at {@code name} under this root
     */
    public Cache namespace(String name) {
        return new Cache(base, resolve(name), persisted);
    }

    /**
     * @return the absolute directory entry names resolve against
     */
    public Path root() {
        return root;
    }

    /**
     * @param uri an HTTP or HTTPS URL
     */
    public CacheRequest fromUrl(URI uri) {
        String scheme = uri.getScheme();
        Preconditions.checkArgument("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme),
                "Only HTTP(S) URLs can be cached: %s", uri);
        return new CacheRequest(this, new CacheRequest.Remote(uri));
    }

    /**
     * @param name a resource name as taken by {@link ClassLoader#getResourceAsStream}
     */
    public CacheRequest fromResource(ClassLoader loader, String name) {
        return new CacheRequest(this, new CacheRequest.Resource(loader, name));
    }

    /**
     * The file is copied into the cache on ingestion.
     * Later changes to it are ignored by {@link CacheRequest#get} until the version or expected hash changes.
     */
    public CacheRequest fromFile(Path file) {
        return new CacheRequest(this, new CacheRequest.Local(file));
    }

    /**
     * Caches the string as encoded in UTF-8.
     */
    public CacheRequest fromString(String value) {
        return fromString(value, StandardCharsets.UTF_8);
    }

    public CacheRequest fromString(String value, Charset charset) {
        return fromBytes(value.getBytes(charset));
    }

    /**
     * The array is copied, later changes to it are not seen.
     */
    public CacheRequest fromBytes(byte[] bytes) {
        return new CacheRequest(this, new CacheRequest.Bytes(bytes.clone()));
    }

    /**
     * The content is only produced when the entry has to be ingested, and need not be the same each time.
     */
    public CacheRequest fromBytes(Callable<byte[]> content) {
        return new CacheRequest(this, new CacheRequest.Lazy(content));
    }

    /**
     * The buffer's remaining bytes are copied, its position is left untouched.
     */
    public CacheRequest fromBuffer(ByteBuffer buffer) {
        return new CacheRequest(this, new CacheRequest.Bytes(bytes(buffer)));
    }

    /**
     * The content is only produced when the entry has to be ingested, and need not be the same each time.
     */
    public CacheRequest fromBuffer(Callable<ByteBuffer> content) {
        return fromBytes(() -> bytes(content.call()));
    }

    /**
     * The entry as an earlier run stored it, ingesting nothing.
     *
     * @return the verified content, or null when the entry is missing or corrupt
     */
    @Nullable
    public Path existing(String name) throws IOException {
        return lookup().existing(name);
    }

    /**
     * The SHA-256 the entry pins, verified like {@link #existing}, so a caller can compare content without reading it.
     *
     * @return lowercase hex, or null when the entry is missing or corrupt
     */
    @Nullable
    public String sha256(String name) throws IOException {
        return lookup().sha256(name);
    }

    /**
     * The file {@code <key>/<name>} that {@link #store} stored, when it still holds content of this size and CRC-32.
     *
     * @param key a hash of the content
     */
    @Nullable
    public Path stored(String key, String name, long size, long crc) throws IOException {
        return Contents.stored(this, key, name, size, crc);
    }

    /**
     * Copies the content to {@code <key>/<name>}, unless {@link #stored} already holds it.
     *
     * @param key a hash of the content, or null to name it by the SHA-256 of the bytes copied
     * @throws IOException if the content does not match the CRC-32
     */
    public Path store(@Nullable String key, String name, long size, long crc, IOSupplier<InputStream> content)
            throws IOException {
        return Contents.store(this, key, name, size, crc, content);
    }

    /**
     * Deletes every entry under this root that no launch touched for this long, logging what it could not delete.
     */
    public void evict(Duration unused) {
        Instant cutoff = Instant.now().minus(unused);
        try {
            checkLinks(root);
            Eviction.evict(this, root, cutoff);
        } catch (NoSuchFileException _) {
            // Nothing was ever cached
        } catch (IOException e) {
            CleanroomLog.cache().warn("Cannot evict unused entries of the cache {}", root, e);
        }
    }

    Cache persisted() {
        return new Cache(base, resolve("persist"), true);
    }

    boolean prunesVersions() {
        return persisted;
    }

    <T> @Nullable T readPersisted(String name, IOFunction<Path, T> read) throws IOException {
        return lookup().readPersisted(name, read);
    }

    /**
     * @return the validated path naming an entry, never the root itself
     */
    Path entry(String name) {
        Path path = resolve(name);
        Preconditions.checkArgument(!path.equals(root), "Not a valid cache entry name: %s", name);

        return path;
    }

    /**
     * Rejects any existing symbolic link between the outermost root and the path, both inclusive.
     */
    void checkLinks(Path path) throws CacheException {
        for (Path current = path; current != null && current.startsWith(base); current = current.getParent()) {
            if (Files.isSymbolicLink(current)) {
                throw new CacheException(CacheException.Kind.UNSAFE_PATH, "Symbolic link in cache path: " + current);
            }
        }
    }

    /**
     * A request that only reads existing entries.
     */
    private CacheRequest lookup() {
        return new CacheRequest(this, new CacheRequest.Bytes(new byte[0]));
    }

    // Rejecting backslashes and colons on every OS covers drive letters and UNC prefixes
    private Path resolve(String name) {
        Preconditions.checkArgument(!name.isEmpty()
                        && name.indexOf('\0') < 0
                        && name.indexOf('\\') < 0
                        && name.indexOf(':') < 0,
                "Not a valid cache path: %s", name);
        Path path = root.resolve(name).normalize();
        Preconditions.checkArgument(path.startsWith(root), "Cache path escapes its root: %s", name);

        for (Path segment : root.relativize(path)) {
            Preconditions.checkArgument(!reserved(segment.toString()), "Cache path uses a reserved suffix: %s", name);
        }
        return path;
    }

}
