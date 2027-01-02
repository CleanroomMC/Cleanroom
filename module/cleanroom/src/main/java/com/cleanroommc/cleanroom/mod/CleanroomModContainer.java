/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.mod;

import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Dependency;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.EnabledSide;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Order;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Person;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Presence;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Relation;
import com.cleanroommc.cleanroom.discovery.IndexedSubscribers;
import com.cleanroommc.cleanroom.discovery.ModSource;
import com.cleanroommc.cleanroom.event.EventSubscription;
import com.cleanroommc.cleanroom.event.Events;
import com.cleanroommc.cleanroom.mod.forge.ForgeLifecycle;
import com.cleanroommc.cleanroom.mod.lifecycle.ModLifecycle;
import com.cleanroommc.cleanroom.mod.lifecycle.Zone;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import com.google.common.eventbus.EventBus;
import com.google.gson.JsonElement;
import org.apache.maven.artifact.versioning.ComparableVersion;
import org.jspecify.annotations.Nullable;

import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.event.RegistryEvent;
import net.minecraftforge.fml.common.DummyModContainer;
import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraftforge.fml.common.LoadController;
import net.minecraftforge.fml.common.LoaderException;
import net.minecraftforge.fml.common.ModContainer;
import net.minecraftforge.fml.common.ModMetadata;
import net.minecraftforge.fml.common.event.FMLInterModComms;
import net.minecraftforge.fml.common.event.FMLInterModComms.IMCMessage;
import net.minecraftforge.fml.common.network.NetworkRegistry;
import net.minecraftforge.fml.common.versioning.ArtifactVersion;
import net.minecraftforge.fml.common.versioning.DefaultArtifactVersion;
import net.minecraftforge.fml.common.versioning.InvalidVersionSpecificationException;
import net.minecraftforge.fml.common.versioning.VersionRange;
import net.minecraftforge.fml.relauncher.FMLLaunchHandler;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;
import net.minecraftforge.registries.IForgeRegistry;
import net.minecraftforge.registries.IForgeRegistryEntry;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * A Cleanroom mod or a stratum as Forge sees it, built from its {@link ModDescriptor}.
 */
public final class CleanroomModContainer extends DummyModContainer {

    private static final String SUBSCRIBER = "net.minecraftforge.fml.common.Mod$EventBusSubscriber";

    private final ModDescriptor descriptor;
    private final ModSource source;
    private final ObjSet<Milestone<?>> listened = ObjSet.create();
    private final Obj2ObjMap<Identifier, Milestone<?>> milestones = Obj2ObjMap.create();
    private final Obj2ObjMap<Class<?>, Obj2ObjOrderedMap<ResourceLocation, Registration<?>>> objects = Obj2ObjMap.identity();
    private final List<Consumer<ModMessage>> messages = new ArrayList<>();
    private final List<Runnable> outgoing = new ArrayList<>();
    private final List<Object> entrypoints = new ArrayList<>();

    private @Nullable Function<Peer, @Nullable String> networkCheck;
    // A Function<GuiScreen, GuiScreen>, untyped so a dedicated server never links GuiScreen
    private @Nullable Object configScreen;

    public CleanroomModContainer(ModDescriptor descriptor, ModSource source) {
        super(metadata(descriptor));
        this.descriptor = descriptor;
        this.source = source;
    }

    static ModMetadata metadata(ModDescriptor mod) {
        ModMetadata meta = new ModMetadata();
        meta.modId = mod.id();
        meta.name = mod.name();
        meta.version = mod.version();
        meta.description = mod.about().description() != null
                ? mod.about().description()
                : mod.about().summary() != null ? mod.about().summary() : "";
        meta.url = mod.about().links().getOrDefault("homepage", "");
        meta.updateJSON = mod.about().updates() == null ? "" : mod.about().updates();
        meta.logoFile = mod.about().art().icon() == null ? "" : "/" + mod.about().art().icon();
        meta.authorList = mod.about().authors().stream().map(Person::name).collect(Collectors.toList());
        meta.credits = mod.about().credits() == null ? "" : mod.about().credits();
        meta.screenshots = mod.about().art().screenshots().toArray(String[]::new);
        return meta;
    }

