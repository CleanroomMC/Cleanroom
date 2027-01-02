/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.mod.lifecycle;

import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Dependency;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Relation;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.vectra.api.map.objs.Obj2IntMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.IntStream;

/**
 * Runs passes in launch order. A pass gives each mod in load order a turn, on the thread that runs the pass, in which
 * the mod's units for the pass run, then its units for each pass that rides it.
 * <p>
 * A unit that throws fails its mod. The mod's later units are skipped, as are mods that require it, and the pass throws
 * a {@link ModFailure} once every mod had its turn.
 * <p>
 * A pass outside the launch order, such as a milestone a mod declares, runs its units on the calling thread, throws at
 * the first failure, and may run on several threads at once.
 */
public final class ModLifecycle {

    private static final ScopedValue<Caller> CALLER = ScopedValue.newInstance();
    private static final Consumer<@Nullable Object> REMOVED = _ -> { };

    private final List<Pass<?>> passes = new CopyOnWriteArrayList<>();
    private final Obj2ObjMap<Pass<?>, List<Derived<?, ?>>> riders = Obj2ObjMap.concurrent();
    private final Obj2ObjMap<Pass<?>, Pass<?>> hosts = Obj2ObjMap.concurrent();
    private final Obj2ObjMap<Pass<?>, Units> units = Obj2ObjMap.concurrent();
    private final List<PassObserver> observers = new CopyOnWriteArrayList<>();
    private final ObjSet<Pass<?>> reached = ObjSet.concurrent();
    private final Obj2IntMap<String> finished = Obj2IntMap.concurrent();
    private final ObjSet<String> errored = ObjSet.concurrent();
    private final ObjSet<Pass<?>> recoverable = ObjSet.concurrent();

    private volatile List<ModDescriptor> order = List.of();
    private volatile BooleanSupplier abort = () -> false;
    private volatile Scope scope = (_, turn) -> turn.run();
    private volatile Predicate<ModDescriptor> lenient = _ -> false;
    private volatile @Nullable Pass<?> running;

    /**
     * Who runs the unit on this thread, else null.
     */
    static @Nullable Caller caller() {
        return CALLER.isBound() ? CALLER.get() : null;
    }

    /**
     * Runs the units by index, so a unit added meanwhile runs too.
     */
    private static void invoke(List<Consumer<@Nullable Object>> units, @Nullable Object payload) {
        for (int i = 0; i < units.size(); i++) {
            units.get(i).accept(payload);
        }
    }

    /**
     * Appends a pass to the launch order.
     */
    public void pass(Pass<?> pass) {
        passes.add(pass);
    }

    /**
     * A unit that throws in {@code pass}, a pass of the launch order, doesn't fail its mod, for a pass the game
     * outlives and runs again.
     */
    public void recoverable(Pass<?> pass) {
        recoverable.add(pass);
    }

    /**
     * Runs the derived {@code pass} during each mod's turn of {@code host}. A mod with units on it gets the payload
     * {@code mapper} builds from the host's payload, once per turn.
     */
    public <T, U> void derive(Pass<U> pass, Pass<T> host, BiFunction<? super T, ModDescriptor, ? extends U> mapper) {
        riders.computeIfAbsent(host, _ -> new CopyOnWriteArrayList<>()).add(new Derived<>(pass, mapper));
        hosts.put(pass, host);
    }

    /**
     * Adds a unit to the mod's turn. A unit added to the turn that runs now runs in it.
     *
     * @return removes the unit
     */
    public <T> Runnable unit(Pass<T> pass, ModDescriptor mod, Consumer<? super T> unit) {
        Units registered = units.computeIfAbsent(pass, _ -> new Units());
        List<Consumer<@Nullable Object>> own = registered.byMod.computeIfAbsent(mod.id(),
                _ -> new CopyOnWriteArrayList<>());
        Consumer<@Nullable Object> added = payload -> unit.accept(pass.payloadType().cast(payload));
        synchronized (registered) {
            if (own.isEmpty()) {
                registered.index = null;
            }
            own.add(added);
        }
        // A running turn reads its units by index, so a removed unit leaves a no-op in its place
        return () -> {
            int index = own.indexOf(added);
            if (index >= 0) {
                own.set(index, REMOVED);
            }
        };
    }

    /**
     * Sets the load order. Only these mods get turns.
     */
    public void order(List<ModDescriptor> mods) {
        order = List.copyOf(mods);
    }

    public List<ModDescriptor> order() {
        return order;
    }

    public void observe(PassObserver observer) {
        observers.add(observer);
    }

    /**
     * Asked before each pass of the launch order. When it answers true, the pass throws {@link CancellationException}
     * and runs nothing.
     */
    public void abortWhen(BooleanSupplier condition) {
        abort = condition;
    }

