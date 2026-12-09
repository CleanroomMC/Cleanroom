/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata;

import com.cleanroommc.cleanroom.boot.util.Parallelism;
import com.cleanroommc.cleanroom.label.Labels;
import com.cleanroommc.cleanroom.strata.condition.Conditions;
import com.cleanroommc.cleanroom.strata.dialect.JsonDialect;
import com.cleanroommc.cleanroom.strata.merge.Deposit;
import com.cleanroommc.cleanroom.strata.source.Discovery;
import com.cleanroommc.cleanroom.strata.source.Sample;
import com.cleanroommc.cleanroom.strata.source.Strata;
import com.cleanroommc.cleanroom.strata.source.Stratum;
import com.cleanroommc.cleanroom.strata.source.StratumProvider;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.FileSchema;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import org.jspecify.annotations.Nullable;

import net.minecraftforge.common.crafting.CraftingHelper;
import net.minecraftforge.common.crafting.JsonContext;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * One run of a pipeline's prepare stage. Opens sources, decodes files in coarse chunks with a bounded worker pool,
 * and bakes categories in dependency waves off the game thread.
 */
public final class Preparation implements AutoCloseable {

    static final ScopedValue<Map<Vein<?, ?>, @Nullable Object>> PREPARED = ScopedValue.newInstance();
    static final ScopedValue<Boolean> CHECKING = ScopedValue.newInstance();
    static final ScopedValue<byte[]> RAW_JSON_BYTES = ScopedValue.newInstance();

    private static final Semaphore DECODING = new Semaphore(Parallelism.threads());
    private static final int INLINE_THRESHOLD = 32;
    private static final int CHUNK_SIZE = 32;
    private static final String REMOVE = "remove";

    private final StrataPipeline pipeline;
    private final StrataRegistry registry;
    private final Executor scheduler;
    private final boolean checking;
    private final List<Strata> opened = new ArrayList<>();
    private final AtomicInteger finished = new AtomicInteger();

    private ObjSet<Vein<?, ?>> selected = ObjSet.of();
    private Map<StratumProvider, Supplier<List<Stratum>>> captured = Map.of();
    private long start;
    private volatile int total = -1;

    /**
     * @param scheduler runs what a condition asks of the game thread
     */
    Preparation(StrataPipeline pipeline, Executor scheduler, boolean checking) {
        this.pipeline = pipeline;
        this.registry = pipeline.registry();
        this.scheduler = scheduler;
        this.checking = checking;
    }

    /**
     * @return what identifies the category being prepared on this thread, or null outside a prepare
     */
    public static @Nullable Object current() {
        return PREPARED.isBound() ? PREPARED.get() : null;
    }

    @SuppressWarnings("unchecked")
    static <R> R prepared(Vein<?, R> dependency) {
        if (!PREPARED.isBound()) {
            throw new IllegalStateException("prepared() is only available inside prepare()");
        }
        Map<Vein<?, ?>, @Nullable Object> dependencies = PREPARED.get();
        Object result = dependencies.get(dependency);
        if (result == null) {
            throw new IllegalStateException("'" + dependency.key() + "' is not a dependency of this category");
        }
        if (result instanceof Missing missing) {
            missing.read = true;
            throw new IllegalStateException(missing.message());
        }
        return (R) result;
    }

    static boolean removes(JsonObject object) {
        if (!(object.get(REMOVE) instanceof JsonPrimitive remove) || !remove.isBoolean() || !remove.getAsBoolean()) {
            return false;
        }
        for (String member : object.keySet()) {
            if (!member.equals(REMOVE)
                    && !member.equals(Conditions.MEMBER)
                    && !member.equals(FileSchema.MEMBER)
                    && !member.equals("$schema")) {
                return false;
            }
        }
        return true;
    }

    private static List<String> outside(List<Sample> resources, List<Stratum> strata) {
        Set<String> owned = new HashSet<>();
        owned.add("minecraft");
        strata.forEach(stratum -> owned.addAll(stratum.modIds()));
        owned.remove(Labels.SHARED);
        Obj2ObjOrderedMap<Stratum, List<String>> files = Obj2ObjMap.linked();
        for (Sample resource : resources) {
            String namespace = resource.id().namespace();
            Stratum stratum = resource.stratum();
            if (stratum.isMod() && owned.contains(namespace) && !stratum.modIds().contains(namespace)) {
                files.computeIfAbsent(stratum, _ -> new ArrayList<>()).add(resource.id().toString());
            }
        }
        List<String> lines = new ArrayList<>(files.size());
        files.forEach((mod, ids) -> {
            int shown = Math.min(ids.size(), 10);
            lines.add("'" + mod.name() + "' ships " + ids.size() + " file(s) outside its own namespace: " + String.join(
                                    ", ", ids.subList(0, shown))
                            + (shown < ids.size() ? " and " + (ids.size() - shown) + " more" : ""));
        });
        return lines;
    }

