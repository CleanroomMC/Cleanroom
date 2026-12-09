/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.mod.forge;

import com.cleanroommc.cleanroom.boot.GameLoader;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor;
import com.cleanroommc.cleanroom.boot.bedrock.SourceIndex;
import com.cleanroommc.cleanroom.client.LoadingTracker;
import com.cleanroommc.cleanroom.common.registry.RegistryIdsChangedEvent;
import com.cleanroommc.cleanroom.event.Events;
import com.cleanroommc.cleanroom.mod.CleanroomModContainer;
import com.cleanroommc.cleanroom.mod.LaunchPasses;
import com.cleanroommc.cleanroom.mod.Milestone;
import com.cleanroommc.cleanroom.mod.ModLoading;
import com.cleanroommc.cleanroom.mod.lifecycle.ModFailure;
import com.cleanroommc.cleanroom.mod.lifecycle.ModLifecycle;
import com.cleanroommc.cleanroom.mod.lifecycle.Pass;
import com.cleanroommc.cleanroom.mod.lifecycle.PassObserver;
import com.cleanroommc.cleanroom.util.CleanroomEnvironment;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.Sneaky;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import zone.rong.imaginebreaker.Index;

import com.google.common.collect.ArrayListMultimap;
import com.google.common.collect.BiMap;
import com.google.common.collect.ImmutableBiMap;
import com.google.common.collect.ListMultimap;
import com.google.common.eventbus.EventBus;
import com.google.common.eventbus.Subscribe;
import org.jspecify.annotations.Nullable;
import org.slf4j.MDC;

import net.minecraft.launchwrapper.Launch;
import net.minecraftforge.common.util.TextTable;
import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraftforge.fml.common.FMLModContainer;
import net.minecraftforge.fml.common.LoadController;
import net.minecraftforge.fml.common.LoaderException;
import net.minecraftforge.fml.common.LoaderExceptionModCrash;
import net.minecraftforge.fml.common.LoaderState;
import net.minecraftforge.fml.common.LoaderState.ModState;
import net.minecraftforge.fml.common.ModContainer;
import net.minecraftforge.fml.common.ProgressManager;
import net.minecraftforge.fml.common.ProgressManager.ProgressBar;
import net.minecraftforge.fml.common.event.FMLConstructionEvent;
import net.minecraftforge.fml.common.event.FMLEvent;
import net.minecraftforge.fml.common.event.FMLInitializationEvent;
import net.minecraftforge.fml.common.event.FMLInterModComms.IMCEvent;
import net.minecraftforge.fml.common.event.FMLLoadCompleteEvent;
import net.minecraftforge.fml.common.event.FMLLoadEvent;
import net.minecraftforge.fml.common.event.FMLModIdMappingEvent;
import net.minecraftforge.fml.common.event.FMLPostInitializationEvent;
import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
import net.minecraftforge.fml.common.event.FMLServerAboutToStartEvent;
import net.minecraftforge.fml.common.event.FMLServerStartedEvent;
import net.minecraftforge.fml.common.event.FMLServerStartingEvent;
import net.minecraftforge.fml.common.event.FMLServerStoppedEvent;
import net.minecraftforge.fml.common.event.FMLServerStoppingEvent;

import java.lang.invoke.MethodHandle;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Forge's side of the {@link ModLifecycle}. Each FML event gets a pass that rides one of the launch order, and every
 * Forge handler is a unit on it. {@link LoaderState} and {@link ModState} are answered from the scheduler by a fixed
 * table, so nothing transitions them. {@link LoadController} keeps its members and calls this. Its
 * {@code distributeStateMessage} runs before each event's handlers, where mods' mixins hook in.
 * <p>
 * The mod Forge's code sees as active is kept per thread, and the shell's field only follows the thread running a pass.
 */
public final class ForgeLifecycle {

