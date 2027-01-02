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

import com.cleanroommc.cleanroom.boot.bedrock.SourceIndex;
import com.cleanroommc.cleanroom.boot.bedrock.SourceScan;
import com.cleanroommc.cleanroom.boot.transform.ByteTransformer;
import com.cleanroommc.cleanroom.boot.transform.ClassTarget;
import com.cleanroommc.cleanroom.boot.transform.ClassTransformer;
import com.cleanroommc.cleanroom.boot.transform.ExcludeFromTransformation;
import com.cleanroommc.cleanroom.boot.transform.PoolFilter;
import com.cleanroommc.cleanroom.boot.transform.TransformPlan;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan;
import com.cleanroommc.cleanroom.boot.transform.internal.PlanRecorder;
import com.cleanroommc.cleanroom.boot.transform.internal.TransformEngine;
import com.cleanroommc.cleanroom.boot.transform.internal.TransformHistory;
import com.cleanroommc.cleanroom.boot.transform.internal.TransformHistory.AppliedStep;
import com.cleanroommc.cleanroom.boot.transform.internal.TransformHistory.ReplayReport;
import com.cleanroommc.cleanroom.boot.transform.internal.TransformHistory.ReplayStep;
import com.cleanroommc.cleanroom.boot.transform.internal.TransformHistory.StepKind;
import com.cleanroommc.cleanroom.boot.util.RawClassReader;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.Keyed;
import com.cleanroommc.cleanroom.util.RelativelyOrdered;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.queue.objs.ObjSequence;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import org.jspecify.annotations.Nullable;

import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.service.clean.ICleanMixinTransformer;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.constant.ConstantDescs;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.management.JMException;
import javax.management.ObjectName;

/**
 * The game loader's transformers and the rules for running them.
 * Classes transform on the threads that load them, in parallel. Threads loading the same class share the pipeline
 * output while defining it.
 */
final class Transforms {

    static final String SIDE_TRANSFORMER = "net.minecraftforge.fml.common.asm.transformers.SideTransformer";

    /**
     * The classes each thread is transforming, innermost last.
     */
    private static final ThreadLocal<ObjSequence<Frame>> STACK = ThreadLocal.withInitial(ObjSequence::create);
    /**
     * The classes each thread is choosing the steps of, which asks Mixin and so can load classes.
     */
    private static final ThreadLocal<List<String>> CHOOSING = ThreadLocal.withInitial(ArrayList::new);
    private static final String EXCLUDED = ExcludeFromTransformation.class.descriptorString();
    private static final String PACKAGE_INFO = "package-info";
    private static final String MOD_API = "com/cleanroommc/cleanroom/mod/";
    private static final long DEADLOCK_CHECK_MILLIS = 20;
    private static final long INITIALIZER_CHECK_MILLIS = 100;
    private static final long MAX_INITIALIZER_CHECK_MILLIS = 500;
    private static final long GIVE_UP_MILLIS = 10_000;
    private static final String INITIALIZER_WAIT = "waiting on the Class initialization monitor for ";
    private static final boolean SERIAL_LEGACY = Boolean.parseBoolean(System.getProperty(
            "cleanroom.loader.serialLegacy", "true"));

    private final GameLoader loader;
    private final ClassFile classFile;
    private final TransformEngine engine;
    private final SourceIndex index;
    private final Debug debug;
    private final @Nullable ClassCache cache = ClassCache.open();
    private final @Nullable LoadAhead ahead;
    private final ThreadMXBean threads = ManagementFactory.getThreadMXBean();
    private final Obj2ObjMap<String, Flight> flights = Obj2ObjMap.concurrent();
    private final OwnedLock serial = new OwnedLock();
    private final OwnedLock mixinLock = new OwnedLock();
    /**
     * Threads waiting on a flight or the serial lock, which go on by themselves when the holder waits on them
     */
    private final ObjSet<Thread> yielding = ObjSet.concurrentIdentity();
    private final ObjSet<String> warned = ObjSet.concurrent();
    /**
     * What {@link TransformHistory} keeps of each step, made for the first class the step is recorded for
     */
    private final Obj2ObjMap<Step, AppliedStep> applied = Obj2ObjMap.concurrentIdentity();
    private final List<Exclusion> exclusions = new CopyOnWriteArrayList<>();
    private final ObjSet<String> excludedClasses = ObjSet.create();

    /**
     * Odd while {@link #inMixin(Runnable)} runs, and written only under the Mixin lock
     */
    private volatile int queuing;
    private volatile PrefixSet excludedPrefixes = PrefixSet.EMPTY;
    private volatile List<ClassStep> classSteps = List.of();
    private volatile ClassDispatch classDispatch = ClassDispatch.EMPTY;

    private final AtomicReferenceArray<Schedule> schedules = new AtomicReferenceArray<>(128);

    private volatile Chain chain = new Chain(List.of());
    private volatile int mixinQueues;
    private volatile int beforePasses = -1;
    private volatile Queue<ClassTarget> defined = new ConcurrentLinkedQueue<>();
    private long sequence;

    Transforms(GameLoader loader, ClassFile classFile, SourceIndex index, Path gameDir) {
        this.loader = loader;
        this.classFile = classFile;
        this.engine = new TransformEngine(classFile, loader::commonSuperClass);
        this.index = index;
        this.debug = new Debug(gameDir, classFile);
        this.ahead = LoadAhead.open(loader);
        TransformHistory.configure(gameDir, this::replayClass);
        for (SourceScan scan : index.sources()) {
            for (String name : scan.code().annotated(EXCLUDED)) {
                if (name.endsWith('/' + PACKAGE_INFO)) {
                    exclusions.add(new Exclusion(name.substring(0, name.length() - PACKAGE_INFO.length())
                                    .replace('/', '.'),
                            name.replace('/', '.'), true));
                } else {
                    excludedClasses.add(name.replace('/', '.'));
                }
            }
        }
        excludedPrefixes = PrefixSet.of(exclusions());
    }

    /**
     * The class whose initializer a thread waits for. Only the JVM's thread dump tells, {@link ThreadInfo} shows such a
     * thread as running.
     *
     * @return null when it waits for none, or for a virtual thread, which the dump leaves out
     */
    static @Nullable String awaitedInitializer(String dump, long threadId) {
        int start = dump.indexOf("\" #" + threadId + " ");
        if (start < 0) {
            return null;
        }
        int at = dump.indexOf(INITIALIZER_WAIT, start);
        int end = dump.indexOf("\n\n", start);
        if (at < 0 || end >= 0 && at > end) {
            return null;
        }
        int eol = dump.indexOf('\n', at);
        return dump.substring(at + INITIALIZER_WAIT.length(), eol < 0 ? dump.length() : eol).strip();
    }

    static byte @Nullable [] mixinInput(String internal) {
        for (Frame frame : STACK.get()) {
            if (frame.mixinInput() != null && frame.className().equals(internal)) {
                return frame.mixinInput();
            }
        }
        return null;
    }