    private static ArtifactVersion artifact(String id, String range) {
        if (range.equals("*")) {
            return new DefaultArtifactVersion(id, true);
        }
        try {
            return new DefaultArtifactVersion(id, VersionRange.createFromVersionSpec(range));
        } catch (InvalidVersionSpecificationException e) {
            // The scan already refused ranges Maven can't read
            throw new IllegalStateException(e);
        }
    }

    private static String name(Side side) {
        return side == Side.CLIENT ? "client" : "server";
    }

    /**
     * A function message whose class can't be constructed arrives as its class name, which Forge has logged.
     */
    private static Object value(IMCMessage message) {
        Optional<Function<Object, Object>> function = message.getFunctionValue(Object.class, Object.class);
        return function.isPresent() ? function.get() : message.value();
    }

    private static ModLifecycle lifecycle() {
        return Objects.requireNonNull(ForgeLifecycle.current()).scheduler();
    }

    public ModDescriptor descriptor() {
        return descriptor;
    }

    @Override
    public File getSource() {
        return source.file();
    }

    @Override
    public File getResource() {
        return source.resources();
    }

    @Override
    public Set<ArtifactVersion> getRequirements() {
        Set<ArtifactVersion> out = new HashSet<>();
        for (Dependency dependency : applicable()) {
            if (dependency.relation() == Relation.REQUIRES) {
                out.add(artifact(dependency.id(), dependency.range()));
            }
        }
        return out;
    }

    @Override
    public List<ArtifactVersion> getDependencies() {
        return ordered(Order.AFTER, descriptor.relations().after());
    }

    @Override
    public List<ArtifactVersion> getDependants() {
        return ordered(Order.BEFORE, descriptor.relations().before());
    }

    @Override
    public String getSortingRules() {
        List<String> rules = new ArrayList<>();
        for (Dependency dependency : applicable()) {
            if (dependency.relation() != Relation.CONFLICTS) {
                String order = dependency.order() == Order.NONE ? "" : dependency.order().name().toLowerCase();
                rules.add((dependency.relation() == Relation.REQUIRES ? order.isEmpty() ? "required" : "required-" : "")
                                + order + ":" + dependency.id()
                                + (dependency.range().equals("*") ? "" : "@" + dependency.range()));
            }
        }
        descriptor.relations().before().forEach(id -> rules.add("before:" + id));
        descriptor.relations().after().forEach(id -> rules.add("after:" + id));
        return String.join(";", rules);
    }

    /**
     * The {@link Mod}, else the side's entrypoint. A stratum or a mod with no entrypoint answers with this container,
     * because Forge takes a mod without an instance as one that failed to construct.
     */
    @Override
    public Object getMod() {
        return entrypoints.isEmpty() ? this : entrypoints.getFirst();
    }

    @Override
    public boolean matches(Object mod) {
        return mod == this || entrypoints.contains(mod);
    }

    /**
     * Setup, Forge's construction work and message delivery become this mod's units.
     */
    @Override
    public boolean registerBus(EventBus bus, LoadController controller) {
        ModLifecycle lifecycle = lifecycle();
        lifecycle.unit(LaunchPasses.SETUP, descriptor, loader -> setup(loader,
                        FMLCommonHandler.instance().getSide().isClient()));
        lifecycle.unit(ForgeLifecycle.CONSTRUCT, descriptor, _ -> NetworkRegistry.INSTANCE.register(this,
                        this::compatible));
        lifecycle.unit(ForgeLifecycle.IMC, descriptor, imc -> {
            if (!messages.isEmpty()) {
                for (IMCMessage message : imc.getMessages()) {
                    ModMessage received = new ModMessage(message.getSender(), message.key, value(message));
                    messages.forEach(listener -> listener.accept(received));
                }
            }
        });
        return true;
    }

    @Override
    public Map<String, String> getCustomModProperties() {
        Map<String, String> out = new HashMap<>();
        for (Map.Entry<String, JsonElement> entry : descriptor.custom().entrySet()) {
            JsonElement value = entry.getValue();
            out.put(entry.getKey(), value.isJsonPrimitive() ? value.getAsString() : value.toString());
        }
        return out;
    }