    public static final Milestone<FMLConstructionEvent> CONSTRUCT = Milestone.legacy(FMLConstructionEvent.class);
    public static final Milestone<FMLPreInitializationEvent> PRE_INIT = Milestone.legacy(FMLPreInitializationEvent.class);
    public static final Milestone<FMLInitializationEvent> INIT = Milestone.legacy(FMLInitializationEvent.class);
    public static final Milestone<IMCEvent> IMC = Milestone.legacy(IMCEvent.class);
    public static final Milestone<FMLPostInitializationEvent> POST_INIT = Milestone.legacy(FMLPostInitializationEvent.class);
    public static final Milestone<FMLLoadCompleteEvent> LOAD_COMPLETE = Milestone.legacy(FMLLoadCompleteEvent.class);
    public static final Milestone<FMLServerAboutToStartEvent> SERVER_ABOUT_TO_START = Milestone.legacy(FMLServerAboutToStartEvent.class);
    public static final Milestone<FMLServerStartingEvent> SERVER_STARTING = Milestone.legacy(FMLServerStartingEvent.class);
    public static final Milestone<FMLServerStartedEvent> SERVER_STARTED = Milestone.legacy(FMLServerStartedEvent.class);
    public static final Milestone<FMLServerStoppingEvent> SERVER_STOPPING = Milestone.legacy(FMLServerStoppingEvent.class);
    public static final Milestone<FMLServerStoppedEvent> SERVER_STOPPED = Milestone.legacy(FMLServerStoppedEvent.class);

    private static final List<Milestone<? extends FMLEvent>> DERIVED = List.of(CONSTRUCT, PRE_INIT, INIT, IMC,
            POST_INIT, LOAD_COMPLETE, SERVER_ABOUT_TO_START, SERVER_STARTING, SERVER_STARTED, SERVER_STOPPING,
            SERVER_STOPPED);
    // During a server pass the reported state is the one before it, and it changes after the handlers return
    private static final Map<Pass<?>, States> STATES = Map.ofEntries(Map.entry(LaunchPasses.SETUP, new States(
                            LoaderState.CONSTRUCTING, LoaderState.PREINITIALIZATION, LoaderState.CONSTRUCTING)),
            Map.entry(Milestone.MODS, new States(LoaderState.PREINITIALIZATION, LoaderState.INITIALIZATION,
                            LoaderState.PREINITIALIZATION)),
            Map.entry(Milestone.OBJECTS, new States(LoaderState.INITIALIZATION, LoaderState.POSTINITIALIZATION,
                            LoaderState.INITIALIZATION)),
            Map.entry(LaunchPasses.MESSAGES, new States(LoaderState.POSTINITIALIZATION, LoaderState.POSTINITIALIZATION,
                            null)),
            Map.entry(LaunchPasses.LATE_AMEND, new States(LoaderState.POSTINITIALIZATION,
                            LoaderState.POSTINITIALIZATION, LoaderState.POSTINITIALIZATION)),
            Map.entry(Milestone.LOADED, new States(LoaderState.AVAILABLE, LoaderState.AVAILABLE,
                            LoaderState.AVAILABLE)),
            Map.entry(Milestone.SERVER_OPENING, new States(LoaderState.AVAILABLE, LoaderState.SERVER_ABOUT_TO_START,
                            LoaderState.SERVER_ABOUT_TO_START)),
            Map.entry(Milestone.WORLD_LOADED, new States(LoaderState.SERVER_ABOUT_TO_START, LoaderState.SERVER_STARTING,
                            LoaderState.SERVER_STARTING)),
            Map.entry(Milestone.SERVER_READY, new States(LoaderState.SERVER_STARTING, LoaderState.SERVER_STARTED,
                            LoaderState.SERVER_STARTED)),
            Map.entry(Milestone.SERVER_CLOSING, new States(LoaderState.SERVER_STARTED, LoaderState.SERVER_STOPPING,
                            LoaderState.SERVER_STOPPING)),
            Map.entry(Milestone.SERVER_CLOSED, new States(LoaderState.SERVER_STOPPING, LoaderState.AVAILABLE,
                            LoaderState.SERVER_STOPPED)));
    private static final List<Map.Entry<Pass<?>, ModState>> MOD_STATES = List.of(Map.entry(LaunchPasses.SETUP,
                    ModState.CONSTRUCTED),
            Map.entry(Milestone.MODS, ModState.PREINITIALIZED), Map.entry(Milestone.OBJECTS, ModState.INITIALIZED),
            Map.entry(LaunchPasses.LATE_AMEND, ModState.POSTINITIALIZED), Map.entry(Milestone.LOADED,
                    ModState.AVAILABLE));

