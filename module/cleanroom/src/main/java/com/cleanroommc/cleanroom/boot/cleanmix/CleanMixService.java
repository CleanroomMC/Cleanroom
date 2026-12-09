/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.cleanmix;

import com.cleanroommc.cleanroom.boot.GameLoader;
import com.cleanroommc.cleanroom.boot.bedrock.ClassInfo;
import com.cleanroommc.cleanroom.boot.bedrock.Facets;
import com.cleanroommc.cleanroom.boot.bedrock.SourceScan;
import com.cleanroommc.cleanroom.cache.Instance;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.set.objs.ObjSet;
import zone.rong.imaginebreaker.Index;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.launch.platform.container.ContainerHandleURI;
import org.spongepowered.asm.launch.platform.container.IContainerHandle;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.service.IClassBytecodeProvider;
import org.spongepowered.asm.service.IClassProvider;
import org.spongepowered.asm.service.IClassTracker;
import org.spongepowered.asm.service.ITransformer;
import org.spongepowered.asm.service.ITransformerProvider;
import org.spongepowered.asm.service.clean.ClassMetadata;
import org.spongepowered.asm.service.clean.InternSource;
import org.spongepowered.asm.service.mojang.AbstractMixinServiceLaunchWrapper;
import org.spongepowered.asm.service.mojang.LegacyTransformerHandle;
import org.spongepowered.asm.service.mojang.MixinAuditFile;
import org.spongepowered.asm.transformers.MixinClassReader;

import net.minecraft.launchwrapper.IClassTransformer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.instrument.Instrumentation;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.UnaryOperator;