    @Override
    public Class<?> getCustomResourcePackClass() {
        try {
            return Class.forName(getSource().isDirectory()
                            ? "net.minecraftforge.fml.client.FMLFolderResourcePack"
                            : "net.minecraftforge.fml.client.FMLFileResourcePack",
                    true, getClass().getClassLoader());
        } catch (ClassNotFoundException e) {
            return null;
        }
    }

    @Override
    public Map<String, String> getSharedModDescriptor() {
        Map<String, String> out = new HashMap<>();
        out.put("modsystem", "Cleanroom");
        out.put("id", getModId());
        out.put("version", getDisplayVersion());
        out.put("name", getName());
        out.put("url", getMetadata().url);
        out.put("authors", getMetadata().getAuthorList());
        out.put("description", getMetadata().description);
        return out;
    }

    @Override
    public Disableable canBeDisabled() {
        return Disableable.RESTART;
    }

    @Override
    public List<String> getOwnedPackages() {
        return source.packages();
    }

    @Override
    public URL getUpdateUrl() {
        try {
            return descriptor.about().updates() == null ? null : URI.create(descriptor.about().updates()).toURL();
        } catch (MalformedURLException | IllegalArgumentException e) {
            return null;
        }
    }

    @Override
    public String toString() {
        return (descriptor.stratum() ? "Stratum:" : "CleanroomMod:") + getModId() + "{" + getVersion() + "}";
    }

    /**
     * Raw, so every registry's event arrives here.
     */
    @SuppressWarnings({ "rawtypes", "unchecked" })
    void registerObjects(RegistryEvent.Register event) {
        for (Registration<?> registration : objects.asMap()
                .getOrDefault(event.getGenericType(), Obj2ObjOrderedMap.of())
                .asMap()
                .values()) {
            registration.register(event.getRegistry());
        }
    }

    /**
     * The conflicts that hold against the mods present, each as a sentence.
     *
     * @param versions every loaded mod's version by id
     * @param standIns the mod behind each id that only a {@code provides} answers to
     */
    List<String> conflicts(Obj2ObjMap<String, ArtifactVersion> versions, Obj2ObjMap<String, ModContainer> standIns) {
        List<String> out = new ArrayList<>();
        for (Dependency dependency : applicable()) {
            ArtifactVersion present = versions.get(dependency.id());
            if (dependency.relation() == Relation.CONFLICTS
                    && present != null
                    && standIns.get(dependency.id()) != this
                    && artifact(dependency.id(), dependency.range()).containsVersion(present)) {
                out.add(getName() + " (" + getModId() + ") conflicts with " + dependency.id() + " "
                                + present.getVersionString()
                                + (dependency.range().equals("*") ? "" : ", versions " + dependency.range())
                                + (dependency.reason() == null ? "" : ". " + dependency.reason())
                                + (dependency.link() == null ? "" : " See " + dependency.link()));
            }
        }
        return out;
    }

    /**
     * Constructs the side's entrypoints and runs their {@code setup}.
     */
    void setup(ClassLoader loader, boolean client) {
        IndexedSubscribers.discover(this, loader, client ? Side.CLIENT : Side.SERVER);
        ModDescriptor.Entrypoints declared = descriptor.code().entrypoints();
        if (declared.mod() != null) {
            enter(declared.mod(), Mod.class, loader, new ModSetupImpl<>(this), Mod::setup);
        }
        if (client && declared.client() != null) {
            ClientEntry.setup(this, declared.client(), loader);
        }
        if (!client && declared.server() != null) {
            setupServer(declared.server(), loader);
        }
        // Added last, so the values see what the mod's own listeners did
        if (!outgoing.isEmpty()) {
            lifecycle().unit(Milestone.OBJECTS, descriptor, _ -> outgoing.forEach(Runnable::run));
        }
    }

    <T, S extends ModSetupImpl<?>> void enter(String className, Class<T> type, ClassLoader loader, S setup,
            BiConsumer<T, S> run) {
        T entrypoint = instance(className, type, loader);
        entrypoints.add(entrypoint);
        try (setup) {
            run.accept(entrypoint, setup);
        }
    }

