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

import com.cleanroommc.cleanroom.marshal.MarshalException;
import com.cleanroommc.cleanroom.marshal.Marshaller;
import com.cleanroommc.cleanroom.marshal.Unmarshaller;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.Digests;

import com.google.common.io.MoreFiles;
import com.google.common.io.RecursiveDeleteOption;
import org.apache.commons.io.function.IOFunction;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

/**
 * Work a launch repeats, kept for the next launch while the {@link Instance} inputs it depends on stay the same:
 * <pre>{@code
 * Persist store = Persist.store("mymod/index", Instance.MODS, Instance.CONFIGS, "mymod").version(2);
 * byte[] index = store.get("index");
 * if (index == null) {
 *     index = build();
 *     store.put("index", index);
 * }
 * }</pre>
 * A store opened under a version or an input digest it wasn't written under starts empty. A store is dropped whole,
 * its files deleted, after three launches exit without using it, so another process sharing the instance keeps its
 * own. It opens on first use. Writes run behind, in order, on a virtual thread.
 * <p>
 * Entries are named by relative paths, as {@link Cache} names them.
 */
public final class Persist {

    private static final Executor VIRTUAL = Executors.newThreadPerTaskExecutor(Thread.ofVirtual()
                    .name("cleanroom-cache-persist-", 0)
                    .factory());
    private static final Pattern STORE_KEY = Pattern.compile("[0-9a-f]{16}");
    private static final String UNUSED = ".unused.lock";
    private static final int UNUSED_LAUNCHES = 3;

    private final String name;
    private final List<String> inputs;
    private final int version;

    private @Nullable Cache cache;
    private CompletableFuture<?> writes = CompletableFuture.completedFuture(null);

    private Persist(String name, List<String> inputs, int version) {
        this.name = name;
        this.inputs = inputs;
        this.version = version;
    }

    /**
     * @param name   the store's path in the instance cache, such as {@code mymod/index}
     * @param inputs the {@link Instance} inputs the store's content depends on
     */
    public static Persist store(String name, String... inputs) {
        return new Persist(name, List.of(inputs), 0);
    }

    static void used(Cache stores, Path version) {
        try {
            stores.checkLinks(version);
            for (Path dir = version; !dir.equals(stores.root()); dir = dir.getParent()) {
                if (STORE_KEY.matcher(dir.getFileName().toString()).matches()) {
                    Files.deleteIfExists(dir.resolve(UNUSED));
                }
            }
        } catch (IOException e) {
            CleanroomLog.cache().warn("Could not reset the unused launch count for {}", version, e);
        }
    }