public class CleanMixService extends AbstractMixinServiceLaunchWrapper implements IClassProvider,
        IClassBytecodeProvider, ITransformerProvider, IClassTracker {

    private static final ObjSet<String> INTERNED = ObjSet.concurrentWeak();

    private static volatile GameLoader loader;
    private static volatile String side;
    private static volatile Function<URI, String> sourceIds = _ -> null;

    private boolean initialized;

    /**
     * Called by the boot before Mixin starts.
     */
    public static void setup(GameLoader loader, boolean client) {
        CleanMixService.loader = loader;
        CleanMixService.side = client ? "CLIENT" : "SERVER";
    }

    /**
     * @param resolver a mod id for a source's file URI, or null when no mod declares it
     */
    public static void resolveSourceIds(Function<URI, String> resolver) {
        sourceIds = resolver;
    }

    public void transitionToInit() {
        this.phaseTransitioner.accept(MixinEnvironment.Phase.INIT);
    }

    @Override
    public String getName() {
        return "CleanMix";
    }

    @Override
    public String getSideName() {
        return side;
    }

    @Override
    public MixinEnvironment.CompatibilityLevel getMaxCompatibilityLevel() {
        return MixinEnvironment.CompatibilityLevel.JAVA_25;
    }

    @Override
    public void init() {
        if (!this.initialized) {
            this.initialized = true;
            super.init();
        }
    }

    @Override
    public Collection<IContainerHandle> getMixinContainers() {
        List<IContainerHandle> out = new ArrayList<>();
        for (SourceScan scan : loader.index().sources()) {
            Obj2ObjMap<String, String> manifest = scan.manifest();
            Facets.MixinContainer container = scan.facet(Facets.MIXIN_CONTAINER);
            if (container != null && !loader.index().mods().skipped(scan.source())) {
                out.add(new ContainerHandleURI(scan.source().path().toUri()) {

                    // A mod.json declares its configs in the descriptor, which has no manifest attribute
                    @Override
                    public String getAttribute(String name) {
                        return switch (name) {
                            case "MixinConfigs" ->
                                    container.configs().isEmpty() ? null : String.join(",", container.configs());
                            case "MixinConnector" -> container.connector();
                            default -> manifest.get(name);
                        };
                    }

                });
            }
        }
        return out;
    }

    @Override
    public IClassProvider getClassProvider() {
        return this;
    }

    @Override
    public IClassBytecodeProvider getBytecodeProvider() {
        return this;
    }

    @Override
    public ITransformerProvider getTransformerProvider() {
        return this;
    }

    @Override
    public IClassTracker getClassTracker() {
        return this;
    }

    @Override
    @Deprecated
    public URL[] getClassPath() {
        return loader.getURLs();
    }

    @Override
    public Class<?> findClass(String name) throws ClassNotFoundException {
        return Class.forName(name, false, loader);
    }

    @Override
    public Class<?> findClass(String name, boolean initialize) throws ClassNotFoundException {
        return Class.forName(name, initialize, loader);
    }

    /**
     * The hot swap agent, handed the instrumentation of the copy {@code -javaagent} started. That copy is defined by the
     * built-in app loader whenever this loader isn't the system class loader.
     */
    @Override
    public Class<?> findAgentClass(String name, boolean initialize) throws ClassNotFoundException {
        Class<?> agent = Class.forName(name, initialize, CleanMixService.class.getClassLoader());
        Class<?> started;
        try {
            started = Class.forName(name, false, ClassLoader.getSystemClassLoader());
        } catch (ClassNotFoundException e) {
            return agent;
        }
        if (started != agent) {
            try {
                MethodHandles.Lookup lookup = Index.get().trustedLookup();
                Object instrumentation = lookup.findStaticVarHandle(started, "instrumentation", Instrumentation.class)
                        .get();
                if (instrumentation != null) {
                    lookup.findStatic(agent, "init", MethodType.methodType(void.class, Instrumentation.class))
                            .invoke(instrumentation);
                }
            } catch (Throwable t) {
                throw new IllegalStateException("Could not hand the hot swap agent its instrumentation", t);
            }
        }
        return agent;
    }

    /**
     * The instance's class inputs as a UUID, so the names Mixin generates stay the same while those inputs do.
     */
    @Override
    public String getMixinSessionId() {
        String signature = Instance.current().signature(List.of(Instance.CLEANROOM, Instance.MODS, Instance.CLASSES));
        return UUID.nameUUIDFromBytes(signature.getBytes(StandardCharsets.UTF_8)).toString();
    }

    /**
     * Runs the game loader's whole pipeline, so the steps around Mixin's and the ClassFile stage apply to the redefined
     * class too. Mixin only ever gets bytes from before it ran.
     */
    @Override
    public byte[] redefineClass(String name, byte[] bytes) {
        String stored = loader.untransformName(name);
        try {
            byte[] input = bytes != null ? bytes : loader.getClassBytes(stored);
            return input == null ? null : loader.runTransformers(stored, name, input);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public ClassNode getClassNode(String name) throws ClassNotFoundException {
        return getClassNode(name, true, ClassReader.EXPAND_FRAMES);
    }

    @Override
    public ClassNode getClassNode(String name, boolean runTransformers) throws ClassNotFoundException {
        return getClassNode(name, runTransformers, ClassReader.EXPAND_FRAMES);
    }

    /**
     * Reads what the game loader would load, so Mixin never sees a shadowed copy of a class.
     */
    @Override
    public ClassNode getClassNode(String name, boolean runTransformers, int readerFlags) throws ClassNotFoundException {
        ClassNode node = new ClassNode();
        getClassReader(name, runTransformers).accept(node, readerFlags);
        return node;
    }

    public ClassReader getClassReader(String name, boolean runTransformers) throws ClassNotFoundException {
        String internal = name.replace('.', '/');
        byte[] bytes;
        try {
            bytes = runTransformers ? loader.read(internal) : loader.getAnyClassBytes(internal);
        } catch (IOException e) {
            throw new ClassNotFoundException(name, e);
        }
        if (bytes == null) {
            throw new ClassNotFoundException(name.replace('/', '.'));
        }
        return new MixinClassReader(bytes, internal);
    }

    /**
     * The shape the game loader recorded when it last defined or read the class, so Mixin skips reading it again.
     */
    @Override
    public ClassMetadata getClassMetadata(String name) {
        ClassInfo info = loader.shape(name);
        if (info == null) {
            return null;
        }
        ClassInfo.InnerClass self = info.innerClasses()
                .stream()
                .filter(inner -> inner.internalName().equals(info.internalName()))
                .findFirst()
                .orElse(null);
        return new ClassMetadata(info.internalName(), info.header().access(), info.header().superName(),
                info.header().interfaces(), info.signature(), info.enclosingClass(), self == null ? -1 : self.access(),
                self == null ? null : self.outer(), null, info.nestHost(), info.nestMembers());
    }

    @Override
    public UnaryOperator<String> getStringInterner(InternSource source) {
        return INTERNED::addOrGet;
    }

    public boolean isMixinInput(String name, byte[] bytes) {
        return loader.isMixinInput(name, bytes);
    }

    @Override
    public Collection<ITransformer> getTransformers() {
        List<ITransformer> out = new ArrayList<>();
        for (IClassTransformer transformer : loader.getTransformers()) {
            out.add(transformer instanceof ITransformer known ? known : new LegacyTransformerHandle(transformer));
        }
        return out;
    }

    /**
     * Empty, because Mixin's reads run the game loader's byte steps through {@link GameLoader#read}.
     */
    @Override
    public Collection<ITransformer> getDelegatedTransformers() {
        return List.of();
    }

    @Override
    public void addTransformerExclusion(String name) { }

    /**
     * A no-op, because the game loader remembers no failed lookups.
     */
    @Override
    public void registerInvalidClass(String name) { }

    /**
     * Mixin asks this about a mixin's targets, as it prepares the mixin.
     */
    @Override
    public boolean isClassLoaded(String name) {
        // A mod may write a target with slashes, which no loaded class answers to
        if (loader.isClassLoaded(name.replace('/', '.'))) {
            loader.loadedTooEarly(name);
        }
        return loader.isClassLoaded(name);
    }

    @Override
    public String getClassRestrictions(String className) {
        if (loader.isClassLoaderExcluded(className)) {
            return "PACKAGE_CLASSLOADER_EXCLUSION";
        }
        return loader.isExcluded(className) ? "PACKAGE_TRANSFORMER_EXCLUSION" : "";
    }

    /**
     * Mixin means MCP names here. It remaps refmaps and adds an SRG to MCP remapper when this holds.
     */
    @Override
    protected boolean isDevelopment() {
        return loader.index().deobfuscated();
    }

    @Override
    protected MixinAuditFile createAuditLog() {
        return new MixinAuditFile("cleanmix.log", "cleanmix.auditTrail");
    }

    @Override
    protected String resolveSourceId(URI source) {
        return "file".equals(source.getScheme()) ? sourceIds.apply(source) : null;
    }

}