    static boolean beforeRename() {
        ObjSequence<Frame> stack = STACK.get();
        return !stack.isEmpty() && stack.last().beforeRename();
    }

    /**
     * {@code internal} with dots, without a new string for the class the running step is about.
     */
    static String binaryName(String internal) {
        ObjSequence<Frame> stack = STACK.get();
        if (!stack.isEmpty()) {
            Target target = stack.last().target();
            if (target.name() == internal) {
                return target.binaryName();
            }
        }
        return internal.replace('/', '.');
    }

    private static ClassFormatError failed(Step step, ClassTarget target, Throwable cause) {
        AppliedStep info = describeStep(step);
        ReplayStep culprit = new ReplayStep(info.id(), info.kind(), info.ownerClass(), false, null, List.of(), cause);
        TransformHistory.recordFailure(target.name(), new ReplayReport(target.name(), List.of(culprit), culprit));
        return failed(step.id(), target, cause);
    }

    private static ClassFormatError failed(String step, ClassTarget target, Throwable cause) {
        ClassFormatError error = new ClassFormatError("Transformer '" + step + "' failed on " + target.name()
                                .replace('/', '.')
                        + ": " + cause);
        error.initCause(cause);
        return error;
    }

    private static AppliedStep describeStep(Step step) {
        if (step instanceof ClassStep cls) {
            ClassTransformer tx = cls.transformer();
            TransformPlan plan = tx.plan();
            String detail = plan != null ? plan.unwrap().describe() : null;
            return new AppliedStep(cls.id(), StepKind.CLASS_TRANSFORMER, tx.getClass().getName(), detail);
        }
        ByteStep bytes = (ByteStep) step;
        if (bytes.transformer() instanceof MixinStep) {
            return new AppliedStep(bytes.id(), StepKind.MIXIN, "org.spongepowered.asm.mixin", null);
        }
        if (bytes.transformer() instanceof GameLoader.Legacy legacy) {
            return new AppliedStep(bytes.id(), StepKind.LEGACY_TRANSFORMER, legacy.transformer().getClass().getName(),
                    null);
        }
        return new AppliedStep(bytes.id(), StepKind.BYTE_TRANSFORMER, bytes.transformer().getClass().getName(), null);
    }

    private static String stack(Thread thread) {
        return Arrays.stream(thread.getStackTrace())
                .map(element -> "\tat " + element)
                .collect(Collectors.joining("\n"));
    }

    private static boolean matches(ClassStep step, ClassTarget target) {
        try {
            return step.transformer().handles(target);
        } catch (RuntimeException | LinkageError e) {
            throw failed(step.id(), target, e);
        }
    }