    @Override
    public void close() {
        opened.forEach(Strata::close);
    }

    /**
     * Runs {@code read} as the category's own prepare would, with its dependencies readable.
     */
    public <T> T reading(Vein<?, ?> vein, Callable<T> read) throws Exception {
        return bound(dependencies(vein, Map.of()), read).call();
    }

    /**
     * Runs the category's contributions.
     *
     * @return what they add, with the edits last
     */
    public <E> List<Deposit<E>> entries(Vein<E, ?> category) {
        List<Deposit<E>> code = new ArrayList<>();
        List<Deposit<E>> edits = new ArrayList<>();
        for (StrataRegistry.Contribution<E> hook : registry.contributions(category)) {
            Vein.Entries<E> out = new Vein.Entries<>(hook.edits() ? edits : code, Stratum.code(hook.modId(),
                            hook.edits()),
                    category);
            try {
                hook.action().accept(out);
            } catch (RuntimeException | Error e) {
                throw new IllegalStateException("the entries from '" + hook.modId() + "' threw " + e, e);
            } finally {
                out.close();
            }
        }
        code.addAll(edits);
        return code;
    }

    public boolean holds(Sample resource, JsonElement condition) {
        JsonArray conditions = new JsonArray();
        conditions.add(condition);
        String namespace = resource.id().namespace();
        DECODING.acquireUninterruptibly();
        try {
            return resource.legacy()
                    ? onGameThread(() -> CraftingHelper.processConditions(conditions, new JsonContext(namespace)))
                    : registry.conditions().holds(conditions, namespace, this::onGameThread);
        } finally {
            DECODING.release();
        }
    }

    /**
     * Tests a file's conditions. Strata's own are taken out, since the category's function has no use for them.
     */
    private boolean holds(JsonElement document, String namespace, boolean legacy) {
        JsonObject object = document instanceof JsonObject json ? json : null;
        if (legacy) {
            return object == null
                    || !object.has(Conditions.MEMBER)
                    || onGameThread(() -> CraftingHelper.processConditions(object, Conditions.MEMBER,
                            new JsonContext(namespace)));
        }
        return registry.conditions()
                .holds(object == null ? null : object.remove(Conditions.MEMBER), namespace, this::onGameThread);
    }

    /**
     * @return null when a condition leaves the file out
     */
    public <E> @Nullable Deposit<E> decode(Decoder<E> decoder, Sample resource, byte[] bytes) throws IOException,
            InterruptedException {
        DECODING.acquire();
        try {
            JsonElement document = decoder.conditional() ? JsonDialect.parse(bytes, resource::file) : null;
            boolean legacy = resource.legacy();
            boolean owned = legacy && decoder.ownsLegacyConditions();
            if (document != null && !owned) {
                if (!holds(document, resource.id().namespace(), legacy)) {
                    return null;
                }
                if (document instanceof JsonObject object && removes(object)) {
                    return Deposit.removal(resource.id(), resource.stratum());
                }
            }
            E value = owned
                    ? ScopedValue.where(RAW_JSON_BYTES, bytes)
                            .call(() -> decoder.decode(resource.id(), bytes, document))
                    : decoder.decode(resource.id(), bytes, document);
            if (value == null) {
                throw new IOException("The decoder read nothing from it");
            }
            return new Deposit<>(resource.id(), resource.stratum(), value);
        } catch (IOException | InterruptedException | RuntimeException | Error e) {
            throw e;
        } catch (Exception e) {
            throw new IOException(e);
        } finally {
            DECODING.release();
        }
    }

    /**
     * @return the entry, null when a condition leaves the file out, or what it threw
     */
    private @Nullable Object decode(Vein<?, ?> vein, Sample resource) {
        try {
            return decode(vein.decoder(resource.name()), resource, resource.read());
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError error) {
                throw error;
            }
            if (t instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return t;
        }
    }

    float progress() {
        int count = total;
        return count < 0 ? 0 : count == 0 ? 1 : finished.get() / (float) count;
    }

    long millis() {
        return (System.nanoTime() - start) / 1_000_000L;
    }