    <T> void listen(Milestone<T> milestone, Consumer<? super T> listener) {
        listened.add(milestone);
        lifecycle().unit(milestone, descriptor, listener);
    }

    void amend(Zone zone, Runnable amender) {
        Objects.requireNonNull(zone, "zone");
        Objects.requireNonNull(amender, "amender");
        lifecycle().unit(LaunchPasses.LATE_AMEND, descriptor, _ -> {
            try {
                amender.run();
            } catch (RuntimeException e) {
                throw new IllegalStateException("Mod '" + getModId() + "' failed to amend " + zone, e);
            }
        });
    }

    <T> Milestone.Trigger<T> declare(String path, Class<T> payloadType) {
        Identifier id = new Identifier(getModId(), path);
        Milestone<T> milestone = Milestone.mod(id, payloadType);
        if (milestones.putIfAbsent(id, milestone) != null) {
            throw new IllegalArgumentException("Mod '" + getModId() + "' declared milestone '" + path + "' twice");
        }
        return new Milestone.Trigger<>(milestone);
    }

    void collectMilestones(Map<Identifier, Milestone<?>> declarations) {
        declarations.putAll(milestones.asMap());
    }

    void validateMilestones(Map<Identifier, Milestone<?>> declarations) {
        for (Milestone<?> listened : this.listened) {
            Identifier id = listened.id();
            Milestone<?> declared = id == null ? null : declarations.get(id);
            if (declared != null && !declared.equals(listened)) {
                throw new IllegalArgumentException("Mod '" + getModId() + "' listens to " + id + " with "
                                + listened.payloadType().getName() + ", but its declared payload is "
                                + declared.payloadType().getName());
            }
        }
    }

    <T extends IForgeRegistryEntry<T>> Supplier<T> register(Class<T> type, String name, Supplier<? extends T> object) {
        if (objects.isEmpty()) {
            Events.on(RegistryEvent.Register.class)
                    .in(EventSubscription.Group.defaultGroup(this))
                    .listen(this::registerObjects);
        }
        ResourceLocation id = new ResourceLocation(getModId(), name);
        Registration<T> registration = new Registration<>(id, object);
        if (objects.computeIfAbsent(type, _ -> Obj2ObjMap.linked()).putIfAbsent(id, registration) != null) {
            throw new IllegalArgumentException("Mod '" + getModId() + "' registered " + type.getSimpleName() + " '"
                            + name + "' twice");
        }
        return registration;
    }

    void networkCheck(Function<Peer, @Nullable String> check) {
        if (networkCheck != null) {
            throw new IllegalStateException("Mod '" + getModId() + "' already set its network check");
        }
        this.networkCheck = check;
    }

    void communicate(Consumer<ModMessage> listener) {
        messages.add(listener);
    }

    void communicate(String mod, String key, Supplier<?> value) {
        Objects.requireNonNull(mod, "mod");
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(value, "value");
        outgoing.add(() -> {
            ModContainer target = ModLoading.container(mod);
            if (target == null) {
                return;
            }
            Object sent = Objects.requireNonNull(value.get(),
                    () -> "Mod '" + getModId() + "' sent '" + key + "' to '" + mod + "' without a value");
            if (!(target instanceof CleanroomModContainer)
                    && !(sent instanceof String
                            || sent instanceof ItemStack
                            || sent instanceof ResourceLocation
                            || sent instanceof NBTTagCompound
                            || sent instanceof Function<?, ?>)) {
                throw new IllegalArgumentException("Mod '" + getModId() + "' sent '" + key + "' to the Forge mod '"
                                + mod + "' as " + sent.getClass().getName()
                                + ". Forge mods only take a String, ItemStack, "
                                + "ResourceLocation, NBTTagCompound or Function");
            }
            FMLInterModComms.enqueue(this, target, key, sent);
        });
    }

    void configScreen(Object screen) {
        if (configScreen != null) {
            throw new IllegalStateException("Mod '" + getModId() + "' already set its config screen");
        }
        this.configScreen = screen;
    }

    @Nullable
    Object configScreen() {
        return configScreen;
    }