    static void sweep(Cache stores, Set<Path> used) {
        List<Path> expired = new ArrayList<>();
        try {
            stores.checkLinks(stores.root());
            Files.walkFileTree(stores.root(), new SimpleFileVisitor<>() {

                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) throws IOException {
                    if (dir.equals(stores.root()) || !STORE_KEY.matcher(dir.getFileName().toString()).matches()) {
                        return FileVisitResult.CONTINUE;
                    }
                    if (used.contains(dir)) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    if (used.stream().anyMatch(path -> path.startsWith(dir))) {
                        return FileVisitResult.CONTINUE;
                    }
                    Path count = dir.resolve(UNUSED);
                    int missed = 0;
                    try (var in = Files.newInputStream(count, LinkOption.NOFOLLOW_LINKS)) {
                        missed = Math.max(0, in.read());
                    } catch (NoSuchFileException _) {
                        // This store has no earlier unused launch recorded
                    }
                    if (missed + 1 >= UNUSED_LAUNCHES) {
                        expired.add(dir);
                    } else {
                        Files.write(count, new byte[] { (byte) (missed + 1) }, StandardOpenOption.CREATE,
                                StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS);
                    }
                    return FileVisitResult.SKIP_SUBTREE;
                }

            });
        } catch (NoSuchFileException _) {
            // No stores have opened yet
        } catch (IOException e) {
            CleanroomLog.cache().warn("Could not age unused stores under {}", stores.root(), e);
        }
        expired.forEach(Persist::delete);
    }

    private static void delete(Path path) {
        try {
            MoreFiles.deleteRecursively(path, RecursiveDeleteOption.ALLOW_INSECURE);
        } catch (NoSuchFileException _) {
            // Another launch dropped it first
        } catch (IOException e) {
            CleanroomLog.cache().warn("Could not delete the dropped store {}", path, e);
        }
    }

    /**
     * @return this store at {@code version}, which starts empty rather than reading what other versions wrote
     */
    public Persist version(int version) {
        return new Persist(name, inputs, version);
    }

    /**
     * @return the entry's content, or null when it is missing or the store was dropped
     */
    public byte @Nullable [] get(String key) {
        return read(key, Files::readAllBytes);
    }

    /**
     * @return the decoded value, or null when the bytes are unavailable
     * @throws MarshalException when the bytes cannot be decoded as exactly one value
     */
    public <T> @Nullable T get(String key, Unmarshaller<? extends T> unmarshaller) {
        byte[] bytes = get(key);
        return bytes == null ? null : unmarshaller.fromBytes(bytes);
    }

    /**
     * The entry mapped read-only, for content too large to read onto the heap. It stays valid after the entry is
     * written again.
     * <p>
     * On Windows, the mapping can delay deletion of replaced entries and dropped stores until the buffer is
     * garbage-collected. Reserve this for long-lived read-only stores. Use {@link #get(String)} for entries
     * that change often.
     *
     * @return null when the entry is missing or the store was dropped
     */
    public @Nullable ByteBuffer map(String key) {
        return read(key, file -> {
            try (FileChannel channel = FileChannel.open(file)) {
                return channel.map(FileChannel.MapMode.READ_ONLY, 0, channel.size());
            }
        });
    }

    /**
     * Writes behind. The array is copied, later changes to it are not seen.
     */
    public void put(String key, byte[] value) {
        byte[] copy = value.clone();
        put(key, () -> copy);
    }

    /**
     * Encodes a snapshot of the value on the calling thread and queues the disk write.
     *
     * @throws MarshalException when the value cannot be encoded
     */
    public <T> void put(String key, T value, Marshaller<? super T> marshaller) {
        byte[] bytes = marshaller.toBytes(value);
        put(key, () -> bytes);
    }

    /**
     * Writes behind, producing the content on the writing thread.
     *
     * @return completes with whether the write landed, a failed one only logs
     */
    public CompletableFuture<Boolean> put(String key, Callable<byte[]> content) {
        CacheRequest request = cache().fromBytes(content);
        synchronized (this) {
            CompletableFuture<Boolean> write = writes.thenApplyAsync(_ -> {
                        try {
                            request.put(key);
                            return true;
                        } catch (Throwable e) {
                            // A thrown write would skip every later one
                            CleanroomLog.cache().warn("Could not write {} to the store {}", key, name, e);
                            return false;
                        }
                    },
                    VIRTUAL);
            writes = write;
            return write;
        }
    }

    /**
     * Deletes an entry behind the writes so far. A failure only logs.
     */
    public void delete(String key) {
        Cache cache = cache();
        synchronized (this) {
            writes = writes.thenRunAsync(() -> {
                        try {
                            CacheRequest.evict(cache, cache.entry(key), Instant.MAX);
                        } catch (NoSuchFileException _) {
                            // Nothing was stored
                        } catch (Throwable e) {
                            CleanroomLog.cache().warn("Could not delete {} from the store {}", key, name, e);
                        }
                    },
                    VIRTUAL);
        }
    }

    /**
     * Waits for the writes so far.
     */
    public void flush() {
        CompletableFuture<?> pending;
        synchronized (this) {
            pending = writes;
        }
        pending.join();
    }

    private <T> @Nullable T read(String key, IOFunction<Path, T> read) {
        try {
            return cache().readPersisted(key, read);
        } catch (IOException e) {
            CleanroomLog.cache().warn("Could not read {} from the store {}", key, name, e);
            return null;
        }
    }

    private synchronized Cache cache() {
        if (cache == null) {
            Instance instance = Instance.current();
            Cache base = instance.stores().namespace(name);
            byte[] signature = (version + " " + instance.signature(inputs)).getBytes(StandardCharsets.UTF_8);
            String key = HexFormat.of().formatHex(Digests.sha256().digest(signature), 0, 8);
            cache = base.namespace(key);
            instance.useStore(cache.root());
        }
        return cache;
    }

}