    private static boolean hasLegacy(List<Run> runs) {
        for (Run run : runs) {
            for (Step step : run.steps) {
                if (step instanceof ByteStep bytes && bytes.transformer instanceof GameLoader.Legacy) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Never 0, which stands for not taken.
     */
    private static long hash(byte[] bytes) {
        ClassCache.Stamp stamp = ClassCache.stamp(bytes);
        return (long) stamp.crc32c() << 32 | stamp.crc32() & 0xFFFFFFFFL | 1;
    }

    /**
     * @throws IllegalStateException once registration closed, on a duplicate id, or on a cycle, naming every id left
     *                               unsorted
     */
    synchronized void register(ClassTransformer transformer) {
        Queue<ClassTarget> loaded = defined;
        if (loaded == null) {
            throw new IllegalStateException("ClassTransformer '" + transformer.id()
                            + "' registered after registration closed");
        }
        ClassStep added = new ClassStep(transformer, transformer.stage(), transformer.signature());
        List<ClassStep> sorted = RelativelyOrdered.sort(Stream.concat(classSteps.stream(), Stream.of(added)).toList(),
                "ClassTransformers");
        Obj2ObjMap<String, ClassTransformer.Stage> stages = Obj2ObjMap.create(sorted.size());
        ObjSet<String> allTargetNames = ObjSet.create();
        for (ClassStep step : sorted) {
            stages.put(step.id(), step.stage());
            Set<String> targets = step.transformer().targets();
            if (targets != null) {
                allTargetNames.asSet().addAll(targets);
            }
        }
        for (ClassStep step : sorted) {
            var stage = step.stage();
            Stream<String> before = step.before()
                    .stream()
                    .filter(id -> stage.compareTo(stages.getOrDefault(id, stage)) > 0);
            Stream<String> after = step.after()
                    .stream()
                    .filter(id -> stage.compareTo(stages.getOrDefault(id, stage)) < 0);
            Stream.concat(before, after).findFirst().ifPresent(id -> {
                throw new IllegalStateException("ClassTransformer '" + step.id()
                                + "' has an ordering constraint against '" + id
                                + "' that conflicts with the Mixin stage order");
            });
        }
        sorted.sort(Comparator.comparing(ClassStep::stage));
        // Prebuild ordered per-target candidate arrays (exact + wildcard already merged in sorted order)
        Obj2ObjMap<String, List<ClassStep>> builders = Obj2ObjMap.create(allTargetNames.size());
        List<ClassStep> wildcardList = new ArrayList<>();
        for (ClassStep step : sorted) {
            Set<String> targets = step.transformer().targets();
            if (targets == null) {
                wildcardList.add(step);
                for (String name : allTargetNames) {
                    builders.computeIfAbsent(name, _ -> new ArrayList<>(2)).add(step);
                }
            } else {
                for (String name : targets) {
                    builders.computeIfAbsent(name, _ -> new ArrayList<>(2)).add(step);
                }
            }
        }
        Obj2ObjMap<String, ClassStep[]> frozenTargets = Obj2ObjMap.create(builders.size());
        builders.forEach((name, list) -> frozenTargets.put(name, list.toArray(ClassStep[]::new)));
        classSteps = List.copyOf(sorted);
        classDispatch = new ClassDispatch(Map.copyOf(frozenTargets.asMap()), wildcardList.toArray(ClassStep[]::new));
        epochChanged();
        Set<String> addedTargets = transformer.targets();
        List<String> missed = loaded.stream()
                .filter(target -> (addedTargets == null || addedTargets.contains(target.name()))
                        && transformer.handles(target))
                .map(ClassTarget::name)
                .toList();
        if (!missed.isEmpty()) {
            CleanroomLog.boot()
                    .warn("ClassTransformer '{}' registered after these classes it handles loaded: {}",
                            transformer.id(), missed);
        }
    }

    /**
     * @throws IllegalStateException on a duplicate id
     */
    synchronized void register(ByteTransformer transformer, ByteTransformer.Band band, int number) {
        add(new ByteStep(transformer, band, number, sequence++, transformer.signature()));
    }

    /**
     * The rename sorts before every other step at its number.
     *
     * @throws IllegalStateException on a duplicate id
     */
    synchronized void registerRename(ByteTransformer rename) {
        add(new ByteStep(rename, ByteTransformer.Band.BEFORE_MIXIN, GameLoader.RENAME_ORDER, -1, rename.signature()));
    }

    /**
     * Stops recording defined classes, which only late registrations are checked against, and reports timings so far.
     */
    void closeRegistration() {
        defined = null;
        debug.reportTimings();
    }

    /**
     * @param owner  the class that added it
     * @param locked whether it stays, because Cleanroom or a coremod's own classes need it
     */
    synchronized void exclude(String prefix, String owner, boolean locked) {
        exclusions.add(new Exclusion(prefix, owner, locked));
        excludedPrefixes = PrefixSet.of(exclusions());
    }

    /**
     * @return the owners of the exclusions removed, or null when a locked one keeps the prefix
     */
    synchronized List<String> unexclude(String prefix) {
        List<String> owners = new ArrayList<>();
        for (Exclusion exclusion : exclusions) {
            if (exclusion.prefix.equals(prefix)) {
                if (exclusion.locked) {
                    return null;
                }
                owners.add(exclusion.owner);
            }
        }
        exclusions.removeIf(exclusion -> exclusion.prefix.equals(prefix));
        excludedPrefixes = PrefixSet.of(exclusions());
        return owners;
    }

    List<String> exclusions() {
        return exclusions.stream().map(Exclusion::prefix).distinct().toList();
    }

    /**
     * @param className a binary name, such as {@code net.minecraft.item.Item}
     */
    boolean isExcluded(String className) {
        if (excludedPrefixes.test(className)) {
            return true;
        }
        for (String name = className;;) {
            if (excludedClasses.contains(name)) {
                return true;
            }
            int nested = name.lastIndexOf('$');
            if (nested < 0) {
                return false;
            }
            name = name.substring(0, nested);
        }
    }

    /**
     * Reads and transforms the class, or waits for the thread already transforming it, then defines it.
     *
     * @throws ClassCircularityError when this thread is already transforming {@code internal}
     */
    Class<?> define(String name, String internal, String stored, SourceScan scan) throws ClassNotFoundException {
        enter(internal);
        List<String> choosing = CHOOSING.get();
        if (choosing.contains(internal)) {
            CleanroomLog.boot()
                    .warn("{} loaded while its transformers were being chosen, so any mixins into it are missing:\n{}",
                            name, stack(Thread.currentThread()));
        }
        byte[] bytes;
        try {
            bytes = loader.bytes(scan, stored);
        } catch (IOException e) {
            throw new ClassNotFoundException("Could not read " + internal + " from " + scan.source(), e);
        }
        byte[] original = bytes;
        Target target = target(internal, name, scan, false);
        Flight flight = null;
        try {
            List<Run> steps;
            choosing.add(internal);
            try {
                steps = steps(target);
            } finally {
                choosing.removeLast();
            }
            // A legacy transformer can change the array it is given, which the shape comparison would read
            long before = hasLegacy(steps) ? hash(original) : 0;
            while (!steps.isEmpty()) {
                Class<?> loaded = loader.loaded(name);
                if (loaded != null) {
                    return loaded;
                }
                flight = flights.compute(internal, (_, f) -> f == null ? new Flight() : f.join());
                Flight owned = flight;
                if (owned.running.isHeldByCurrentThread()) {
                    // The last thread defines before it drops its flight, so a class defined meanwhile shows now
                    loaded = loader.loaded(name);
                    byte[] out = null;
                    try {
                        out = loaded == null ? runSteps(target.in(flight), steps, bytes) : null;
                    } finally {
                        if (out == null) {
                            flights.asMap().remove(internal, owned);
                            flight = null;
                        }
                        owned.finish(out);
                    }
                    if (loaded != null) {
                        return loaded;
                    }
                    bytes = out;
                    break;
                }
                byte[] handed = await(flight, target, steps, bytes);
                if (handed != null) {
                    bytes = handed;
                    break;
                }
                // Its thread failed or found the class defined, so look again
                leave(internal, flight);
                flight = null;
            }
            Class<?> defined;
            try {
                defined = loader.define(name, stored, bytes, scan);
            } catch (LinkageError e) {
                // Another thread defined it first
                defined = loader.loaded(name);
                if (defined == null) {
                    ReplayReport report = replayClass(internal);
                    if (report != null && report.culprit() != null) {
                        TransformHistory.recordFailure(internal, report);
                        CleanroomLog.boot().error("{} while defining {}", report.summary(), name);
                        e.addSuppressed(new IllegalStateException(report.summary()));
                    }
                    throw e;
                }
                return defined;
            }
            if (!steps.isEmpty() && (bytes != original || !Arrays.equals(bytes, original))) {
                List<AppliedStep> recorded = new ArrayList<>();
                for (Run run : steps) {
                    for (Step step : run.steps) {
                        recorded.add(applied(step));
                    }
                }
                TransformHistory.record(internal, scan == null ? null : scan.source().toString(), recorded);
            }
            debug.defined(target, bytes);
            if (ahead != null) {
                ahead.defined(internal, epoch());
            }
            loader.recordShape(internal, stored, scan, before != 0 && hash(original) != before ? null : original, bytes,
                    false);
            Queue<ClassTarget> recording = this.defined;
            if (recording != null) {
                recording.add(target);
            }
            return defined;
        } catch (ClassFormatError e) {
            // LaunchClassLoader failed loads with ClassNotFoundException, which Forge and mods catch as an Exception
            throw new ClassNotFoundException(e.getMessage(), e);
        } finally {
            if (flight != null) {
                leave(internal, flight);
            }
        }
    }

    /**
     * Mixin reads and {@code runTransformers} define nothing, so they need no hand-off.
     *
     * A Mixin read of a class this thread is running Mixin's step on gets the bytes that step started from, because
     * Mixin asks for a target's metadata while it transforms it.
     *
     * @throws ClassCircularityError when this thread is already transforming {@code internal} in any other step
     */
    byte[] transform(String internal, String stored, SourceScan scan, boolean mixinRead, byte[] bytes) {
        if (mixinRead) {
            byte[] input = mixinInput(internal);
            if (input != null) {
                return input.clone();
            }
        }
        enter(internal);
        Target target = target(internal, internal.replace('/', '.'), scan, mixinRead);
        byte[] original = bytes;
        List<Run> steps = steps(target);
        long before = mixinRead && hasLegacy(steps) ? hash(original) : 0;
        bytes = runSteps(target, steps, bytes);
        if (mixinRead) {
            loader.recordShape(internal, stored, scan, before != 0 && hash(original) != before ? null : original, bytes,
                    true);
        }
        return bytes;
    }

    /**
     * Writes the class cache behind when it changed. The first call also ends the load trace.
     *
     * @param flush whether to wait for the write
     */
    void persist(boolean flush) {
        if (ahead != null) {
            ahead.finish(flush);
        }
        if (cache != null) {
            cache.write(flush);
        }
    }

    synchronized void pass(int pass) {
        if (beforePasses < 0) {
            beforePasses = registered();
        }
        if (ahead != null) {
            ahead.pass(pass, epoch());
        }
    }

    /**
     * Whether the class cache is probing, so every legacy transformer runs as pure.
     */
    boolean probing() {
        return cache != null && cache.probe;
    }

    /**
     * Runs legacy transformers without a concurrency verdict under a shared lock, because they may keep state between
     * classes. There is one lock for all of them, since a transformer that loads a class can reach any other.
     * <p>
     * A waiting thread may bypass the lock if the owner needs its Mixin lock, a monitor it holds, or a class it is
     * initializing. The wait also ends after {@value #GIVE_UP_MILLIS} ms, because the waits of a virtual thread can't
     * be inspected.
     */
    byte[] serial(Supplier<byte[]> transform) {
        if (!SERIAL_LEGACY || serial.isHeldByCurrentThread()) {
            return transform.get();
        }
        boolean held = acquireSerial();
        try {
            return transform.get();
        } finally {
            if (held) {
                serial.unlock();
            }
        }
    }

    /**
     * Gives a thread the output another thread got from a legacy transformer, when both transform the class for the
     * same definition. Thaumic Additions' transformer collects methods from a class it sees, so it must see it once.
     */
    byte[] once(ByteTransformer transformer, Supplier<byte[]> transform) {
        Flight flight = STACK.get().last().target().flight();
        if (flight == null) {
            return transform.get();
        }
        byte[] done = flight.output(transformer);
        if (done != null) {
            return done.clone();
        }
        byte[] out = transform.get();
        if (out != null) {
            flight.output(transformer, out);
        }
        return out;
    }

    /**
     * Runs a call into Mixin, one thread at a time. Mixin has its own monitor for this, but waiting for a monitor can't
     * be interrupted.
     * <p>
     * If the Mixin thread needs a class the caller is linking or initializing, the caller can return {@code without} to
     * avoid a deadlock.
     *
     * @param name    the class the call is about
     * @param without the result when the call is skipped
     */
    <T> T inMixin(String name, Supplier<T> call, T without) {
        if (!acquireMixin(name)) {
            return without;
        }
        try {
            return call.get();
        } finally {
            mixinLock.unlock();
        }
    }

    /**
     * Keeps every other thread out of Mixin while {@code action} runs. Calls never nest.
     */
    void inMixin(Runnable action) {
        mixinLock.lock();
        try {
            queuing++;
            action.run();
        } finally {
            queuing++;
            mixinLock.unlock();
        }
    }

    synchronized void mixinsQueued() {
        mixinQueues++;
        epochChanged();
    }

    void loadedTooEarly(String internal) {
        if (ahead != null) {
            ahead.loadedTooEarly(internal);
        }
    }

    /**
     * Counts the steps registered and the times mixins were queued since the first pass. A config option can add a step
     * before that pass, which must not move the epochs the last launch recorded.
     *
     * @return -1 before the first pass
     */
    int epoch() {
        int before = beforePasses;
        return before < 0 ? -1 : registered() - before;
    }

    private void leave(String internal, Flight flight) {
        flights.computeIfPresent(internal, (_, f) -> f == flight ? f.leave() : f);
    }

    /**
     * Waits for the thread running a class's byte steps. When that thread waits on this one, through other flights,
     * any lock or a class initializer, this thread runs the steps itself instead. A virtual thread's waits don't show, so
     * this thread also runs them after {@value #GIVE_UP_MILLIS} ms.
     *
     * @return null when the running thread failed or found the class defined
     */
    private byte[] await(Flight flight, Target target, List<Run> steps, byte[] bytes) {
        long started = System.nanoTime();
        long[] warned = { started };
        InitializerCheck initializers = new InitializerCheck();
        boolean finished;
        yielding.add(Thread.currentThread());
        try {
            finished = acquire(flight.running, owner -> {
                if (owner != null && (waitsOnMe(owner, false) || initializers.awaitedBy(owner))) {
                    CleanroomLog.boot()
                            .debug("{} transforms {} itself, because {} waits on it", Thread.currentThread().getName(),
                                    target.name().replace('/', '.'), owner.getName());
                    return true;
                }
                long now = System.nanoTime();
                if (debug.lockWarn > 0 && now - warned[0] > TimeUnit.MILLISECONDS.toNanos(debug.lockWarn)) {
                    warned[0] = now;
                    CleanroomLog.boot()
                            .warn("{} has waited {} ms for {} to transform {} at:\n{}\n{} is at:\n{}",
                                    Thread.currentThread().getName(), TimeUnit.NANOSECONDS.toMillis(now - started),
                                    owner, target.name().replace('/', '.'), stack(Thread.currentThread()), owner,
                                    owner == null ? "" : stack(owner));
                }
                if (now - started > TimeUnit.MILLISECONDS.toNanos(GIVE_UP_MILLIS)) {
                    CleanroomLog.boot()
                            .warn("{} transforms {} itself, because {} hasn't in {} ms",
                                    Thread.currentThread().getName(), target.name().replace('/', '.'), owner,
                                    GIVE_UP_MILLIS);
                    return true;
                }
                return false;
            });
        } finally {
            yielding.remove(Thread.currentThread());
        }
        if (finished) {
            flight.running.unlock();
            return flight.bytes;
        }

        // An interrupted thread closes the file channels the steps read
        boolean interrupted = Thread.interrupted();
        try {
            return runSteps(target.in(flight), steps, bytes);
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private boolean acquireSerial() {
        if (serial.tryLock()) {
            return true;
        }
        long started = System.nanoTime();
        InitializerCheck initializers = new InitializerCheck();
        Predicate<@Nullable Thread> giveUp = owner -> {
            // The holder may have let go of the lock before it blocked, so the owner is read again
            if (owner != null
                    && (blockedOnMe(owner)
                            || mixinLock.isHeldByCurrentThread() && mixinLock.hasQueuedThread(owner)
                            || initializers.awaitedBy(owner))
                    && serial.owner() == owner) {
                CleanroomLog.boot()
                        .debug("{} runs a legacy transformer alongside {}, which waits on a lock or class it holds",
                                Thread.currentThread().getName(), owner.getName());
                return true;
            }
            if (System.nanoTime() - started > TimeUnit.MILLISECONDS.toNanos(GIVE_UP_MILLIS)) {
                CleanroomLog.boot()
                        .warn("{} runs a legacy transformer alongside {}, which has held the serial lock for "
                                        + "{} ms at:\n{}",
                                Thread.currentThread().getName(), owner, GIVE_UP_MILLIS,
                                owner == null ? "" : stack(owner));
                return true;
            }
            return false;
        };
        yielding.add(Thread.currentThread());
        try {
            return !giveUp.test(serial.owner()) && acquire(serial, giveUp);
        } finally {
            yielding.remove(Thread.currentThread());
        }
    }

    /**
     * Takes the Mixin lock. Stops waiting if the Mixin owner depends on the caller. The lock-chain check ignores chains
     * containing a thread in {@code yielding}.
     *
     * @return false when the caller has to continue without Mixin
     */
    private boolean acquireMixin(String name) {
        if (mixinLock.tryLock()) {
            return true;
        }
        InitializerCheck initializers = new InitializerCheck();
        return acquire(mixinLock, owner -> {
            // A holder that is linking or initializing a class doesn't show up in the lock chain
            if (owner == null
                    || !(waitsOnMe(owner, true) || blockedOnMe(owner) || initializers.awaitedBy(owner))
                    || mixinLock.owner() != owner) {
                return false;
            }
            CleanroomLog.boot()
                    .warn("{} loads {} without asking Mixin, so any mixins into it are missing. {} is in Mixin and "
                                    + "waits for {}, at:\n{}",
                            Thread.currentThread().getName(), name.replace('/', '.'), owner.getName(),
                            Thread.currentThread().getName(), stack(owner));
            return true;
        });
    }

    /**
     * Waits for the lock through interrupts, and asks {@code giveUp} about its owner every
     * {@value #DEADLOCK_CHECK_MILLIS} ms.
     *
     * @return false when {@code giveUp} ended the wait
     */
    private static boolean acquire(OwnedLock lock, Predicate<@Nullable Thread> giveUp) {
        boolean interrupted = false;
        try {
            while (true) {
                try {
                    if (lock.tryLock(DEADLOCK_CHECK_MILLIS, TimeUnit.MILLISECONDS)) {
                        return true;
                    }
                } catch (InterruptedException e) {
                    interrupted = true;
                }
                if (giveUp.test(lock.owner())) {
                    return false;
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * Whether {@code thread} is blocked on a monitor this thread is in, or on a class it is linking.
     */
    private boolean blockedOnMe(Thread thread) {
        ThreadInfo info = threads.getThreadInfo(thread.threadId());
        return info != null
                && info.getThreadState() == Thread.State.BLOCKED
                && info.getLockOwnerId() == Thread.currentThread().threadId();
    }

    /**
     * Whether {@code thread} waits, through a chain of lock owners, on a lock this thread holds. A flight counts as a
     * lock, since its thread holds it while running the steps.
     *
     * @param unaided excludes lock chains that contain a thread in {@code yielding}
     */
    private boolean waitsOnMe(Thread thread, boolean unaided) {
        long me = Thread.currentThread().threadId();
        long id = thread.threadId();
        for (int hops = 0; hops < 64 && id != -1; hops++) {
            ThreadInfo info = threads.getThreadInfo(id);
            if (info == null || unaided && yields(id)) {
                return false;
            }
            id = info.getLockOwnerId();
            if (id == me) {
                return true;
            }
        }
        return false;
    }

    private boolean yields(long threadId) {
        for (Thread thread : yielding) {
            if (thread.threadId() == threadId) {
                return true;
            }
        }
        return false;
    }

    private void add(ByteStep added) {
        String id = added.transformer.id();
        if (chain.steps.stream().anyMatch(step -> step.transformer.id().equals(id))) {
            throw new IllegalStateException("Byte step '" + id + "' is already registered");
        }
        List<ByteStep> all = new ArrayList<>(chain.steps);
        all.add(added);
        all.sort(Comparator.comparing(ByteStep::band)
                        .thenComparingInt(ByteStep::number)
                        .thenComparingLong(ByteStep::sequence));
        chain = new Chain(List.copyOf(all));
        epochChanged();
    }

    private AppliedStep applied(Step step) {
        AppliedStep known = applied.get(step);
        if (known != null) {
            return known;
        }
        // Outside the map, since a transformer's plan() can load a class and so record its steps
        AppliedStep made = describeStep(step);
        AppliedStep first = applied.putIfAbsent(step, made);
        return first == null ? made : first;
    }

    private void epochChanged() {
        if (ahead != null && beforePasses >= 0) {
            ahead.epoch(epoch());
        }
    }

    private int registered() {
        return chain.steps.size() + classSteps.size() + mixinQueues;
    }

    private void enter(String className) {
        ObjSequence<Frame> stack = STACK.get();
        if (stack.isEmpty()) {
            return;
        }
        for (Frame frame : stack) {
            if (frame.className().equals(className)) {
                throw new ClassCircularityError(stack.stream().map(Frame::toString).collect(Collectors.joining(" -> "))
                                + " -> " + className);
            }
        }
        debug.nested(className, () -> stack.stream().map(Frame::toString).collect(Collectors.joining(" -> ")));
        Frame top = stack.last();
        if (top.classTransformer() && warned.add(top.step())) {
            CleanroomLog.boot()
                    .warn("ClassTransformer '{}' loaded {} while transforming {}. ClassTransformers must not load "
                                    + "game classes",
                            top.step(), className, top.className());
        }
    }

    /**
     * Selects the byte steps for this class. Classes with the same selection share a plan.
     */
    private Plan bytePlan(Target target) {
        Chain chain = this.chain;
        boolean excluded = target.excluded();
        Node node = chain.root;
        for (ByteStep step : chain.steps) {
            boolean runs;
            if (excluded) {
                // Cleanroom's own classes ship with obfuscated Minecraft names, so an excluded one still needs the rename
                runs = (step.sequence == -1
                                || step.transformer.ignoresExclusions()
                                || target.name().startsWith(MOD_API) && step.transformer.id().equals(SIDE_TRANSFORMER))
                        && step.transformer.handles(target);
            } else {
                runs = (!target.mixinRead() || step.band != ByteTransformer.Band.MIXIN) && handles(step, target);
            }
            node = node.next(step, runs);
        }
        Plan plan = node.plan;
        if (plan == null) {
            List<ByteStep> steps = node.steps();
            node.plan = plan = new Plan(steps, runs(steps, false));
        }
        return plan;
    }

    private boolean handles(ByteStep step, Target target) {
        if (step.band != ByteTransformer.Band.MIXIN) {
            return step.transformer.handles(target);
        }
        // A prepared Mixin answers without its lock, unless configs were queued meanwhile
        int queued = queuing;
        if ((queued & 1) == 0
                && step.transformer instanceof MixinStep
                && MixinEnvironment.getCurrentEnvironment().getActiveTransformer() instanceof ICleanMixinTransformer mixin) {
            Boolean answer = mixin.couldTransformPrepared(target.binaryName());
            if (answer != null && queuing == queued) {
                return answer;
            }
        }
        return inMixin(target.name(), () -> step.transformer.handles(target), false);
    }

    private List<Run> steps(Target target) {
        Plan plan = bytePlan(target);
        List<ByteStep> bytes = plan.steps();
        ClassDispatch dispatch = classDispatch;
        ClassStep[] candidates = dispatch.candidates(target.name());
        if (candidates.length == 0) {
            return plan.runs();
        }
        // Registration replaces the byte plan or candidate array
        // Only reuse a schedule for the same matches
        long mask = 0;
        int slot = -1;
        if (candidates.length <= Long.SIZE) {
            for (int i = 0; i < candidates.length; i++) {
                if (matches(candidates[i], target)) {
                    mask |= 1L << i;
                }
            }
            if (mask == 0) {
                return plan.runs();
            }
            int hash = System.identityHashCode(plan) ^ System.identityHashCode(candidates)
                    ^ Long.hashCode(mask * 0x9E3779B97F4A7C15L);
            slot = (target.mixinRead() ? ~hash : hash) & (schedules.length() - 1);
            Schedule cached = schedules.getOpaque(slot);
            if (cached != null
                    && cached.plan == plan
                    && cached.candidates == candidates
                    && cached.mask == mask
                    && cached.mixinRead == target.mixinRead()) {
                return cached.runs;
            }
        }
        List<Step> ordered = null;
        int next = 0;
        for (int i = 0; i < candidates.length; i++) {
            ClassStep step = candidates[i];
            if (slot < 0 ? !matches(step, target) : (mask & (1L << i)) == 0) {
                continue;
            }
            if (ordered == null) {
                ordered = new ArrayList<>(bytes.size() + candidates.length);
            }
            ByteTransformer.Band through = switch (step.stage()) {
                case BEFORE_MIXIN -> ByteTransformer.Band.BEFORE_MIXIN;
                case BEFORE_LAST -> ByteTransformer.Band.AFTER_MIXIN;
                case AFTER_MIXIN -> ByteTransformer.Band.LAST;
            };
            while (next < bytes.size() && bytes.get(next).band().compareTo(through) <= 0) {
                ordered.add(bytes.get(next++));
            }
            ordered.add(step);
        }
        if (ordered == null) {
            return plan.runs();
        }
        while (next < bytes.size()) {
            ordered.add(bytes.get(next++));
        }
        List<Run> runs = runs(ordered, target.mixinRead());
        if (slot >= 0) {
            schedules.setOpaque(slot, new Schedule(plan, candidates, mask, target.mixinRead(), runs));
        }
        return runs;
    }

    /**
     * Each run of steps with a signature goes through the class cache as one, and each step alone while probing.
     */
    private List<Run> runs(List<? extends Step> steps, boolean mixinRead) {
        List<Run> runs = new ArrayList<>();
        for (int i = 0; i < steps.size();) {
            int end = i;
            while (cache != null
                    && end < steps.size()
                    && steps.get(end).signature() != null
                    && (end == i || !cache.probe)) {
                end++;
            }
            if (end == i) {
                end = groupEnd(steps, i);
                runs.add(new Run(end == i + 1 ? List.of(steps.get(i)) : List.copyOf(steps.subList(i, end)), null,
                        null));
                i = end;
                continue;
            }
            List<Step> run = List.copyOf(steps.subList(i, end));
            MixinStep mixin = null;
            for (Step step : run) {
                if (step instanceof ByteStep byteStep && byteStep.transformer instanceof MixinStep found) {
                    mixin = found;
                }
            }
            runs.add(new Run(run, run.stream().map(step -> step.key(mixinRead)).collect(Collectors.joining(" ")),
                    mixin));
            i = end;
        }
        return List.copyOf(runs);
    }

    /**
     * Where the {@link ClassStep}s that fuse with the step at {@code start} end. A step outside the class cache never
     * fuses with one inside it.
     */
    private int groupEnd(List<? extends Step> steps, int start) {
        int end = start + 1;
        if (steps.get(start) instanceof ClassStep first) {
            while (end < steps.size()
                    && steps.get(end) instanceof ClassStep next
                    && next.stage() == first.stage()
                    && (cache == null || (next.signature() == null) == (first.signature() == null))) {
                end++;
            }
        }
        return end;
    }

    private byte[] runSteps(Target target, List<Run> runs, byte[] bytes) {
        for (int i = 0; i < runs.size(); i++) {
            Run run = runs.get(i);
            bytes = run.segment == null ? runAll(target, run.steps, bytes) : runCached(target, run, bytes);
        }
        return bytes;
    }

    private byte[] runAll(Target target, List<Step> steps, byte[] bytes) {
        boolean stepping = debug.isStepping(target);
        for (int i = 0; i < steps.size();) {
            int end = stepping ? i + 1 : groupEnd(steps, i);
            bytes = end == i + 1 ? run(target, steps.get(i), bytes) : runClassGroup(target, steps, i, end, bytes);
            i = end;
        }
        return bytes;
    }

    private byte[] runCached(Target target, Run run, byte[] bytes) {
        String name = target.name();
        MixinStep mixin = run.mixin;

        // A mixin read gets the class before Mixin's step, so later steps must not share the definition's entry
        String segment = target.mixinRead() ? "read " + run.segment : run.segment;
        ClassCache.Stamp input = ClassCache.stamp(bytes);
        ClassCache.Entry entry = cache.find(name, segment, input);
        if (entry != null && !cache.verify && (mixin == null || replay(mixin, name, entry.mixins()))) {
            cache.hit();
            return entry.output(bytes);
        }
        if (mixin != null) {
            mixin.pushReplayable();
        }
        byte[] out;
        List<String> mixins;
        try {
            out = runAll(target, run.steps, bytes);
        } finally {
            mixins = mixin == null ? List.of() : mixin.popReplayable();
        }
        if (mixins == null) {
            if (entry != null) {
                cache.drop(name, segment);
            }
            return out;
        }
        if (mixin != null && out != bytes && !resolvable(name, out)) {
            return out;
        }
        boolean applied = entry != null && mixins.equals(entry.mixins());
        boolean same = applied && Arrays.equals(entry.output(bytes), out);
        if (applied && cache.probe) {
            cache.probed(segment, name, same);
        }
        if (same) {
            return out;
        }
        if (applied && !cache.probe) {
            CleanroomLog.boot()
                    .warn("The class cache held other output for {} after {}, so it was replaced", name.replace('/',
                                    '.'),
                            segment);
        }
        cache.put(name, segment, input, out, mixins);
        return out;
    }

    private boolean replay(MixinStep mixin, String name, List<String> mixins) {
        return inMixin(name, () -> mixin.replay(name, mixins), false);
    }

    /**
     * Zero-parse check whether every class entry named in {@code out} is loadable without running Mixin.
     */
    private boolean resolvable(String name, byte[] out) {
        return RawClassReader.allClassEntriesMatch(out, named -> {
            int dimensions = named.lastIndexOf('[') + 1;
            if (dimensions > 0) {
                if (named.charAt(dimensions) != 'L') {
                    return true;
                }
                named = named.substring(dimensions + 1, named.length() - 1);
            }
            if (!loader.holds(named)) {
                CleanroomLog.boot()
                        .debug("The class cache skips {}, because it names {}, which no source holds", name, named);
                return false;
            }
            return true;
        });
    }

    /**
     * Runs consecutive {@link ClassStep}s of one stage in a single pass. When the pass fails, runs them again one at a
     * time, so the error names the failing step.
     */
    private byte[] runClassGroup(Target target, List<Step> steps, int start, int end, byte[] in) {
        try (var pool = RawClassReader.sharedPool()) {
            Pending pending = new Pending(in);
            for (int i = start; i < end; i++) {
                ClassStep cls = (ClassStep) steps.get(i);
                ClassTransformer tx = cls.transformer();
                PoolFilter pf = tx.poolFilter();
                if (pf != null && !pf.unwrap().matches(pool, pending.bytes)) {
                    // Apply pending edits before rejecting the class on a filter miss
                    if (pending.plans.isEmpty() || !pf.unwrap().matches(pool, pending.flush())) {
                        continue;
                    }
                }
                TransformPlan staticPlan = tx.plan();
                if (staticPlan != null) {
                    CompiledPlan cp = staticPlan.unwrap();
                    if (!cp.isEmpty()) {
                        pending.plans.add(cp);
                    }
                    continue;
                }
                // Dynamic step: push frame and record; flush pending plans lazily if the step inspects view()
                ObjSequence<Frame> stack = STACK.get();
                stack.addLast(new Frame(target, cls.id(), true, false, null));
                try {
                    PlanRecorder recorder = PlanRecorder.borrow(pending.bytes,
                            pending.plans.isEmpty() ? null : pending::flush);
                    try {
                        tx.transform(target, recorder);
                        if (!recorder.isEmpty()) {
                            pending.plans.add(recorder.compile());
                        }
                    } finally {
                        recorder.release();
                    }
                } finally {
                    stack.removeLast();
                }
            }
            return pending.flush();
        } catch (RuntimeException | LinkageError e) {
            byte[] replay = in;
            for (int i = start; i < end; i++) {
                replay = run(target, steps.get(i), replay);
            }
            return replay;
        }
    }

    private byte[] run(Target target, Step step, byte[] in) {
        try {
            return debug.run(target, step.id(), in, () -> runSingleUnchecked(target, step, in));
        } catch (RuntimeException | LinkageError e) {
            throw failed(step, target, e);
        }
    }

    /**
     * Replays every applicable transformation step individually against the original unmodified bytes of
     * {@code internalName}, computing per-member diffs and running bytecode verification after each step to pinpoint
     * the exact culprit.
     */
    @Nullable
    ReplayReport replayClass(String internalName) {
        String key = internalName.replace('.', '/');
        String stored = loader.untransformName(key);
        SourceScan scan = index.source(stored);
        if (scan == null) {
            return null;
        }
        byte[] bytes;
        try {
            bytes = loader.bytes(scan, stored);
        } catch (IOException e) {
            CleanroomLog.boot().debug("Couldn't read {} to replay its transformers", key, e);
            return null;
        }
        Target target = target(key, key.replace('/', '.'), scan, false);
        List<Run> runs;
        try {
            runs = steps(target);
        } catch (RuntimeException | LinkageError e) {
            CleanroomLog.boot().debug("Couldn't find the transformers of {} to replay them", key, e);
            return null;
        }
        List<ReplayStep> results = new ArrayList<>();
        ReplayStep culprit = null;
        byte[] cur = bytes;
        for (Run run : runs) {
            for (Step step : run.steps) {
                AppliedStep info = describeStep(step);
                byte[] before = cur;
                byte[] after;
                try {
                    after = runSingleUnchecked(target, step, before);
                } catch (Throwable t) {
                    ReplayStep rs = new ReplayStep(info.id(), info.kind(), info.ownerClass(), false, null, List.of(),
                            t);
                    results.add(rs);
                    if (culprit == null) {
                        culprit = rs;
                    }
                    return new ReplayReport(key, List.copyOf(results), culprit);
                }
                boolean mutated = after != before && !Arrays.equals(before, after);
                String diff = mutated ? TransformHistory.diffSummary(before, after) : null;
                List<String> verifyErrors = List.of();
                if (mutated) {
                    try {
                        List<VerifyError> errs = classFile.verify(after);
                        if (!errs.isEmpty()) {
                            List<String> msgs = new ArrayList<>(errs.size());
                            for (VerifyError ve : errs) {
                                msgs.add(ve.getMessage() == null ? ve.getClass().getSimpleName() : ve.getMessage());
                            }
                            verifyErrors = List.copyOf(msgs);
                        }
                    } catch (Throwable t) {
                        verifyErrors = List.of("Verifier error: " + t);
                    }
                }
                ReplayStep rs = new ReplayStep(info.id(), info.kind(), info.ownerClass(), mutated, diff, verifyErrors,
                        null);
                results.add(rs);
                if (culprit == null && !verifyErrors.isEmpty()) {
                    culprit = rs;
                }
                cur = after;
            }
        }
        return new ReplayReport(key, List.copyOf(results), culprit);
    }

    private byte[] runSingleUnchecked(Target target, Step step, byte[] in) {
        ObjSequence<Frame> stack = STACK.get();
        stack.addLast(new Frame(target, step.id(), step instanceof ClassStep,
                step instanceof ByteStep early
                        && early.band == ByteTransformer.Band.BEFORE_MIXIN
                        && early.number < GameLoader.RENAME_ORDER,
                step instanceof ByteStep bytes && bytes.band == ByteTransformer.Band.MIXIN ? in : null));
        try {
            if (step instanceof ClassStep cls) {
                return engine.apply(cls.transformer(), target, in);
            }
            ByteStep bytes = (ByteStep) step;
            Supplier<byte[]> work = () -> bytes.transformer().transform(target.name(), in);
            return bytes.band == ByteTransformer.Band.MIXIN ? inMixin(target.name(), work, in) : work.get();
        } finally {
            stack.removeLast();
        }
    }

    /**
     * A class and the plans not applied to it yet.
     */
    private final class Pending {

        private final List<CompiledPlan> plans = new ArrayList<>();

        private byte[] bytes;

        Pending(byte[] bytes) {
            this.bytes = bytes;
        }

        byte[] flush() {
            bytes = engine.applyFused(plans, bytes);
            plans.clear();
            return bytes;
        }

    }

    private sealed interface Step extends Keyed permits ByteStep, ClassStep {

        @Nullable
        String signature();

        String key(boolean mixinRead);

    }

    private record ByteStep(ByteTransformer transformer,
            ByteTransformer.Band band,
            int number,
            long sequence,
            @Nullable String signature) implements Step {

        @Override
        public String id() {
            return transformer.id();
        }

        @Override
        public String key(boolean mixinRead) {
            return id() + "=" + signature;
        }

    }

    private record ClassDispatch(Map<String, ClassStep[]> byTarget, ClassStep[] wildcard) {

        static final ClassDispatch EMPTY = new ClassDispatch(Map.of(), new ClassStep[0]);

        ClassStep[] candidates(String internalName) {
            ClassStep[] exact = byTarget.isEmpty() ? null : byTarget.get(internalName);
            return exact != null ? exact : wildcard;
        }

    }

    private record ClassStep(ClassTransformer transformer, ClassTransformer.Stage stage, @Nullable String signature)
            implements Step, RelativelyOrdered {

        @Override
        public String id() {
            return transformer.id();
        }

        @Override
        public Set<String> before() {
            return transformer.before();
        }

        @Override
        public Set<String> after() {
            return transformer.after();
        }

        @Override
        public String key(boolean mixinRead) {
            return "tx:v1:" + stage + ':' + mixinRead + ':' + id().length() + ':' + id() + ':' + signature.length()
                    + ':' + signature;
        }

    }

    private record Exclusion(String prefix, String owner, boolean locked) { }

    /**
     * @param step             the transformer running
     * @param classTransformer whether the step is a {@link ClassTransformer}, which must not load classes
     * @param beforeRename     whether the step sees the names stored in the jars
     * @param mixinInput       the bytes a Mixin band step started from, null for every other step
     */
    private record Frame(Target target,
            String step,
            boolean classTransformer,
            boolean beforeRename,
            byte[] mixinInput) {

        @Override
        public String toString() {
            return target.binaryName() + " (" + step + ")";
        }

        String className() {
            return target.name();
        }

    }

    private Target target(String internal, String binaryName, SourceScan scan, boolean mixinRead) {
        return new Target(internal, binaryName, scan, index, mixinRead, isExcluded(binaryName), null);
    }

    record Target(String name,
            String binaryName,
            SourceScan source,
            SourceIndex index,
            boolean mixinRead,
            boolean excluded,
            @Nullable Flight flight) implements ClassTarget {

        @Override
        public boolean isLegacyModClass() {
            return !excluded && ClassTarget.super.isLegacyModClass();
        }

        Target in(Flight flight) {
            return new Target(name, binaryName, source, index, mixinRead, excluded, flight);
        }

    }

    /**
     * The steps a class goes through, in runs that each go through the class cache as one.
     *
     * @param segment the run's cache key, null when it isn't cached
     * @param mixin   the run's Mixin step, or null
     */
    private record Run(List<Step> steps, @Nullable String segment, @Nullable MixinStep mixin) { }

    private record Plan(List<ByteStep> steps, List<Run> runs) { }

    private record Schedule(Plan plan, ClassStep[] candidates, long mask, boolean mixinRead, List<Run> runs) { }

    /**
     * The byte steps in order, and the trie of which of them each class goes through.
     */
    private static final class Chain {

        final List<ByteStep> steps;
        final Node root = new Node(null, null);

        Chain(List<ByteStep> steps) {
            this.steps = steps;
        }

    }

    /**
     * Racing threads can each make a child, and either one serves.
     */
    private static final class Node {

        private final @Nullable Node parent;
        private final @Nullable ByteStep step;

        volatile @Nullable Plan plan;

        private volatile @Nullable Node runs;
        private volatile @Nullable Node skips;

        Node(@Nullable Node parent, @Nullable ByteStep step) {
            this.parent = parent;
            this.step = step;
        }

        Node next(ByteStep step, boolean run) {
            Node next = run ? runs : skips;
            if (next == null) {
                next = new Node(this, run ? step : null);
                if (run) {
                    runs = next;
                } else {
                    skips = next;
                }
            }
            return next;
        }

        List<ByteStep> steps() {
            List<ByteStep> steps = new ArrayList<>();
            for (Node node = this; node != null; node = node.parent) {
                if (node.step != null) {
                    steps.add(node.step);
                }
            }
            Collections.reverse(steps);
            return List.copyOf(steps);
        }

    }

    private static final class OwnedLock extends ReentrantLock {

        Thread owner() {
            return getOwner();
        }

    }

    /**
     * One class's transform steps, run by the thread holding {@code running}. The output stays while any definition of the
     * class is in flight, so a failed definition can't drop it for the others and make the next load run the steps again.
     */
    private static final class Flight {

        private final OwnedLock running = new OwnedLock();

        /**
         * What each serial legacy transformer returned, guarded by itself
         */
        private final Obj2ObjMap<ByteTransformer, byte[]> outputs = Obj2ObjMap.identity();

        private volatile byte[] bytes;
        private int users = 1;

        /**
         * Held by the thread that creates it until {@link #finish}.
         */
        Flight() {
            running.lock();
        }

        Flight join() {
            users++;
            return this;
        }

        Flight leave() {
            return --users == 0 ? null : this;
        }

        byte @Nullable [] output(ByteTransformer transformer) {
            synchronized (outputs) {
                return outputs.get(transformer);
            }
        }

        void output(ByteTransformer transformer, byte[] out) {
            synchronized (outputs) {
                outputs.put(transformer, out);
            }
        }

        /**
         * @param bytes null when the steps failed or the class was already defined
         */
        void finish(byte[] bytes) {
            this.bytes = bytes;
            running.unlock();
        }

    }

    /**
     * Whether another thread waits for a class this thread is initializing, over one wait of this thread. Only a thread
     * dump tells, which stops every thread for a moment. The first one is taken after {@value #INITIALIZER_CHECK_MILLIS}
     * ms, and the gap to the next doubles up to {@value #MAX_INITIALIZER_CHECK_MILLIS} ms.
     */
    private final class InitializerCheck {

        private long gap = INITIALIZER_CHECK_MILLIS;
        private long next = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(gap);
        private @Nullable List<Class<?>> initializing;

        boolean awaitedBy(Thread thread) {
            if (System.nanoTime() - next < 0) {
                return false;
            }
            if (initializing == null) {
                initializing = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE)
                        .walk(frames -> frames
                                .filter(frame -> frame.getMethodName().equals(ConstantDescs.CLASS_INIT_NAME))
                                .<Class<?>>map(StackWalker.StackFrame::getDeclaringClass)
                                .toList());
            }
            if (initializing.isEmpty()) {
                return false;
            }
            String dump;
            try {
                dump = (String) ManagementFactory.getPlatformMBeanServer()
                        .invoke(new ObjectName("com.sun.management:type=DiagnosticCommand"), "threadPrint",
                                new Object[] { new String[0] }, new String[] { String[].class.getName() });
            } catch (JMException | RuntimeException e) {
                CleanroomLog.boot()
                        .warn("This JVM gives no thread dump, so {} can't tell whether {} waits for a class it is "
                                        + "initializing",
                                Thread.currentThread().getName(), thread.getName(), e);
                initializing = List.of();
                return false;
            }
            gap = Math.min(gap * 2, MAX_INITIALIZER_CHECK_MILLIS);
            next = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(gap);
            String awaited = awaitedInitializer(dump, thread.threadId());
            return awaited != null && initializes(awaited);
        }

        /**
         * A class initializes its supertypes first, and only the supertype is on the stack then. Looks {@code awaited}
         * up without loading it, since a load asks Mixin and would wait here again.
         */
        private boolean initializes(String awaited) {
            if (initializing.stream().anyMatch(type -> type.getName().equals(awaited))) {
                return true;
            }
            Class<?> loaded = loader.loaded(awaited);
            if (loaded != null) {
                return initializing.stream().anyMatch(type -> type.isAssignableFrom(loaded));
            }
            Set<String> supertypes;
            try {
                supertypes = loader.supertypes(awaited.replace('.', '/'));
            } catch (TypeNotPresentException e) {
                // Another loader's class, which no source holds
                return false;
            }
            return initializing.stream().anyMatch(type -> supertypes.contains(type.getName().replace('.', '/')));
        }

    }

}
