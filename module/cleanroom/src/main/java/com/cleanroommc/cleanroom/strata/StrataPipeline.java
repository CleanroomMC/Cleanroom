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

import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import org.jspecify.annotations.Nullable;

import net.minecraftforge.fml.relauncher.Side;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * One logical side's reload pipeline.
 */
public final class StrataPipeline {

    static final ScopedValue<Map<Vein<?, ?>, @Nullable Object>> CHECKED = ScopedValue.newInstance();
    private static final Runnable WAKE = () -> { };
    private static final AtomicInteger THREADS = new AtomicInteger();

    private final StrataRegistry registry;
    private final Runnable selecting;
    private final Consumer<Generation> reloaded;
    private final LinkedBlockingQueue<Runnable> gameTasks = new LinkedBlockingQueue<>();
    private final ScopedValue<Boolean> dispatching = ScopedValue.newInstance();
    private final Object gate = new Object();
    private final ObjSet<Vein<?, ?>> rerunVeins = ObjSet.identity();

    private volatile Generation generation = Generation.EMPTY;
    private volatile boolean stopped;
    private boolean inFlight;
    private volatile @Nullable Preparation reloading;
    private volatile Runnable waiting = () -> { };
    private @Nullable CompletableFuture<Generation> rerun;
    private @Nullable Executor rerunScheduler;

    public StrataPipeline(StrataRegistry registry, Consumer<Generation> reloaded) {
        this(registry, () -> { }, reloaded);
    }

    /**
     * @param selecting runs on the game thread right before a reload reads its sources
     */
    StrataPipeline(StrataRegistry registry, Runnable selecting, Consumer<Generation> reloaded) {
        this.registry = registry;
        this.selecting = selecting;
        this.reloaded = reloaded;
    }

    public static boolean preparing() {
        return Preparation.PREPARED.isBound();
    }

    public static boolean checking() {
        return Preparation.CHECKING.orElse(false);
    }

    @SuppressWarnings("unchecked")
    static <R> @Nullable R checked(Vein<?, R> dependency) {
        if (!CHECKED.isBound()) {
            throw new IllegalStateException("checked() is only available inside check()");
        }
        Map<Vein<?, ?>, @Nullable Object> dependencies = CHECKED.get();
        if (!dependencies.containsKey(dependency)) {
            throw new IllegalStateException("'" + dependency.key() + "' is not a dependency of this category");
        }
        return (R) dependencies.get(dependency);
    }

    /**
     * Runs code of mods, and logs what it throws so the reload goes on.
     */
    static void guarded(String failure, Runnable modCode) {
        try {
            modCode.run();
        } catch (VirtualMachineError e) {
            throw e;
        } catch (Throwable t) {
            CleanroomLog.strata().error(failure, t);
        }
    }

    private static <T> void run(String thread, Preparation run, Supplier<T> body, Consumer<@Nullable Throwable> after,
            CompletableFuture<T> done) {
        Thread.ofVirtual().name(thread + THREADS.getAndIncrement()).start(() -> {
            T result = null;
            Throwable failure = null;
            try {
                try (run) {
                    result = body.get();
                } catch (Throwable t) {
                    failure = t;
                }
                after.accept(failure);
            } catch (Throwable t) {
                if (failure == null) {
                    failure = t;
                } else {
                    failure.addSuppressed(t);
                }
            } finally {
                if (failure == null) {
                    done.complete(result);
                } else {
                    done.completeExceptionally(failure);
                }
            }
        });
    }

    public Generation generation() {
        return generation;
    }

    public float progress() {
        Preparation run = reloading;
        return run == null ? -1 : run.progress();
    }

    /**
     * Reloads {@code veins} with everything that depends on them. A reload asked for while another runs follows it.
     *
     * @param scheduler runs tasks on this side's game thread
     */
    public CompletableFuture<Generation> reload(Collection<? extends Vein<?, ?>> veins, Executor scheduler) {
        if (!registry.frozen()) {
            throw new IllegalStateException("Strata cannot reload before setup completes");
        }
        if (veins.isEmpty()) {
            return CompletableFuture.completedFuture(Generation.EMPTY);
        }
        CompletableFuture<Generation> done;
        boolean starts;
        synchronized (gate) {
            if (stopped) {
                return CompletableFuture.failedFuture(new CancellationException("The server stopped"));
            }
            if (inFlight) {
                veins.forEach(rerunVeins::add);
                rerunScheduler = scheduler;
                if (rerun == null) {
                    rerun = new CompletableFuture<>();
                    CleanroomLog.strata().info("A Strata reload is already running, so another is queued after it");
                }
                done = rerun;
                starts = false;
            } else {
                inFlight = true;
                done = new CompletableFuture<>();
                starts = true;
            }
        }
        if (starts) {
            start(List.copyOf(veins), scheduler, done);
        }
        return done;
    }