    private static volatile @Nullable ForgeLifecycle current;
    private static volatile Runnable beforeUnit = () -> { };

    private final ModLifecycle scheduler = new ModLifecycle();
    private final @Nullable LoadController controller;
    private final Consumer<@Nullable ModContainer> activeField;
    private final List<ModContainer> active = new ArrayList<>();
    private final Obj2ObjMap<String, ModContainer> containers = Obj2ObjMap.concurrent();
    private final Obj2ObjMap<String, ModDescriptor> descriptors = Obj2ObjMap.concurrent();
    private final Obj2ObjMap<String, List<Consumer<Object>>> remaps = Obj2ObjMap.concurrent();
    private final Map<Pass<?>, Pass<?>> hosts = new HashMap<>();
    private final ListMultimap<String, ModContainer> packageOwners = ArrayListMultimap.create();
    private final ScopedValue<Slot> scoped = ScopedValue.newInstance();
    private final ThreadLocal<Slot> unscoped = ThreadLocal.withInitial(() -> new Slot(null));

    private volatile @Nullable Thread dispatcher;
    private volatile @Nullable Pass<?> latest;
    private volatile boolean left;
    private @Nullable BiMap<ModContainer, Object> objects;
    private @Nullable Object payload;
    private int passes;

    /**
     * @param controller  the shell mods receive through {@link ModContainer#registerBus}
     * @param activeField keeps the shell's own field in step, which mods' mixins read
     */
    public ForgeLifecycle(@Nullable LoadController controller, Consumer<@Nullable ModContainer> activeField) {
        this.controller = controller;
        this.activeField = activeField;
        dispatcher = Thread.currentThread();
        LaunchPasses.ORDER.forEach(scheduler::pass);
        // The game goes on after a failed server stop, and the next server's events must still reach the mod
        scheduler.recoverable(Milestone.SERVER_CLOSED);
        derive(CONSTRUCT, LaunchPasses.SETUP, loader -> new FMLConstructionEvent(loader, ModLoading.table(),
                        ModLoading.reverseDependencies()));
        derive(PRE_INIT, Milestone.MODS, _ -> new FMLPreInitializationEvent(ModLoading.table(),
                        CleanroomEnvironment.configDirectory().toFile()));
        derive(INIT, Milestone.OBJECTS, _ -> new FMLInitializationEvent());
        derive(IMC, LaunchPasses.MESSAGES, _ -> new IMCEvent());
        derive(POST_INIT, LaunchPasses.LATE_AMEND, _ -> new FMLPostInitializationEvent());
        derive(LOAD_COMPLETE, Milestone.LOADED, _ -> new FMLLoadCompleteEvent());
        derive(SERVER_ABOUT_TO_START, Milestone.SERVER_OPENING, FMLServerAboutToStartEvent::new);
        derive(SERVER_STARTING, Milestone.WORLD_LOADED, FMLServerStartingEvent::new);
        derive(SERVER_STARTED, Milestone.SERVER_READY, _ -> new FMLServerStartedEvent());
        derive(SERVER_STOPPING, Milestone.SERVER_CLOSING, _ -> new FMLServerStoppingEvent());
        derive(SERVER_STOPPED, Milestone.SERVER_CLOSED, _ -> new FMLServerStoppedEvent());
        scheduler.scope(this::turn);
        scheduler.lenient(mod -> !(containers.get(mod.id()) instanceof CleanroomModContainer));
        scheduler.observe(new Observer());
        scheduler.abortWhen(() -> !scheduler.reached(Milestone.LOADED)
                && FMLCommonHandler.instance().isDisplayCloseRequested());
        current = this;
    }