    /**
     * Wraps each turn that has units.
     */
    public void scope(Scope scope) {
        this.scope = scope;
    }

    /**
     * Picks the mods whose touches outside a {@link Zone}'s window are reported rather than refused, such as mods
     * written for Forge's own lifecycle.
     */
    public void lenient(Predicate<ModDescriptor> lenient) {
        this.lenient = lenient;
    }

    /**
     * @param payload null for a {@code Void} pass
     * @throws ModFailure when a unit throws
     */
    public <T> void run(Pass<T> pass, @Nullable T payload) {
        Class<T> type = pass.payloadType();
        if (type == Void.class ? payload != null : !type.isInstance(payload)) {
            throw new IllegalArgumentException("Pass " + pass + " expects " + type.getName() + ", got "
                            + (payload == null ? "null" : payload.getClass().getName()));
        }
        if (passes.contains(pass)) {
            launch(pass, payload);
        } else {
            trigger(pass, payload);
        }
    }

    /**
     * Runs a pass of the launch order whose payload is missing. Its own units are skipped, and those of each pass that
     * rides it run with what the mapper builds from null.
     *
     * @throws ModFailure when a unit throws
     */
    public void runRiders(Pass<?> pass) {
        launch(pass, null);
    }

    /**
     * The launch pass running now, else null.
     */
    public @Nullable Pass<?> running() {
        return running;
    }

    /**
     * Whether the pass finished at least once.
     */
    public boolean reached(Pass<?> pass) {
        return reached.contains(pass);
    }

    /**
     * Whether the mod finished its turn of the launch pass, or of a later one. For a derived pass, checks whether the
     * mod has completed its host pass.
     */
    public boolean reached(ModDescriptor mod, Pass<?> pass) {
        int index = passes.indexOf(hosts.getOrDefault(pass, pass));
        return index >= 0 && finished.getOrDefault(mod.id(), -1) >= index;
    }

    public boolean errored(ModDescriptor mod) {
        return errored.contains(mod.id());
    }

    /**
     * The mod whose turn runs on this thread, else null.
     */
    public @Nullable ModDescriptor activeMod() {
        return CALLER.isBound() ? CALLER.get().mod() : null;
    }

    private void launch(Pass<?> pass, @Nullable Object payload) {
        int index = passes.indexOf(pass);
        if (abort.getAsBoolean()) {
            throw new CancellationException("Loading stopped before " + pass);
        }
        List<Derived<?, ?>> derived = riders.getOrDefault(pass, List.of());
        running = pass;
        try {
            observers.forEach(observer -> observer.entered(pass));
            derived.forEach(rider -> observers.forEach(observer -> observer.entered(rider.pass())));
            ModFailure failure = null;
            for (ModDescriptor mod : order) {
                ModFailure thrown = new Turn(pass, index, derived, mod, payload).run();
                if (thrown == null) {
                    continue;
                }
                if (failure == null) {
                    failure = thrown;
                } else {
                    failure.addSuppressed(thrown);
                }
            }
            if (failure != null) {
                derived.forEach(rider -> observers.forEach(observer -> observer.failed(rider.pass())));
                observers.forEach(observer -> observer.failed(pass));
                throw failure;
            }
            reached.add(pass);
            derived.forEach(rider -> reached.add(rider.pass()));
            derived.forEach(rider -> observers.forEach(observer -> observer.left(rider.pass())));
            observers.forEach(observer -> observer.left(pass));
        } finally {
            running = null;
        }
    }

    private void trigger(Pass<?> pass, @Nullable Object payload) {
        List<ModDescriptor> mods = order;
        Units registered = units.get(pass);
        if (registered == null) {
            reached.add(pass);
            return;
        }
        Index index = registered.index;
        if (index == null || index.order != mods) {
            synchronized (registered) {
                int[] positions = IntStream.range(0, mods.size())
                        .filter(i -> registered.byMod.containsKey(mods.get(i).id()))
                        .toArray();
                registered.index = index = new Index(mods, positions);
            }
        }

        // A callback can register a later mod
        // Resume the live scan after the last visited position
        int next = 0;
        for (int i = 0; i < mods.size(); i++) {
            if (registered.index == index) {
                if (next == index.positions.length) {
                    break;
                }
                i = index.positions[next++];
            }
            ModDescriptor mod = mods.get(i);
            List<Consumer<@Nullable Object>> own = registered.byMod.getOrDefault(mod.id(), List.of());
            if (own.isEmpty() || errored.contains(mod.id())) {
                continue;
            }
            try {
                ScopedValue.where(CALLER, new Triggered(mod, pass, !lenient.test(mod)))
                        .run(() -> scope.run(mod, () -> invoke(own, payload)));
            } catch (Throwable t) {
                errored.add(mod.id());
                throw new ModFailure(mod, pass, t);
            }
        }
        reached.add(pass);
    }