    /**
     * Picks the categories to prepare and reads the game state their basins need, on the game thread.
     */
    void select(ObjSet<Vein<?, ?>> veins) {
        Map<StratumProvider, Supplier<List<Stratum>>> captured = new LinkedHashMap<>();
        for (Basin basin : registry.basins()) {
            if (veins.stream().anyMatch(vein -> vein.basin() == basin)) {
                captured.computeIfAbsent(basin.provider(), StratumProvider::capture);
            }
        }
        this.captured = captured;
        this.selected = veins;
    }

    /**
     * Prepares every selected category on a worker.
     */
    Map<Vein<?, ?>, Result> prepare() {
        start = System.nanoTime();
        total = selected.size();
        Map<StratumProvider, List<Stratum>> stacks = new HashMap<>();
        captured.forEach((provider, sources) -> {
            Strata stack = new Strata(sources.get());
            opened.add(stack);
            stacks.put(provider, stack.layers());
        });
        Obj2ObjOrderedMap<Vein<?, ?>, Result> results = Obj2ObjMap.linked();
        try (ExecutorService executor = Executors.newThreadPerTaskExecutor(Thread.ofVirtual()
                        .name("cleanroom-strata-prepare-", 0)
                        .factory())) {
            for (List<Vein<?, ?>> wave : registry.waves()) {
                Obj2ObjMap<Vein<?, ?>, Future<Result>> futures = Obj2ObjMap.linked();
                for (Vein<?, ?> vein : wave) {
                    if (selected.contains(vein)) {
                        List<Stratum> layers = stacks.get(vein.basin().provider());
                        Map<Vein<?, ?>, @Nullable Object> reads = dependencies(vein, results.asMap());
                        futures.put(vein, executor.submit(bound(reads, () -> prepare(vein, layers, reads))));
                    }
                }
                futures.forEach((vein, future) -> {
                    results.put(vein, join(vein, future));
                    finished.incrementAndGet();
                });
            }
        }
        return results.asMap();
    }

    @SuppressWarnings("unchecked")
    private <E> Result prepare(Vein<E, ?> vein, List<Stratum> strata, Map<Vein<?, ?>, @Nullable Object> reads) {
        long start = System.nanoTime();
        String key = vein.key();
        List<Sample> resources = new ArrayList<>();
        for (Stratum stratum : strata) {
            resources.addAll(Discovery.files(vein, stratum));
        }
        if (vein.basin() == Basin.DATA) {
            outside(resources, strata).forEach(line -> Reported.warn(CleanroomLog.strata(), "[" + key + "] " + line));
        }
        List<Deposit<E>> code;
        try {
            code = entries(vein);
        } catch (RuntimeException | Error e) {
            CleanroomLog.strata().error("[{}] keeps its previous state, because {}", key, e.getMessage(), e);
            return Result.failed(vein, e.getMessage());
        }
        int count = resources.size();
        Object[] decoded = decodeAll(vein, resources, reads);
        int belowFiles = 0;
        while (belowFiles < code.size() && code.get(belowFiles).source().band() == Stratum.Band.CODE) {
            belowFiles++;
        }
        List<Deposit<E>> entries = new ArrayList<>(code.size() + count);
        entries.addAll(code.subList(0, belowFiles));
        List<Deposit<E>> edits = code.subList(belowFiles, code.size());
        boolean editsPlaced = edits.isEmpty();
        List<String> problems = new ArrayList<>();
        int malformed = 0;
        int conditioned = 0;
        for (int i = 0; i < count; i++) {
            Sample resource = resources.get(i);
            if (!editsPlaced && resource.stratum().band().compareTo(Stratum.Band.EDITS) > 0) {
                entries.addAll(edits);
                editsPlaced = true;
            }
            Object slot = decoded[i];
            if (slot == null) {
                conditioned++;
            } else if (slot instanceof Throwable cause) {
                if (pipeline.stopped()) {
                    throw new CancellationException("The server stopped");
                }
                if (cause instanceof FileSchema.UnsupportedSchemaException) {
                    throw new FileSchema.UnsupportedSchemaException(resource.name() + " from '"
                                    + resource.stratum().name() + "': " + cause.getMessage());
                }
                Reported.skip(key, resource.name(), resource.stratum(), cause, problems);
                malformed++;
            } else {
                entries.add((Deposit<E>) slot);
            }
        }
        if (!editsPlaced) {
            entries.addAll(edits);
        }
        for (Object read : reads.values()) {
            if (read instanceof Missing missing && missing.read) {
                CleanroomLog.strata().error("[{}] keeps its previous state, because {}", key, missing.message());
                return Result.failed(vein, missing.message());
            }
        }
        Object baked = vein.prepare(Collections.unmodifiableList(entries));
        if (baked == null) {
            throw new IllegalStateException("Strata category '" + key + "' baked a null result");
        }
        return new Result(vein, baked, count, malformed, conditioned, (System.nanoTime() - start) / 1_000_000L,
                problems);
    }

