/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.compatibility.client;

import com.cleanroommc.cleanroom.boot.util.Parallelism;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.vectra.api.map.objs.Obj2BooleanMap;
import com.cleanroommc.vectra.api.queue.objs.ObjSequence;
import zone.rong.imaginebreaker.Index;
import zone.rong.imaginebreaker.api.ImagineBreaker;

import net.minecraft.client.renderer.block.model.IBakedModel;
import net.minecraft.client.renderer.block.model.ModelBlock;
import net.minecraft.client.renderer.block.model.ModelResourceLocation;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.registry.IRegistry;
import net.minecraftforge.client.event.ModelBakeEvent;
import net.minecraftforge.client.model.IModel;
import net.minecraftforge.client.model.ModelLoader;
import net.minecraftforge.client.model.ModelLoaderRegistry;

import java.io.IOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * CTM's {@code ModelBakeEvent} handler, with its search run on several threads. CTM wraps every model whose textures, or
 * the textures of its parents and dependencies, carry CTM metadata, and bakes the wrapper again. Its wrapper isn't
 * thread-safe, so the calling thread wraps the models found one by one.
 */
public final class ConnectedTextures {

    private static final ImagineBreaker IB = Index.get();

    private ConnectedTextures() { }

    /**
     * Wraps the models CTM's {@code TextureMetadataHandler.onModelBake} wraps, deciding in parallel which those are.
     */
    public static void onModelBake(Object handler, ModelBakeEvent event) throws Throwable {
        Ctm ctm = new Ctm(handler);
        Map<ModelResourceLocation, IModel> stateModels = event.getModelLoader().stateModels();
        IRegistry<ModelResourceLocation, IBakedModel> registry = event.getModelRegistry();
        List<ModelResourceLocation> locations = new ArrayList<>();
        List<IModel> roots = new ArrayList<>();
        for (ModelResourceLocation location : registry.getKeys()) {
            IModel root = stateModels.get(location);
            if (root != null && !ctm.wrapper.isInstance(root) && !ctm.parsed.contains(location)) {
                locations.add(location);
                roots.add(root);
            }
        }
        int count = locations.size();
        boolean[] wraps = new boolean[count];
        Obj2BooleanMap<ResourceLocation> metadata = Obj2BooleanMap.concurrent();
        AtomicInteger next = new AtomicInteger();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Runnable work = () -> {
            for (int i; failure.get() == null && (i = next.getAndIncrement()) < count;) {
                ModelResourceLocation location = locations.get(i);
                try {
                    wraps[i] = ctm.wrapped.getOrDefault(location, false)
                            || ctm.hasMetadata(location, roots.get(i), metadata);
                } catch (Throwable t) {
                    failure.compareAndSet(null, t);
                }
            }
        };
        int threads = Parallelism.serial() ? 1 : Math.clamp(count / 64, 1, Parallelism.threads());
        try (ExecutorService workers = Parallelism.pool("cleanroom-strata-ctm", threads)) {
            for (int i = 1; i < threads; i++) {
                workers.execute(work);
            }
            work.run();
        }
        if (failure.get() != null) {
            throw failure.get();
        }
        for (int i = 0; i < count; i++) {
            ModelResourceLocation location = locations.get(i);
            if (wraps[i]) {
                // CTM reads a missing location as false
                ctm.wrapped.put(location, true);
                try {
                    registry.putObject(location, ctm.wrap(roots.get(i), registry.getObject(location)));
                } catch (IOException e) {
                    CleanroomLog.strata().error("CTM could not wrap model {}", location, e);
                }
            }
        }
    }

    /**
     * The parts of CTM the handler reads, found from the handler's class.
     */
    private static final class Ctm {

        final Object handler;
        final Class<?> wrapper;
        final Set<?> parsed;
        final Map<ResourceLocation, Boolean> wrapped;
        final MethodHandle wrap;
        final MethodHandle metadata;
        final MethodHandle absolute;