    /**
     * @return null before mods load
     */
    public static @Nullable ForgeLifecycle current() {
        return current;
    }

    /**
     * Runs {@code action} on the thread running a pass before each mod's turn, or nothing for null.
     */
    public static void beforeEachUnit(@Nullable Runnable action) {
        beforeUnit = action != null ? action : () -> { };
    }

    /**
     * Binds a handler once. The returned unit rethrows what the handler throws.
     *
     * @param target null for a static method
     */
    public static Consumer<Object> bind(Method method, @Nullable Object target) {
        MethodHandle handle;
        try {
            handle = Index.get().trustedLookup().unreflect(method);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
        MethodHandle bound = Modifier.isStatic(method.getModifiers()) ? handle : handle.bindTo(target);
        return event -> {
            try {
                bound.invoke(event);
            } catch (Throwable t) {
                throw Sneaky.rethrow(t);
            }
        };
    }

    private static RuntimeException forge(ModFailure failure) {
        Throwable cause = failure.getCause();
        RuntimeException out = cause instanceof LoaderException loader
                ? loader
                : new LoaderExceptionModCrash("Caught exception from " + failure.mod().name() + " ("
                                + failure.mod().id() + ")",
                        cause);
        for (Throwable other : failure.getSuppressed()) {
            out.addSuppressed(other);
        }
        return out;
    }

    private static String description(Class<?> event) {
        String name = event.getName();
        return name.substring(name.lastIndexOf('.') + 4, name.length() - 5);
    }

    public ModLifecycle scheduler() {
        return scheduler;
    }

    /**
     * Makes a mod's handler for one FML event a unit on its pass.
     */
    public void handler(ModContainer mod, Class<?> event, Consumer<Object> unit) {
        ModDescriptor descriptor = descriptor(mod);
        for (Milestone<? extends FMLEvent> pass : DERIVED) {
            if (pass.payloadType() == event) {
                scheduler.unit(pass, descriptor, unit);
            }
        }
        if (event == FMLModIdMappingEvent.class) {
            remaps.computeIfAbsent(mod.getModId(), _ -> new CopyOnWriteArrayList<>()).add(unit);
        }
    }

    /**
     * Runs a pass of the launch order on this thread, which owns the shell's field until it returns.
     */
    public <T> void run(Pass<T> pass, @Nullable T payload) {
        Thread previous = dispatcher;
        Object outer = this.payload;
        dispatcher = Thread.currentThread();
        this.payload = payload;
        try {
            // After a failed start the server can be null, and Forge mods still receive the stop event
            if (payload == null && pass.equals(Milestone.SERVER_CLOSED)) {
                scheduler.runRiders(pass);
            } else {
                scheduler.run(pass, payload);
            }
        } catch (ModFailure failure) {
            throw forge(failure);
        } catch (CancellationException e) {
            // A mixin can throw this from the state hook, so rethrow it unless the player closed the window
            if (!FMLCommonHandler.instance().isDisplayCloseRequested()) {
                throw e;
            }
            CleanroomLog.mods().info("The game window is being closed by the player, exiting.");
            FMLCommonHandler.instance().exitJava(0, false);
        } finally {
            this.payload = outer;
            dispatcher = previous;
        }
    }

    /**
     * Runs a pass outside the launch order on the calling thread, which may run it beside other threads.
     */
    public <T> void trigger(Pass<T> pass, @Nullable T payload) {
        try {
            scheduler.run(pass, payload);
        } catch (ModFailure failure) {
            throw forge(failure);
        }
    }

    /**
     * Sends a registry remap to each mod's handlers in load order, then posts {@link RegistryIdsChangedEvent}.
     */
    public void remap(FMLModIdMappingEvent event) {
        Thread previous = dispatcher;
        dispatcher = Thread.currentThread();
        try {
            if (Launch.classLoader instanceof GameLoader loader) {
                loader.pass(++passes);
            }
            for (ModContainer mod : active) {
                List<Consumer<Object>> units = remaps.get(mod.getModId());
                ModDescriptor descriptor = descriptor(mod);
                if (units == null || scheduler.errored(descriptor)) {
                    continue;
                }
                try {
                    turn(descriptor, () -> units.forEach(unit -> unit.accept(event)));
                } catch (Throwable t) {
                    throw errorOccurred(mod, t);
                }
            }
            trigger(Milestone.legacy(FMLModIdMappingEvent.class), event);
            Events.post(new RegistryIdsChangedEvent(event.isFrozen));
        } finally {
            dispatcher = previous;
        }
    }

    /**
     * Gives each mod a reader bus, so its container's {@code @Subscribe} methods become units. A mod whose container
     * takes no bus gets no turns.
     */
    public void buildModList() {
        if (controller != null) {
            controller.distributeStateMessage(FMLLoadEvent.class);
        }
        for (ModContainer mod : ModLoading.mods()) {
            if (mod.registerBus(new ReaderBus(mod), controller)) {
                active.add(mod);
                FMLCommonHandler.instance().addModToResourcePack(mod);
            } else {
                CleanroomLog.mods().debug("Mod {} takes no event bus, so it receives no events", mod.getModId());
            }
        }
    }

    public void sorted(List<ModContainer> mods) {
        active.clear();
        active.addAll(mods);
        containers.clear();
        mods.forEach(mod -> containers.put(mod.getModId(), mod));
        scheduler.order(mods.stream().map(this::descriptor).toList());
    }

    /**
     * The mods that get turns, in load order. {@code ModLoading} sorts it.
     */
    public List<ModContainer> active() {
        return active;
    }

    public ImmutableBiMap<ModContainer, Object> buildModObjectList() {
        ImmutableBiMap.Builder<ModContainer, Object> builder = ImmutableBiMap.builder();
        for (ModContainer mod : active) {
            if (!mod.isImmutable() && mod.getMod() != null) {
                builder.put(mod, mod.getMod());
                for (String pkg : mod.getOwnedPackages()) {
                    if (!packageOwners.containsEntry(pkg, mod)) {
                        packageOwners.put(pkg, mod);
                    }
                }
            }
            if (mod.getMod() == null && !mod.isImmutable() && state() != LoaderState.CONSTRUCTING) {
                throw errorOccurred(mod,
                        new RuntimeException("There is a severe problem with " + mod.getName() + " (" + mod.getModId()
                                        + ") - it appears not to have constructed correctly"));
            }
        }
        return builder.build();
    }

    public BiMap<ModContainer, Object> objects() {
        BiMap<ModContainer, Object> known = objects;
        if (known == null) {
            CleanroomLog.mods()
                    .error("Detected an attempt by a mod {} to perform game activity during mod construction. This "
                                    + "is a serious programming error.",
                            dispatching());
            return buildModObjectList();
        }
        return ImmutableBiMap.copyOf(known);
    }

    /**
     * Forge's exception for a mod's failure, which {@code FMLClientHandler} shows on its error screen.
     */
    public LoaderException errorOccurred(ModContainer mod, Throwable exception) {
        if (exception instanceof LoaderException loader) {
            return loader;
        }
        return new LoaderExceptionModCrash("Caught exception from " + mod.getName() + " (" + mod.getModId() + ")",
                exception);
    }

    public LoaderState state() {
        Pass<?> pass = latest;
        if (pass == null) {
            return LoaderState.LOADING;
        }
        States states = STATES.get(pass);
        return left ? states.after() : states.during();
    }

    /**
     * The last state the mod reached, from the passes it finished.
     */
    public ModState state(ModContainer mod) {
        ModDescriptor descriptor = descriptors.get(mod.getModId());
        if (descriptor == null) {
            return ModState.LOADED;
        }
        if (scheduler.errored(descriptor)) {
            return ModState.ERRORED;
        }
        for (int i = MOD_STATES.size() - 1; i >= 0; i--) {
            if (scheduler.reached(descriptor, MOD_STATES.get(i).getKey())) {
                return MOD_STATES.get(i).getValue();
            }
        }
        return ModState.LOADED;
    }

    /**
     * Forge stays in preinitialization through the early registries, so mods check it in their registry events.
     */
    public void earlyRegistriesFired() {
        left = true;
    }

    public boolean hasReachedState(LoaderState reached) {
        LoaderState state = state();
        return state.ordinal() >= reached.ordinal() && state != LoaderState.ERRORED;
    }

    public void printModStates(StringBuilder out) {
        out.append("\nStates:");
        for (ModState each : ModState.values()) {
            out.append(" '").append(each.getMarker()).append("' = ").append(each);
        }
        Set<String> tampered = new HashSet<>();
        TextTable table = new TextTable(List.of(TextTable.column("State"), TextTable.column("ID"),
                TextTable.column("Version"), TextTable.column("Source")));
        for (ModContainer mod : ModLoading.mods()) {
            table.add(states(mod).stream().map(ModState::getMarker).collect(Collectors.joining()), mod.getModId(),
                    mod.getVersion(), mod.getSource().getName());
            if (mod instanceof FMLModContainer forge
                    && forge.hasExpectedFingerprint()
                    && forge.isFingerprintNotPresent()) {
                tampered.add(forge.getSource().getName());
            }
        }
        out.append("\n\t");
        table.append(out, "\n\t");
        out.append("\n");
        if (!tampered.isEmpty()) {
            out.append("\nPotentially tampered mods:");
            tampered.forEach(name -> out.append("\n\t").append(name));
            out.append("\n");
        }
    }

    /**
     * The mod this thread's turn runs, else the first frame on the stack whose class a mod's source holds.
     */
    public @Nullable ModContainer activeMod() {
        ModContainer mod = slot().mod;
        return mod != null ? mod : fromStack();
    }

    /**
     * The mod this thread's turn runs, without looking at the stack.
     */
    public @Nullable ModContainer dispatching() {
        return slot().mod;
    }

    /**
     * Sets this thread's mod, and the shell's field when called from the thread running a pass.
     */
    public void setActive(@Nullable ModContainer mod) {
        slot().set(mod);
    }

    /**
     * This thread's slot, for callers that read or switch the mod many times in a row.
     */
    public Slot slot() {
        return scoped.isBound() ? scoped.get() : unscoped.get();
    }

    /**
     * Runs {@code action} as {@code mod} in a slot of its own, so a mod set inside never outlives it.
     */
    public void runAs(@Nullable ModContainer mod, Runnable action) {
        boolean mirror = mirrors();
        if (mirror) {
            activeField.accept(mod);
        }
        try {
            ScopedValue.where(scoped, new Slot(mod)).run(action);
        } finally {
            if (mirror) {
                activeField.accept(slot().mod);
            }
        }
    }

    /**
     * Whether this thread owns the shell's field, which Forge's single threaded callers read and write. Outside a
     * pass the thread that started loading owns it.
     */
    public boolean mirrors() {
        return dispatcher == Thread.currentThread();
    }

    /**
     * Asks the index which source holds each frame's class, so no package list is walked.
     */
    public @Nullable ModContainer fromStack() {
        SourceIndex index = SourceIndex.current();
        if (index == null) {
            return null;
        }
        return StackWalker.getInstance().walk(frames -> frames.map(frame -> {
            ModDescriptor owner = index.owner(frame.getClassName().replace('.', '/'));
            return owner == null ? null : ModLoading.named().get(owner.id());
        }).filter(mod -> mod != null).findFirst().orElse(null));
    }

    /**
     * Each package with the mods whose {@link ModContainer#getOwnedPackages} name it, in load order. It fills when
     * {@link #buildModObjectList} runs, and leaves out containers without a mod object, as Forge did.
     */
    public ListMultimap<String, ModContainer> packageOwners() {
        return packageOwners;
    }

    public List<ModContainer> packageOwners(String pkg) {
        return packageOwners.get(pkg);
    }

    private ModDescriptor descriptor(ModContainer mod) {
        return descriptors.computeIfAbsent(mod.getModId(), _ -> ModLoading.descriptor(mod));
    }

    /**
     * Each mod gets its own event, built from the host's payload.
     */
    private <T, E extends FMLEvent> void derive(Milestone<E> pass, Pass<T> host, Function<T, E> event) {
        hosts.put(pass, host);
        scheduler.derive(pass, host, (payload, mod) -> {
            E built = event.apply(payload);
            built.applyModContainer(containers.get(mod.id()));
            return built;
        });
    }

    /**
     * Calls {@code LoadController.distributeStateMessage} before the pass's handlers, for mods that inject there.
     */
    private void distribute(Pass<?> pass) {
        if (controller == null) {
            return;
        }
        if (pass.equals(LaunchPasses.MESSAGES)) {
            controller.distributeStateMessage(IMCEvent.class);
        } else {
            LoaderState sent = STATES.get(pass).sent();
            controller.distributeStateMessage(sent, switch (sent) {
                case CONSTRUCTING -> new Object[] { payload, ModLoading.table(), ModLoading.reverseDependencies() };
                case PREINITIALIZATION ->
                        new Object[] { ModLoading.table(), CleanroomEnvironment.configDirectory().toFile() };
                case SERVER_ABOUT_TO_START, SERVER_STARTING -> new Object[] { payload };
                default -> new Object[0];
            });
        }
        // A mixin may leave its own mod active, which Forge's handlers cleared
        setActive(null);
    }

    private void turn(ModDescriptor mod, Runnable turn) {
        runAs(containers.get(mod.id()), () -> {
            // A turn can run inside another, such as a mod posting a lifecycle event of its own
            String outer = MDC.get("mod");
            MDC.put("mod", mod.id());
            try {
                turn.run();
            } finally {
                if (outer == null) {
                    MDC.remove("mod");
                } else {
                    MDC.put("mod", outer);
                }
            }
        });
    }

    private Set<ModState> states(ModContainer mod) {
        Set<ModState> out = EnumSet.of(ModState.LOADED);
        ModDescriptor descriptor = descriptors.get(mod.getModId());
        if (descriptor != null) {
            MOD_STATES.stream()
                    .filter(entry -> scheduler.reached(descriptor, entry.getKey()))
                    .forEach(entry -> out.add(entry.getValue()));
            if (scheduler.errored(descriptor)) {
                out.add(ModState.ERRORED);
            }
        }
        return out;
    }

    /**
     * @param sent the state Forge sends for the pass, null for the messages, which are sent as an event class
     */
    private record States(LoaderState during, LoaderState after, @Nullable LoaderState sent) { }

    /**
     * Keeps the FML state, the progress bars and the class loader's passes in step with the scheduler.
     */
    private final class Observer implements PassObserver {

        private @Nullable ProgressBar bar;

        @Override
        public void entered(Pass<?> pass) {
            if (STATES.containsKey(pass)) {
                latest = pass;
                left = false;
                // Isolated Forge contexts, such as registry tests, run without a booted loader
                if (Launch.classLoader instanceof GameLoader loader) {
                    loader.pass(++passes);
                }
                distribute(pass);
                if (pass.equals(Milestone.MODS)) {
                    objects = buildModObjectList();
                }
            } else if (DERIVED.contains(pass)) {
                String description = description(pass.payloadType());
                bar = ProgressManager.push(description, scheduler.order().size(), true,
                        LoadingTracker.phaseForEventDescription(description));
            }
        }

        @Override
        public void unitStarted(Pass<?> pass, ModDescriptor mod) {
            beforeUnit.run();
            if (bar != null) {
                bar.step(mod.name());
            }
        }

        @Override
        public void left(Pass<?> pass) {
            if (STATES.containsKey(pass)) {
                left = !pass.equals(Milestone.MODS);
            } else if (bar != null && DERIVED.contains(pass)) {
                ProgressManager.pop(bar);
                bar = null;
            }
        }

        @Override
        public void failed(Pass<?> pass) {
            // Every mod stepped the bar, so it pops whole and the crash screen shows no stale bar
            if (bar != null && DERIVED.contains(pass)) {
                ProgressManager.pop(bar);
                bar = null;
            }
        }

    }

    /**
     * Reads a container's {@code @Subscribe} methods into units on the passes whose events they take. It never posts.
     */
    private final class ReaderBus extends EventBus {

        private final ModContainer mod;
        // Guava keeps one subscriber per object and method, so registering an object again changes nothing
        private final Obj2ObjMap<Object, List<Runnable>> registered = Obj2ObjMap.identity();

        ReaderBus(ModContainer mod) {
            super(mod.getModId());
            this.mod = mod;
        }

        @Override
        public synchronized void register(Object target) {
            if (registered.containsKey(target)) {
                return;
            }
            List<Runnable> removers = new ArrayList<>();
            ModDescriptor descriptor = descriptor(mod);
            // Guava never gave an object the event being posted when it registered
            ModDescriptor turn = scheduler.activeMod();
            Pass<?> posting = turn != null && turn.id().equals(mod.getModId()) ? scheduler.running() : null;
            Set<String> seen = new HashSet<>();
            for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
                for (Method method : type.getDeclaredMethods()) {
                    if (!method.isAnnotationPresent(Subscribe.class)
                            || method.isSynthetic()
                            || method.getParameterCount() != 1
                            || !seen.add(method.getName() + method.getParameterTypes()[0].getName())) {
                        continue;
                    }
                    Class<?> event = method.getParameterTypes()[0];
                    Consumer<Object> unit = bind(method, target);
                    for (Milestone<? extends FMLEvent> pass : DERIVED) {
                        if (event.isAssignableFrom(pass.payloadType()) && !hosts.get(pass).equals(posting)) {
                            removers.add(scheduler.unit(pass, descriptor, unit));
                        }
                    }
                    if (event.isAssignableFrom(FMLModIdMappingEvent.class)) {
                        List<Consumer<Object>> own = remaps.computeIfAbsent(mod.getModId(),
                                _ -> new CopyOnWriteArrayList<>());
                        own.add(unit);
                        removers.add(() -> own.remove(unit));
                    }
                }
            }
            registered.put(target, removers);
        }

        @Override
        public synchronized void unregister(Object target) {
            List<Runnable> removers = registered.remove(target);
            if (removers != null) {
                removers.forEach(Runnable::run);
            }
        }

        @Override
        public void post(Object event) { }

    }

    /**
     * One thread's active mod. A thread outside {@link #runAs} keeps one, and each {@link #runAs} binds a new one.
     * Only the thread that got a slot from {@link #slot()} may use it.
     */
    public final class Slot {

        private @Nullable ModContainer mod;

        private Slot(@Nullable ModContainer mod) {
            this.mod = mod;
        }

        public @Nullable ModContainer mod() {
            return mod;
        }

        /**
         * Sets the mod, and the shell's field when called from the thread running a pass.
         */
        public void set(@Nullable ModContainer mod) {
            this.mod = mod;
            if (mirrors()) {
                activeField.accept(mod);
            }
        }

    }

}