    /**
     * @return null when this mod accepts the peer, else why it doesn't
     */
    @Nullable
    String compatible(Map<String, String> remote, Side side) {
        if (networkCheck != null) {
            return networkCheck.apply(new Peer(remote, side == Side.CLIENT));
        }
        Presence presence = descriptor.compatibility().network().on(side == Side.CLIENT);
        String theirs = remote.get(getModId());
        String since = descriptor.compatibility().networkSince();
        String problem = theirs == null
                ? getName() + " " + getVersion() + " is missing on the " + name(side)
                : (since == null
                        ? theirs.equals(getVersion())
                        : new ComparableVersion(theirs).compareTo(new ComparableVersion(since)) >= 0)
                        ? null
                        : getName() + " " + getVersion() + " needs "
                                + (since == null ? "the same version" : "version " + since + " or newer") + " on the "
                                + name(side) + ", which has " + theirs;
        // An empty list is Forge asking whether a vanilla peer would pass, which is no connection
        if (problem != null && presence == Presence.RECOMMENDED && !remote.isEmpty()) {
            CleanroomLog.mods().warn("{}. The mod recommends it, so the connection goes ahead", problem);
        }
        return presence == Presence.REQUIRED ? problem : null;
    }

    /**
     * A Kotlin or Scala {@code object} is used as it is, and any other class is constructed.
     */
    <T> T instance(String internalName, Class<T> type, ClassLoader loader) {
        String name = internalName.replace('/', '.');
        try {
            Class<?> found = Class.forName(name, true, loader);
            for (String singleton : List.of("INSTANCE", "MODULE$")) {
                try {
                    Field field = found.getField(singleton);
                    if (Modifier.isStatic(field.getModifiers()) && type.isInstance(field.get(null))) {
                        return type.cast(field.get(null));
                    }
                } catch (NoSuchFieldException ignored) {
                    // No object of this kind
                }
            }
            return type.cast(found.getConstructor().newInstance());
        } catch (NoSuchMethodException e) {
            throw new LoaderException(name + " of mod '" + getModId()
                            + "' needs a public constructor with no arguments",
                    e);
        } catch (ReflectiveOperationException | LinkageError e) {
            throw new LoaderException("Could not construct " + name + " of mod '" + getModId() + "'", e);
        }
    }

    @SideOnly(Side.SERVER)
    private void setupServer(String className, ClassLoader loader) {
        enter(className, ServerMod.class, loader, new ModSetupImpl<>(this), ServerMod::setup);
    }

    private List<Dependency> applicable() {
        boolean client = FMLLaunchHandler.side().isClient();
        return descriptor.relations()
                .dependencies()
                .stream()
                .filter(dependency -> dependency.side() == EnabledSide.BOTH
                        || dependency.side() == (client ? EnabledSide.CLIENT : EnabledSide.SERVER))
                .toList();
    }

    private List<ArtifactVersion> ordered(Order order, List<String> orderOnly) {
        List<ArtifactVersion> out = new ArrayList<>();
        for (Dependency dependency : applicable()) {
            if (dependency.order() == order) {
                out.add(artifact(dependency.id(), dependency.range()));
            }
        }
        orderOnly.forEach(id -> out.add(new DefaultArtifactVersion(id, true)));
        return out;
    }

    private static final class Registration<T extends IForgeRegistryEntry<T>> implements Supplier<T> {

        private final ResourceLocation id;
        private final Supplier<? extends T> factory;

        private volatile @Nullable T value;

        Registration(ResourceLocation id, Supplier<? extends T> factory) {
            this.id = id;
            this.factory = factory;
        }

        @Override
        public T get() {
            T registered = value;
            if (registered == null) {
                throw new IllegalStateException("Registry entry '" + id + "' has not been registered yet");
            }
            return registered;
        }

        synchronized void register(IForgeRegistry<T> registry) {
            if (value != null) {
                return;
            }
            T object = factory.get();
            ResourceLocation existing = object.getRegistryName();
            if (existing == null) {
                object.setRegistryName(id);
            } else if (!id.equals(existing)) {
                throw new IllegalArgumentException("Registry entry '" + id + "' is already named '" + existing + "'");
            }
            registry.register(object);
            value = object;
        }

    }

}