        @SuppressWarnings("unchecked")
        Ctm(Object handler) throws ReflectiveOperationException {
            this.handler = handler;
            ClassLoader loader = handler.getClass().getClassLoader();
            MethodHandles.Lookup lookup = IB.trustedLookup();
            wrapper = type("team.chisel.ctm.api.model.IModelCTM", loader);
            parsed = (Set<?>) type("team.chisel.ctm.client.model.parsing.ModelLoaderCTM", loader)
                    .getField("parsedLocations")
                    .get(null);
            wrapped = (Map<ResourceLocation, Boolean>) IB.get(handler, IB.declaredField(handler.getClass(),
                            "wrappedModels"));
            wrap = lookup.findVirtual(handler.getClass(), "wrap", MethodType.methodType(IBakedModel.class, IModel.class,
                            IBakedModel.class));
            Class<?> resources = type("team.chisel.ctm.client.util.ResourceUtil", loader);
            Class<?> section = type("team.chisel.ctm.client.texture.IMetadataSectionCTM", loader);
            metadata = lookup.findStatic(resources, "getMetadata", MethodType.methodType(section,
                            ResourceLocation.class));
            absolute = lookup.findStatic(resources, "spriteToAbsolute", MethodType.methodType(ResourceLocation.class,
                            ResourceLocation.class));
        }

        private static Class<?> type(String name, ClassLoader loader) {
            try {
                return Class.forName(name, false, loader);
            } catch (ClassNotFoundException e) {
                throw new IllegalStateException(e);
            }
        }

        IBakedModel wrap(IModel model, IBakedModel baked) throws Throwable {
            return (IBakedModel) wrap.invoke(handler, model, baked);
        }

        /**
         * Whether a texture of {@code root}, its vanilla parents or any model it depends on has CTM metadata.
         */
        boolean hasMetadata(ModelResourceLocation location, IModel root, Obj2BooleanMap<ResourceLocation> known)
                throws Throwable {
            ObjSequence<ResourceLocation> pending = ObjSequence.create();
            Set<ResourceLocation> seen = new HashSet<>();
            pending.addFirst(location);
            seen.add(location);
            while (!pending.isEmpty()) {
                ResourceLocation dependency = pending.removeFirst();
                IModel model;
                try {
                    model = dependency == location ? root : ModelLoaderRegistry.getModel(dependency);
                } catch (Exception e) {
                    continue;
                }
                Set<ResourceLocation> textures = new HashSet<>(model.getTextures());
                Set<ResourceLocation> dependencies = new HashSet<>(model.getDependencies());
                ModelBlock block = ModelLoader.vanillaModel(model);
                Collection<IModel> parts = ModelLoader.parts(model);
                if (block != null) {
                    for (ModelBlock parent = block.parent; parent != null; parent = parent.parent) {
                        for (String texture : parent.textures.values()) {
                            if (!texture.startsWith("#")) {
                                textures.add(new ResourceLocation(texture));
                            }
                        }
                    }
                } else if (parts != null) {
                    textures.clear();
                    for (IModel part : parts) {
                        textures.addAll(part.getTextures());
                        dependencies.addAll(part.getDependencies());
                    }
                }
                for (ResourceLocation texture : textures) {
                    if (known.computeIfAbsent(texture, this::metadata)) {
                        return true;
                    }
                }
                for (ResourceLocation next : dependencies) {
                    if (seen.add(next)) {
                        pending.addFirst(next);
                    }
                }
            }
            return false;
        }

        private boolean metadata(ResourceLocation texture) {
            try {
                return metadata.invoke((ResourceLocation) absolute.invoke(texture)) != null;
            } catch (IOException e) {
                return false;
            } catch (RuntimeException | Error e) {
                throw e;
            } catch (Throwable t) {
                throw new RuntimeException(t);
            }
        }

    }

}