    public CompletableFuture<Check> check(Set<Basin> basins, Executor scheduler) {
        if (!registry.frozen()) {
            throw new IllegalStateException("Strata cannot check before setup completes");
        }
        CompletableFuture<Check> done = new CompletableFuture<>();
        Preparation run = new Preparation(this, scheduler, true);
        run("cleanroom-strata-check-", run, () -> prepare(run, scheduler, () -> linked(veins(basins)), prepared -> {
                    Obj2ObjMap<Vein<?, ?>, Object> checks = Obj2ObjMap.identity();
                    return new Check(prepared.stream().map(result -> checked(result, checks)).toList(), run.millis());
                }),
                _ -> { }, done);
        return done;
    }

    @SuppressWarnings("unchecked")
    public <R> R prepareNow(Vein<?, R> vein) {
        if (vein.finishes()) {
            throw new IllegalStateException("Strata category '" + vein
                            + "' finishes on the game thread, so it has no startup value");
        }
        Object baked = prepareNow(List.of(vein)).get(vein);
        if (baked == null) {
            throw new IllegalStateException("Strata category '" + vein + "' failed to prepare");
        }
        return (R) baked;
    }

    /**
     * Bakes {@code veins} and their dependencies at once, and keeps the results of those that don't finish.
     */
    public Map<Vein<?, ?>, Object> prepareNow(Collection<? extends Vein<?, ?>> veins) {
        if (!registry.frozen()) {
            throw new IllegalStateException("Strata cannot prepare before setup completes");
        }
        ObjSet<Vein<?, ?>> closure = ObjSet.identity();
        veins.forEach(vein -> StrataRegistry.upstream(vein, registry::dependencies, closure));
        CompletableFuture<Map<Vein<?, ?>, Preparation.Result>> done = new CompletableFuture<>();
        LinkedBlockingQueue<Runnable> localTasks = new LinkedBlockingQueue<>();
        Preparation run = new Preparation(this, localTasks::add, false);
        run.select(closure);
        run("cleanroom-strata-initial-", run, run::prepare, _ -> { }, done);
        pump(done, localTasks);
        Obj2ObjOrderedMap<Vein<?, ?>, Object> baked = Obj2ObjMap.linked();
        done.join().forEach((member, result) -> {
            if (result.baked() != null) {
                baked.put(member, result.baked());
                if (!member.finishes()) {
                    member.startup(result.baked());
                }
            }
        });
        return baked.asMap();
    }

    /**
     * Runs {@code hook} over and over while the game thread waits for a reload.
     */
    public void whileWaiting(Runnable hook) {
        this.waiting = hook;
    }

    /**
     * Waits on the game thread for {@code done}, and runs what the reload asks of that thread meanwhile. Inside a
     * reload callback it returns at once, because the queued reload can't start before the callback ends.
     */
    public void await(CompletableFuture<?> done) {
        if (dispatching.isBound() && !done.isDone()) {
            CleanroomLog.strata()
                    .warn("A Strata reload was submitted from inside a reload callback, so it is queued without "
                                    + "waiting");
            return;
        }
        pump(done);
    }

    /**
     * For work outside a reload, such as testing one file.
     *
     * @param scheduler runs what a condition asks of the game thread
     */
    public Preparation preparation(Executor scheduler) {
        return new Preparation(this, scheduler, false);
    }

    public void stop() {
        CompletableFuture<Generation> cancelled;
        synchronized (gate) {
            stopped = true;
            inFlight = false;
            cancelled = rerun;
            rerun = null;
            rerunVeins.clear();
            rerunScheduler = null;
        }
        if (cancelled != null) {
            cancelled.completeExceptionally(new CancellationException("The server stopped"));
        }
        Runnable task;
        while ((task = gameTasks.poll()) != null) {
            task.run();
        }
        registry.veins()
                .stream()
                .filter(vein -> vein.basin().side().isServer())
                .forEach(vein -> vein.reset(Side.SERVER));
    }