    private Object[] decodeAll(Vein<?, ?> vein, List<Sample> resources, Map<Vein<?, ?>, @Nullable Object> reads) {
        int count = resources.size();
        Object[] out = new Object[count];
        if (count == 0) {
            return out;
        }
        int workers = Parallelism.serial() || count <= INLINE_THRESHOLD
                ? 0
                : Math.min(Parallelism.threads(), (count + CHUNK_SIZE - 1) / CHUNK_SIZE);
        if (workers <= 1) {
            for (int i = 0; i < count; i++) {
                out[i] = decode(vein, resources.get(i));
            }
            return out;
        }
        AtomicInteger next = new AtomicInteger();
        AtomicBoolean abort = new AtomicBoolean();
        Runnable loop = () -> ScopedValue.where(PREPARED, reads).where(CHECKING, checking).run(() -> {
            while (!abort.get()) {
                int start = next.getAndAdd(CHUNK_SIZE);
                if (start >= count) {
                    break;
                }
                int end = Math.min(start + CHUNK_SIZE, count);
                for (int i = start; i < end; i++) {
                    if (abort.get()) {
                        break;
                    }
                    Object item = decode(vein, resources.get(i));
                    out[i] = item;
                    if (item instanceof FileSchema.UnsupportedSchemaException
                            || (item instanceof Throwable && pipeline.stopped())) {
                        abort.set(true);
                        break;
                    }
                }
            }
        });
        try (ExecutorService pool = Parallelism.pool("cleanroom-strata-decode", workers - 1)) {
            List<Future<?>> running = new ArrayList<>(workers - 1);
            for (int i = 1; i < workers; i++) {
                running.add(pool.submit(loop));
            }
            loop.run();
            running.forEach(future -> Parallelism.join(future, "The files of '" + vein + "' could not be decoded"));
        }
        return out;
    }

    private boolean onGameThread(BooleanSupplier condition) {
        DECODING.release();
        try {
            return pipeline.onGameThread(scheduler, condition::getAsBoolean).join();
        } finally {
            DECODING.acquireUninterruptibly();
        }
    }

    private <T> Callable<T> bound(Map<Vein<?, ?>, @Nullable Object> reads, Callable<T> task) {
        return () -> ScopedValue.where(PREPARED, reads).where(CHECKING, checking).call(task::call);
    }

    private Result join(Vein<?, ?> vein, Future<Result> future) {
        try {
            return future.get();
        } catch (ExecutionException e) {
            if (e.getCause() instanceof FileSchema.UnsupportedSchemaException unsupported) {
                throw unsupported;
            }
            if (e.getCause() instanceof CancellationException cancelled && pipeline.stopped()) {
                throw cancelled;
            }
            CleanroomLog.strata()
                    .error("Strata category '{}' failed to prepare, so it keeps its previous state", vein.key(),
                            e.getCause());
            return Result.failed(vein, "failed to prepare: " + e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while preparing a Strata reload", e);
        }
    }

    private Map<Vein<?, ?>, @Nullable Object> dependencies(Vein<?, ?> vein, Map<Vein<?, ?>, Result> results) {
        Map<Vein<?, ?>, @Nullable Object> dependencies = new HashMap<>();
        for (Vein<?, ?> dependency : registry.dependencies(vein)) {
            Result result = results.get(dependency);
            Object value = result != null && result.baked() != null ? result.baked() : dependency.applied();
            if (value == null) {
                value = new Missing(dependency);
            } else if (result != null && result.baked() == null) {
                CleanroomLog.strata()
                        .warn("Strata category '{}' prepares against the last applied result of '{}', which failed to "
                                        + "prepare",
                                vein.key(), dependency.key());
            }
            dependencies.put(dependency, value);
        }
        return dependencies;
    }

    record Result(Vein<?, ?> vein,
            @Nullable Object baked,
            int files,
            int malformed,
            int conditioned,
            long millis,
            List<String> problems) {

        static Result failed(Vein<?, ?> vein, String problem) {
            return new Result(vein, null, 0, 0, 0, 0, List.of(problem));
        }

    }

    private static final class Missing {

        private final Vein<?, ?> vein;

        private volatile boolean read;

        Missing(Vein<?, ?> vein) {
            this.vein = vein;
        }

        String message() {
            return "it reads '" + vein.key() + "', which has no valid result";
        }

    }

}