    private List<Consumer<@Nullable Object>> units(Pass<?> pass, ModDescriptor mod) {
        Units registered = units.get(pass);
        return registered == null ? List.of() : registered.byMod.getOrDefault(mod.id(), List.of());
    }

    private @Nullable String failedRequirement(ModDescriptor mod) {
        if (errored.isEmpty()) {
            return null;
        }
        for (Dependency dependency : mod.relations().dependencies()) {
            if (dependency.relation() == Relation.REQUIRES && errored.contains(dependency.id())) {
                return dependency.id();
            }
        }
        return null;
    }

    /**
     * Who runs a unit.
     */
    interface Caller {

        ModDescriptor mod();

        /**
         * The pass of the unit running now.
         */
        Pass<?> pass();

        /**
         * Whether the mod's touches outside an area's window throw, rather than being reported.
         */
        boolean strict();

    }

    @FunctionalInterface
    public interface Scope {

        void run(ModDescriptor mod, Runnable turn);

    }

    private static final class Units {

        final Obj2ObjMap<String, List<Consumer<@Nullable Object>>> byMod = Obj2ObjMap.concurrent();

        volatile @Nullable Index index;

    }

    private record Index(List<ModDescriptor> order, int[] positions) { }

    private record Triggered(ModDescriptor mod, Pass<?> pass, boolean strict) implements Caller { }

    private record Derived<T, U>(Pass<U> pass, BiFunction<? super T, ModDescriptor, ? extends U> mapper) {

        @SuppressWarnings("unchecked")
        U payload(@Nullable Object host, ModDescriptor mod) {
            return mapper.apply((T) host, mod);
        }

    }

    /**
     * One mod's turn of a launch pass.
     */
    private final class Turn implements Caller {

        private static final Object UNBUILT = new Object();

        private final Pass<?> host;
        private final int index;
        private final List<Derived<?, ?>> derived;
        private final ModDescriptor mod;
        private final @Nullable Object payload;
        private final @Nullable Object[] payloads;
        private final boolean strict;

        private Pass<?> at;

        Turn(Pass<?> host, int index, List<Derived<?, ?>> derived, ModDescriptor mod, @Nullable Object payload) {
            this.host = host;
            this.index = index;
            this.derived = derived;
            this.mod = mod;
            this.payload = payload;
            this.payloads = new Object[derived.size()];
            Arrays.fill(payloads, UNBUILT);
            this.at = host;
            this.strict = !lenient.test(mod);
        }

        @Override
        public ModDescriptor mod() {
            return mod;
        }

        @Override
        public Pass<?> pass() {
            return at;
        }

        @Override
        public boolean strict() {
            return strict;
        }

        @Nullable
        ModFailure run() {
            observers.forEach(observer -> observer.unitStarted(host, mod));
            if (errored.contains(mod.id())) {
                return null;
            }
            String skipped = failedRequirement(mod);
            if (skipped != null) {
                CleanroomLog.mods()
                        .error("Skipping {} for mod {}, since {} it requires has failed", host, mod.id(), skipped);
                errored.add(mod.id());
                return null;
            }
            if (hasUnits()) {
                try {
                    ScopedValue.where(CALLER, this).run(() -> scope.run(mod, this::each));
                } catch (Throwable t) {
                    if (!recoverable.contains(host)) {
                        errored.add(mod.id());
                    }
                    observers.forEach(observer -> observer.unitFailed(at, mod, t));
                    return new ModFailure(mod, at, t);
                }
            }
            finished.accumulateAndGet(mod.id(), index, Math::max);
            return null;
        }

        private List<Consumer<@Nullable Object>> hostUnits() {
            return payload == null && host.payloadType() != Void.class ? List.of() : units(host, mod);
        }

        private boolean hasUnits() {
            if (!hostUnits().isEmpty()) {
                return true;
            }
            for (Derived<?, ?> rider : derived) {
                if (!units(rider.pass(), mod).isEmpty()) {
                    return true;
                }
            }
            return false;
        }

        private void each() {
            at = host;
            invoke(hostUnits(), payload);
            for (int i = 0; i < derived.size(); i++) {
                Derived<?, ?> rider = derived.get(i);
                List<Consumer<@Nullable Object>> theirs = units(rider.pass(), mod);
                if (!theirs.isEmpty()) {
                    at = rider.pass();
                    if (payloads[i] == UNBUILT) {
                        payloads[i] = rider.payload(payload, mod);
                    }
                    invoke(theirs, payloads[i]);
                }
            }
        }

    }

}