    StrataRegistry registry() {
        return registry;
    }

    boolean stopped() {
        return stopped;
    }

    <T> CompletableFuture<T> onGameThread(Executor scheduler, Supplier<T> action) {
        CompletableFuture<T> result = new CompletableFuture<>();
        Runnable task = () -> {
            if (stopped) {
                result.completeExceptionally(new CancellationException("The server stopped"));
                return;
            }
            try {
                result.complete(ScopedValue.where(dispatching, true).call(action::get));
            } catch (Throwable t) {
                result.completeExceptionally(t);
            }
        };
        synchronized (gate) {
            if (stopped) {
                result.completeExceptionally(new CancellationException("The server stopped"));
                return result;
            }
            gameTasks.add(task);
        }
        try {
            scheduler.execute(() -> {
                if (gameTasks.remove(task)) {
                    task.run();
                }
            });
        } catch (RuntimeException e) {
            if (gameTasks.remove(task)) {
                result.completeExceptionally(e);
            }
        }
        return result;
    }

    private void pump(CompletableFuture<?> done) {
        pump(done, gameTasks);
    }

    private void pump(CompletableFuture<?> done, LinkedBlockingQueue<Runnable> queue) {
        if (!done.isDone()) {
            done.whenComplete((_, _) -> queue.offer(WAKE));
        }
        try {
            while (!done.isDone()) {
                Runnable task = queue.poll(10, TimeUnit.MILLISECONDS);
                if (task != null) {
                    task.run();
                }
                waiting.run();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for a Strata reload", e);
        }
    }

    private List<Vein<?, ?>> veins(Set<Basin> basins) {
        return registry.veins().stream().filter(vein -> basins.contains(vein.basin())).toList();
    }

    /**
     * @return {@code veins}, what depends on them, and the dependencies that have no result yet
     */
    private ObjSet<Vein<?, ?>> linked(Collection<? extends Vein<?, ?>> veins) {
        ObjSet<Vein<?, ?>> selected = ObjSet.identity();
        veins.forEach(vein -> linked(vein, selected));
        return selected;
    }

    private void linked(Vein<?, ?> vein, ObjSet<Vein<?, ?>> into) {
        if (!into.add(vein)) {
            return;
        }
        registry.dependents(vein).forEach(dependent -> linked(dependent, into));
        for (Vein<?, ?> dependency : registry.dependencies(vein)) {
            if (dependency.applied() == null) {
                linked(dependency, into);
            }
        }
    }

    private CategoryCheck checked(Preparation.Result result, Obj2ObjMap<Vein<?, ?>, Object> checks) {
        Vein<?, ?> vein = result.vein();
        List<String> problems = new ArrayList<>(result.problems());
        if (result.baked() != null) {
            Map<Vein<?, ?>, @Nullable Object> dependencies = new HashMap<>();
            registry.dependencies(vein).forEach(dependency -> {
                Object checked = checks.get(dependency);
                dependencies.put(dependency, checked != null ? checked : dependency.applied());
            });
            try {
                Object checked = ScopedValue.where(CHECKED, dependencies)
                        .call(() -> vein.check(result.baked(), problems));
                if (checked != null) {
                    checks.put(vein, checked);
                }
            } catch (RuntimeException | Error e) {
                problems.add("its check threw: " + e);
            }
        }
        return new CategoryCheck(vein, result.baked() != null, vein.checksFinish(), result.files(), problems);
    }

    /**
     * Prepares beside the game thread what {@code selected} picks on it, then calls {@code finish} on it.
     */
    private <T> T prepare(Preparation run, Executor scheduler, Supplier<ObjSet<Vein<?, ?>>> selected,
            Function<Collection<Preparation.Result>, T> finish) {
        onGameThread(scheduler, () -> {
            run.select(selected.get());
            return null;
        }).join();
        Map<Vein<?, ?>, Preparation.Result> prepared = run.prepare();
        return onGameThread(scheduler, () -> finish.apply(prepared.values())).join();
    }

    private void start(List<Vein<?, ?>> veins, Executor scheduler, CompletableFuture<Generation> done) {
        Preparation run = new Preparation(this, scheduler, false);
        reloading = run;
        run("cleanroom-strata-reload-", run, () -> prepare(run, scheduler,
                        () -> {
                            selecting.run();
                            return linked(veins);
                        },
                        prepared -> apply(prepared, run)),
                failure -> {
                    if (failure != null && !(failure instanceof CancellationException)) {
                        CleanroomLog.strata().error("Strata reload failed", failure);
                    }
                    reloading = null;
                    release();
                },
                done);
    }

    private void release() {
        List<Vein<?, ?>> veins;
        Executor scheduler;
        CompletableFuture<Generation> next;
        synchronized (gate) {
            if (stopped) {
                return;
            }
            if (rerun == null) {
                inFlight = false;
                return;
            }
            next = rerun;
            veins = List.copyOf(rerunVeins.asSet());
            scheduler = rerunScheduler;
            rerun = null;
            rerunVeins.clear();
            rerunScheduler = null;
        }
        start(veins, scheduler, next);
    }

    private Generation apply(Collection<Preparation.Result> results, Preparation run) {
        ObjSet<Vein<?, ?>> applied = ObjSet.create();
        ObjSet<Vein<?, ?>> failed = ObjSet.create();
        ObjSet<Vein<?, ?>> unpublished = ObjSet.create();
        ObjSet<Basin> basins = ObjSet.identity();
        int malformed = 0;
        for (Preparation.Result result : results) {
            basins.add(result.vein().basin());
            String key = result.vein().key();
            malformed += result.malformed();
            if (result.baked() == null) {
                failed.add(result.vein());
                continue;
            }
            Vein<?, ?> stale = registry.dependencies(result.vein())
                    .stream()
                    .filter(unpublished::contains)
                    .findFirst()
                    .orElse(null);
            if (stale != null) {
                CleanroomLog.strata()
                        .error("Strata category '{}' keeps its previous state, because it baked against '{}', which "
                                        + "failed to apply",
                                key, stale.key());
                failed.add(result.vein());
                unpublished.add(result.vein());
                continue;
            }
            try {
                install(result.vein(), result.baked());
                applied.add(result.vein());
                CleanroomLog.strata()
                        .info("[{}] {} file(s) prepared in {} ms, {} malformed, {} conditioned out", key,
                                result.files(), result.millis(), result.malformed(), result.conditioned());
            } catch (Throwable t) {
                CleanroomLog.strata()
                        .error("Strata category '{}' failed to install, so it keeps its previous state", key, t);
                failed.add(result.vein());
                unpublished.add(result.vein());
            }
        }
        long millis = run.millis();
        Generation published = new Generation(Set.copyOf(basins.asSet()), Set.copyOf(applied.asSet()),
                Set.copyOf(failed.asSet()), malformed, millis);
        generation = published;
        CleanroomLog.strata()
                .info("Strata reload applied {} categories in {} ms, {} kept their previous state, {} malformed "
                                + "file(s) skipped",
                        applied.size(), millis, failed.size(), malformed);
        guarded("A Strata reload listener failed after categories "
                        + published.applied().stream().map(Vein::key).toList() + " applied",
                () -> reloaded.accept(published));
        return published;
    }

    private <R> void install(Vein<?, R> vein, Object prepared) {
        R result = vein.finish(prepared);
        if (result == null) {
            throw new IllegalStateException("Strata category '" + vein + "' finished with a null result");
        }
        vein.apply(vein.basin().side(), result);
    }

    public record Generation(Set<Basin> basins,
            Set<Vein<?, ?>> applied,
            Set<Vein<?, ?>> failed,
            int malformed,
            long millis) {

        public static final Generation EMPTY = new Generation(Set.of(), Set.of(), Set.of(), 0, 0);

        public boolean applied(Vein<?, ?> vein) {
            return applied.contains(vein);
        }

        public boolean attempted(Vein<?, ?> vein) {
            return applied.contains(vein) || failed.contains(vein);
        }

    }

    public record Check(List<CategoryCheck> categories, long millis) { }

    public record CategoryCheck(Vein<?, ?> vein,
            boolean baked,
            boolean finishChecked,
            int files,
            List<String> problems) { }

}
