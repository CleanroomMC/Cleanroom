/*
 * Minecraft Forge
 * Copyright (c) 2016-2020.
 *
 * This library is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Lesser General Public
 * License as published by the Free Software Foundation version 2.1
 * of the License.
 *
 * This library is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 * Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public
 * License along with this library; if not, write to the Free Software
 * Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston, MA  02110-1301  USA
 */

package net.minecraftforge.client.model;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BlockModelShapes;
import net.minecraft.client.renderer.ItemMeshDefinition;
import net.minecraft.client.renderer.ItemModelMesher;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.BlockPart;
import net.minecraft.client.renderer.block.model.BlockPartFace;
import net.minecraft.client.renderer.block.model.BlockPartRotation;
import net.minecraft.client.renderer.block.model.BuiltInModel;
import net.minecraft.client.renderer.block.model.IBakedModel;
import net.minecraft.client.renderer.block.model.ItemCameraTransforms;
import net.minecraft.client.renderer.block.model.ItemCameraTransforms.TransformType;
import net.minecraft.client.renderer.block.model.ItemModelGenerator;
import net.minecraft.client.renderer.block.model.ItemOverrideList;
import net.minecraft.client.renderer.block.model.ModelBakery;
import net.minecraft.client.renderer.block.model.ModelBlock;
import net.minecraft.client.renderer.block.model.ModelBlockDefinition;
import net.minecraft.client.renderer.block.model.ModelBlockDefinition.MissingVariantException;
import net.minecraft.client.renderer.block.model.ModelResourceLocation;
import net.minecraft.client.renderer.block.model.MultipartBakedModel;
import net.minecraft.client.renderer.block.model.SimpleBakedModel;
import net.minecraft.client.renderer.block.model.Variant;
import net.minecraft.client.renderer.block.model.VariantList;
import net.minecraft.client.renderer.block.model.WeightedBakedModel;
import net.minecraft.client.renderer.block.model.multipart.Multipart;
import net.minecraft.client.renderer.block.model.multipart.Selector;
import net.minecraft.client.renderer.block.statemap.BlockStateMapper;
import net.minecraft.client.renderer.block.statemap.IStateMapper;
import net.minecraft.client.renderer.block.statemap.StateMap;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.client.renderer.vertex.VertexFormat;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.item.Item;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.registry.IRegistry;
import net.minecraftforge.client.model.animation.AnimationItemOverrideList;
import net.minecraftforge.client.model.animation.ModelBlockAnimation;
import net.minecraftforge.common.model.IModelState;
import net.minecraftforge.common.model.Models;
import net.minecraftforge.common.model.TRSRTransformation;
import net.minecraftforge.common.model.animation.IClip;
import net.minecraftforge.common.property.IExtendedBlockState;
import net.minecraftforge.common.property.Properties;
import net.minecraftforge.fml.client.FMLClientHandler;
import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraftforge.fml.common.FMLLog;
import net.minecraftforge.fml.common.ProgressManager;
import net.minecraftforge.fml.common.ProgressManager.ProgressBar;
import net.minecraftforge.fml.common.registry.ForgeRegistries;
import net.minecraftforge.fml.relauncher.FMLLaunchHandler;
import net.minecraftforge.registries.IRegistryDelegate;

import org.apache.commons.lang3.tuple.Pair;

import java.util.function.Function;
import java.util.function.Supplier;
import com.cleanroommc.cleanroom.mod.Zones;
import com.cleanroommc.cleanroom.strata.client.AsyncModelLoad;
import com.cleanroommc.cleanroom.client.LoadingTracker;
import com.google.common.base.Joiner;
import com.google.common.base.MoreObjects;
import com.google.common.base.Objects;
import com.google.common.base.Preconditions;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

import com.google.common.cache.CacheBuilder;
import com.google.common.cache.CacheLoader;
import com.google.common.cache.LoadingCache;
import com.google.common.collect.Collections2;
import com.google.common.collect.HashMultimap;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import com.google.common.collect.ImmutableSet;
import com.google.common.collect.Lists;
import com.google.common.collect.Maps;
import com.google.common.collect.Multimap;
import com.google.common.collect.Multimaps;
import com.google.common.collect.Sets;
import org.lwjgl.util.vector.Vector3f;

import com.cleanroommc.cleanroom.boot.util.Parallelism;
import com.cleanroommc.cleanroom.strata.client.ModelBake;
import com.cleanroommc.cleanroom.strata.client.QuadPool;
import com.cleanroommc.cleanroom.strata.client.ModelResolution;
import com.cleanroommc.cleanroom.strata.client.StrataResourceManager;
import com.cleanroommc.cleanroom.util.Mapping;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.lang.reflect.Field;
import net.minecraft.util.registry.RegistrySimple;
import zone.rong.imaginebreaker.Index;

public final class ModelLoader extends ModelBakery
{
    // models load on several threads, so every map they write is concurrent
    private final Map<ModelResourceLocation, IModel> stateModels = new ConcurrentHashMap<>(expectedVariants());
    private final Map<ModelResourceLocation, ModelBlockDefinition> multipartDefinitions = new ConcurrentHashMap<>();
    private final Map<ModelBlockDefinition, IModel> multipartModels = new ConcurrentHashMap<>();
    // TODO: nothing adds to missingVariants, remove it?
    private final Set<ModelResourceLocation> missingVariants = Sets.newHashSet();
    private final Map<ResourceLocation, Exception> loadingExceptions = new ConcurrentHashMap<>();

    private IModel missingModel = null;

    @Nullable
    private final StrataResourceManager strata;
    private final Map<String, ResourceLocation> textureLocations = new ConcurrentHashMap<>();
    private final Map<Object, IModel> processedModels = new ConcurrentHashMap<>();
    private final Map<ResourceLocation, ModelBlockDefinition> definitions = new ConcurrentHashMap<>();
    private final Map<VariantList, IModel> variantModels = new ConcurrentHashMap<>();
    private final Obj2ObjMap<IBlockState, ModelResourceLocation> stateLocations = Obj2ObjMap.identity(expectedVariants());
    private final Obj2ObjMap<Block, Object> stateMappings = Obj2ObjMap.identity();

    /**
     * One variant per block state and per item, so the map of every variant rarely grows while loading.
     */
    private static int expectedVariants()
    {
        int variants = 0;
        for(Block block : Block.REGISTRY)
        {
            variants += block.getBlockState().getValidStates().size();
        }
        for(Item ignored : Item.REGISTRY)
        {
            variants++;
        }
        return variants;
    }

    private boolean isLoading = false;
    public boolean isLoading()
    {
        return isLoading;
    }

    private final boolean enableVerboseMissingInfo = FMLLaunchHandler.isDeobfuscatedEnvironment() || Boolean.parseBoolean(System.getProperty("forge.verboseMissingModelLogging", "false"));
    private final int verboseMissingInfoCount = Integer.parseInt(System.getProperty("forge.verboseMissingModelLoggingCount", "5"));

    public ModelLoader(IResourceManager manager, TextureMap map, BlockModelShapes shapes)
    {
        super(manager, map, shapes);
        strata = StrataResourceManager.of(manager);
        VanillaLoader.INSTANCE.setLoader(this);
        VariantLoader.INSTANCE.setLoader(this);
        ModelLoaderRegistry.clearModelCache(manager);
    }

    @Nonnull
    @Override
    public IRegistry<ModelResourceLocation, IBakedModel> setupModelRegistry()
    {
        if (FMLClientHandler.instance().hasError()) // skip loading models if we're just going to show a fatal error screen
            return bakedRegistry;

        isLoading = true;
        // workers would race to make it
        getMissingModel();
        loadBlocks();
        loadVariantItemModels();
        missingModel = ModelLoaderRegistry.getMissingModel();
        stateModels.put(MODEL_MISSING, missingModel);

        final Set<ResourceLocation> textures = Sets.newHashSet(ModelLoaderRegistry.getTextures());
        textures.remove(TextureMap.LOCATION_MISSING_TEXTURE);
        textures.addAll(LOCATIONS_BUILTIN_TEXTURES);

        textureMap.loadSprites(resourceManager, map -> textures.forEach(map::registerSprite));

        IBakedModel missingBaked = missingModel.bake(missingModel.getDefaultState(), DefaultVertexFormats.ITEM, DefaultTextureGetter.INSTANCE);
        Map<IModel, IBakedModel> bakedModels = Maps.newHashMap();
        HashMultimap<IModel, ModelResourceLocation> models = HashMultimap.create();
        Multimaps.invertFrom(Multimaps.forMap(stateModels), models);

        IModel[] distinct = models.keySet().toArray(new IModel[0]);
        ProgressBar bakeBar = ProgressManager.push("ModelLoader: baking", distinct.length, false, LoadingTracker.Phase.RELOAD_BAKING);
        QuadPool.open();
        ModelBake.Baked baked = new ModelBake(
            distinct,
            model -> model == getMissingModel() ? missingBaked : model.bake(model.getDefaultState(), DefaultVertexFormats.ITEM, DefaultTextureGetter.INSTANCE),
            ModelLoader::bakedChildren
        ).run(
            Parallelism.serial() ? 1 : Parallelism.threads() + 1,
            i -> bakeBar.step(() -> "[" + Joiner.on(", ").join(models.get(distinct[i])) + "]"),
            FMLCommonHandler.instance()::processWindowMessages
        );
        ProgressManager.pop(bakeBar);

        for(int i = 0; i < distinct.length; i++)
        {
            if(baked.failures()[i] != null)
            {
                FMLLog.log.error("Exception baking model for location(s) {}:", "[" + Joiner.on(", ").join(models.get(distinct[i])) + "]", baked.failures()[i]);
                bakedModels.put(distinct[i], missingBaked);
            }
            else
            {
                bakedModels.put(distinct[i], baked.models()[i]);
            }
        }

        for (Entry<ModelResourceLocation, IModel> e : stateModels.entrySet())
        {
            bakedRegistry.putObject(e.getKey(), bakedModels.get(e.getValue()));
        }
        return bakedRegistry;
    }

    static Collection<IModel> bakedChildren(IModel model)
    {
        // its bake bakes no other model, and a first getDependencies call writes stateModels
        if(model instanceof VanillaModelWrapper)
        {
            return List.of();
        }
        if(model instanceof WeightedRandomModel weighted)
        {
            return weighted.models;
        }
        if(model instanceof MultipartModel multipart)
        {
            return multipart.partModels.values();
        }
        return Collections2.transform(model.getDependencies(), ModelLoaderRegistry::getModelOrMissing);
    }

    // NOOP, replaced by dependency resolution
    @Override
    protected void loadVariantModels() {}

    // NOOP, replaced by dependency resolution
    @Override
    protected void loadMultipartVariantModels() {}

    /**
     * Threads loading models beside the client thread. Only a load through a Strata resource manager is parallel,
     * since it answers lookups on any thread and other managers may not.
     */
    private int loadingWorkers()
    {
        return strata == null || Parallelism.serial() ? 0 : Parallelism.threads();
    }

    @Override
    protected void loadBlocks()
    {
        List<Block> blocks = StreamSupport.stream(Block.REGISTRY.spliterator(), false)
                .filter(block -> block.getRegistryName() != null)
                .sorted(Comparator.comparing(b -> b.getRegistryName().toString()))
                .collect(Collectors.toList());

        BlockStateMapper mapper = this.blockModelShapes.getBlockStateMapper();

        // mappers keep state across calls, so the client thread maps every block before the blockstates load
        Map<ResourceLocation, Map<Block, Set<ModelResourceLocation>>> blockstates = new LinkedHashMap<>();
        for(Block block : blocks)
        {
            // the mapper builds every state's variant on each call, so map once and group the variants by blockstate
            Map<IBlockState, ModelResourceLocation> variants = mapper.getVariants(block);
            stateLocations.putAll(variants);
            Object mapping = mapper.mapping(block);
            if(mapping != null)
            {
                stateMappings.put(block, mapping);
            }
            for(ModelResourceLocation variant : variants.values())
            {
                blockstates.computeIfAbsent(new ResourceLocation(variant.getNamespace(), variant.getPath()), location -> new LinkedHashMap<>())
                        .computeIfAbsent(block, b -> new LinkedHashSet<>())
                        .add(variant);
            }
        }

        List<Entry<ResourceLocation, Map<Block, Set<ModelResourceLocation>>>> files = new ArrayList<>(blockstates.entrySet());
        ProgressBar blockBar = ProgressManager.push("ModelLoader: blocks", files.size(), false, LoadingTracker.Phase.RELOAD_BLOCKS);
        ModelResolution.run(
            files.size(),
            loadingWorkers(),
            i -> loadBlockstate(files.get(i).getKey(), files.get(i).getValue()),
            i -> blockBar.step(() -> files.get(i).getKey().toString()),
            FMLCommonHandler.instance()::processWindowMessages
        );
        ProgressManager.pop(blockBar);
    }

    /**
     * One blockstate, for every block mapped to it in turn, since a multipart definition takes each block's states
     * while its variants load.
     */
    private void loadBlockstate(ResourceLocation location, Map<Block, Set<ModelResourceLocation>> blocks)
    {
        ModelBlockDefinition definition = getModelBlockDefinition(location);
        for(Entry<Block, Set<ModelResourceLocation>> block : blocks.entrySet())
        {
            if(definition.hasMultipartData())
            {
                definition.getMultipartData().setStateContainer(block.getKey().getBlockState());
                registerMultipartVariant(definition, block.getValue());
            }
            else
            {
                for(ModelResourceLocation variant : block.getValue())
                {
                    registerVariant(definition, variant);
                }
            }
        }
    }

    /**
     * Maps again what a {@code ModelBakeEvent} handler may have changed. That is each block with another mapper than it
     * loaded with, and each block with a mod's own mapper, which may answer differently each time.
     */
    public void remapStates()
    {
        BlockStateMapper mapper = this.blockModelShapes.getBlockStateMapper();
        for(Block block : Block.REGISTRY)
        {
            Object mapping = mapper.mapping(block);
            if(mapping != stateMappings.get(block) || mapping != null && mapping != mapper && mapping.getClass() != StateMap.class)
            {
                block.getBlockState().getValidStates().forEach(stateLocations::remove);
                stateLocations.putAll(mapper.getVariants(block));
            }
        }
    }

    /**
     * Every block state's variant, as {@link net.minecraft.client.renderer.block.statemap.BlockStateMapper#putAllStateModelLocations} maps them.
     */
    public Obj2ObjMap<IBlockState, ModelResourceLocation> getStateLocations()
    {
        return stateLocations;
    }

    @Override
    protected void registerVariant(@Nullable ModelBlockDefinition definition, ModelResourceLocation location)
    {
        IModel model;
        try
        {
            model = ModelLoaderRegistry.getModel(location);
        }
        catch(Exception e)
        {
            storeException(location, e);
            model = ModelLoaderRegistry.getMissingModel(location, e);
        }
        stateModels.put(location, model);
    }

    @Override
    protected void registerMultipartVariant(ModelBlockDefinition definition, Collection<ModelResourceLocation> locations)
    {
        for (ModelResourceLocation location : locations)
        {
            multipartDefinitions.put(location, definition);
            registerVariant(null, location);
        }
    }

    /**
     * Models name the same textures over and over, so each name parses once per load.
     */
    private ResourceLocation textureLocation(String name)
    {
        return textureLocations.computeIfAbsent(name, ResourceLocation::new);
    }

    /**
     * The model a variant makes of {@code key}'s base, made once per load for every variant that makes the same.
     */
    static IModel processed(Object key, Supplier<IModel> process)
    {
        Map<Object, IModel> processed = VanillaLoader.INSTANCE.getLoader().processedModels;
        IModel model = processed.get(key);
        if (model == null)
        {
            model = process.get();
            model = MoreObjects.firstNonNull(processed.putIfAbsent(key, model), model);
        }
        return model;
    }

    private static final class MissingBlockstateException extends Exception
    {
        private final ResourceLocation location;
        private final ResourceLocation file;

        MissingBlockstateException(ResourceLocation location, ResourceLocation file)
        {
            super(null, null, false, false);
            this.location = location;
            this.file = file;
        }

        @Override
        public String getMessage()
        {
            return "Could not load model definition for variant " + location + ", " + file + " does not exist";
        }
    }

    private void storeException(ResourceLocation location, Exception exception)
    {
        loadingExceptions.put(location, exception);
    }

    @Override
    protected ModelBlockDefinition getModelBlockDefinition(ResourceLocation location)
    {
        // every variant asks for its definition, so the location is built once and the cache is checked first
        ResourceLocation file = new ResourceLocation(location.getNamespace(), "blockstates/" + location.getPath() + ".json");
        ModelBlockDefinition definition = definitions.get(file);
        if(definition != null)
        {
            return definition;
        }
        // items try their blockstate before their model, and most have none
        if(strata != null && !strata.has(file))
        {
            storeException(location, new MissingBlockstateException(location, file));
            return new ModelBlockDefinition(new ArrayList<>());
        }
        try
        {
            definition = loadMultipartMBD(location, file);
            return MoreObjects.firstNonNull(definitions.putIfAbsent(file, definition), definition);
        }
        catch (Exception exception)
        {
            storeException(location, new Exception("Could not load model definition for variant " + location, exception));
        }
        return new ModelBlockDefinition(new ArrayList<>());
    }

    @Override
    protected void loadItemModels()
    {
        registerVariantNames();

        List<Item> items = StreamSupport.stream(Item.REGISTRY.spliterator(), false)
                .filter(item -> item.getRegistryName() != null)
                .sorted(Comparator.comparing(Item::getRegistryName))
                .collect(Collectors.toList());

        ProgressBar itemBar = ProgressManager.push("ModelLoader: items", items.size(), false, com.cleanroommc.cleanroom.client.LoadingTracker.Phase.RELOAD_ITEMS);
        ModelResolution.run(
            items.size(),
            loadingWorkers(),
            i -> loadItem(items.get(i)),
            i -> itemBar.step(() -> items.get(i).getRegistryName().toString()),
            FMLCommonHandler.instance()::processWindowMessages
        );
        ProgressManager.pop(itemBar);
    }

    private void loadItem(Item item)
    {
        for(String s : getVariantNames(item))
        {
            ResourceLocation file = getItemLocation(s);
            ModelResourceLocation memory = getInventoryVariant(s);
            IModel model = ModelLoaderRegistry.getMissingModel();
            Exception exception = null;
            try
            {
                // most items have no blockstate, so the attempt could only fail
                ResourceLocation blockstate = new ResourceLocation(memory.getNamespace(), "blockstates/" + memory.getPath() + ".json");
                if(strata != null && !strata.has(blockstate) && ModelLoaderRegistry.onlyVariantLoaderAccepts(memory))
                {
                    throw new MissingBlockstateException(memory, blockstate);
                }
                model = ModelLoaderRegistry.getModel(memory);
            }
            catch (Exception blockstateException)
            {
                try
                {
                    model = ModelLoaderRegistry.getModel(file);
                    ModelLoaderRegistry.addAlias(memory, file);
                }
                catch (Exception normalException)
                {
                    exception = new ItemLoadingException("Could not load item model either from the normal location " + file + " or from the blockstate", normalException, blockstateException);
                }
            }
            if (exception != null)
            {
                storeException(memory, exception);
                model = ModelLoaderRegistry.getMissingModel(memory, exception);
            }
            stateModels.put(memory, model);
        }
    }

    /**
     * Hooked from ModelBakery, allows using MRLs that don't end with "inventory" for items.
     */
    public static ModelResourceLocation getInventoryVariant(String s)
    {
        if(s.contains("#"))
        {
            return new ModelResourceLocation(s);
        }
        return new ModelResourceLocation(s, "inventory");
    }

    @Override
    protected ResourceLocation getModelLocation(ResourceLocation model)
    {
        return new ResourceLocation(model.getNamespace(), model.getPath() + ".json");
    }

    private final class VanillaModelWrapper implements IModel
    {
        private final ResourceLocation location;
        private final ModelBlock model;
        private final boolean uvlock;
        private final ModelBlockAnimation animation;

        // both are asked for once per variant using the model, and only change with the model
        // volatile, so a thread that sees the textures also sees the parent set before them
        @Nullable
        private volatile Collection<ResourceLocation> dependencies;
        @Nullable
        private volatile Collection<ResourceLocation> textures;

        public VanillaModelWrapper(ResourceLocation location, ModelBlock model, boolean uvlock, ModelBlockAnimation animation)
        {
            this.location = location;
            this.model = model;
            this.uvlock = uvlock;
            this.animation = animation;
        }

        @Override
        public Collection<ResourceLocation> getDependencies()
        {
            if(dependencies != null)
            {
                return dependencies;
            }
            Set<ResourceLocation> set = Sets.newHashSet();
            for(ResourceLocation dep : model.getOverrideLocations())
            {
                if(!location.equals(dep))
                {
                    set.add(dep);
                    // TODO: check if this can go somewhere else, random access to global things is bad
                    IModel override = ModelLoaderRegistry.getModelOrLogError(dep, "Could not load override model " + dep + " for model " + location);
                    stateModels.put(getInventoryVariant(dep.toString()), override);
                }
            }
            if(model.getParentLocation() != null && !model.getParentLocation().getPath().startsWith("builtin/"))
            {
                set.add(model.getParentLocation());
            }
            return dependencies = ImmutableSet.copyOf(set);
        }

        @Override
        public Collection<ResourceLocation> getTextures()
        {
            if(textures != null)
            {
                return textures;
            }
            // setting parent here to make textures resolve properly
            ResourceLocation parentLocation = model.getParentLocation();
            boolean orphan;
            // wrappers of one model share it across threads
            synchronized(model)
            {
                orphan = model.parent == null;
            }
            if(parentLocation != null && orphan)
            {
                ModelBlock resolved;
                if(parentLocation.getPath().equals("builtin/generated"))
                {
                    resolved = MODEL_GENERATED;
                }
                else
                {
                    IModel parent = ModelLoaderRegistry.getModelOrLogError(parentLocation, "Could not load vanilla model parent '" + parentLocation + "' for '" + location + "'");
                    resolved = parent.asVanillaModel().orElseThrow(() -> new IllegalStateException("vanilla model '" + model + "' can't have non-vanilla parent"));
                }
                // locked only now, since loading the parent may wait on a thread that wants this model
                synchronized(model)
                {
                    if(model.parent == null) model.parent = resolved;
                }
            }

            ImmutableSet.Builder<ResourceLocation> builder = ImmutableSet.builder();

            if(hasItemModel(model))
            {
                for(String s : ItemModelGenerator.LAYERS)
                {
                    String r = model.resolveTextureName(s);
                    if(!r.equals(s))
                    {
                        builder.add(textureLocation(r));
                    }
                }
            }
            for(String s : model.textures.values())
            {
                if(!s.startsWith("#"))
                {
                    builder.add(textureLocation(s));
                }
            }
            return textures = builder.build();
        }

        @Override
        public IBakedModel bake(IModelState state, VertexFormat format, Function<ResourceLocation, TextureAtlasSprite> bakedTextureGetter)
        {
            // keys almost never repeat within a load, the cache only pays off for animated models baking each frame
            if(isLoading)
            {
                return bakeImpl(state, format, bakedTextureGetter);
            }
            return VanillaLoader.INSTANCE.modelCache.getUnchecked(new BakedModelCacheKey(this, state, format, bakedTextureGetter));
        }

        public IBakedModel bakeImpl(IModelState state, final VertexFormat format, Function<ResourceLocation, TextureAtlasSprite> bakedTextureGetter)
        {
            if(!Attributes.moreSpecific(format, Attributes.DEFAULT_BAKED_FORMAT))
            {
                throw new IllegalArgumentException("can't bake vanilla models to the format that doesn't fit into the default one: " + format);
            }
            ModelBlock model = this.model;
            if(model == null) return getMissingModel().bake(getMissingModel().getDefaultState(), format, bakedTextureGetter);

            List<TRSRTransformation> newTransforms = Lists.newArrayList();
            for(int i = 0; i < model.getElements().size(); i++)
            {
                BlockPart part = model.getElements().get(i);
                newTransforms.add(animation.getPartTransform(state, part, i));
            }

            ItemCameraTransforms transforms = model.getAllTransforms();
            Map<TransformType, TRSRTransformation> tMap = Maps.newEnumMap(TransformType.class);
            tMap.putAll(PerspectiveMapWrapper.getTransforms(transforms));
            tMap.putAll(PerspectiveMapWrapper.getTransforms(state));
            ImmutableMap<TransformType, TRSRTransformation> perspective = ImmutableMap.copyOf(tMap);

            if(hasItemModel(model))
            {
                return new ItemLayerModel(model).bake(new SimpleModelState(perspective, state.apply(Optional.empty())), format, bakedTextureGetter);
            }
            if(isCustomRenderer(model)) return new BuiltInModel(transforms, model.createOverrides());
            return bakeNormal(model, perspective, state, newTransforms, format, bakedTextureGetter, uvlock);
        }

        private IBakedModel bakeNormal(ModelBlock model, ImmutableMap<TransformType, TRSRTransformation> perspective, final IModelState modelState, List<TRSRTransformation> newTransforms, final VertexFormat format, final Function<ResourceLocation, TextureAtlasSprite> bakedTextureGetter, boolean uvLocked)
        {
            final TRSRTransformation baseState = modelState.apply(Optional.empty()).orElse(TRSRTransformation.identity());
            TextureAtlasSprite particle = bakedTextureGetter.apply(new ResourceLocation(model.resolveTextureName("particle")));
            SimpleBakedModel.Builder builder = (new SimpleBakedModel.Builder(model, model.createOverrides())).setTexture(particle);
            // faces mostly share a few textures, and each resolve walks the parents and builds a location
            Map<String, TextureAtlasSprite> sprites = new HashMap<>();
            for(int i = 0; i < model.getElements().size(); i++)
            {
                if(modelState.apply(Optional.of(Models.getHiddenModelPart(ImmutableList.of(Integer.toString(i))))).isPresent())
                {
                    continue;
                }
                BlockPart part = model.getElements().get(i);
                TRSRTransformation transformation = baseState;
                if(newTransforms.get(i) != null)
                {
                    transformation = transformation.compose(newTransforms.get(i));
                    BlockPartRotation rot = part.partRotation;
                    if(rot == null) rot = new BlockPartRotation(new Vector3f(), EnumFacing.Axis.Y, 0, false);
                    part = new BlockPart(part.positionFrom, part.positionTo, part.mapFaces, rot, part.shade);
                }
                boolean integer = TRSRTransformation.isInteger(transformation.getMatrix());
                for(Map.Entry<EnumFacing, BlockPartFace> e : part.mapFaces.entrySet())
                {
                    TextureAtlasSprite textureatlassprite1 = sprites.computeIfAbsent(e.getValue().texture, texture -> bakedTextureGetter.apply(new ResourceLocation(model.resolveTextureName(texture))));

                    if (e.getValue().cullFace == null || !integer)
                    {
                        builder.addGeneralQuad(makeBakedQuad(part, e.getValue(), textureatlassprite1, e.getKey(), transformation, uvLocked));
                    }
                    else
                    {
                        builder.addFaceQuad(baseState.rotate(e.getValue().cullFace), makeBakedQuad(part, e.getValue(), textureatlassprite1, e.getKey(), transformation, uvLocked));
                    }
                }
            }

            return new PerspectiveMapWrapper(builder.makeBakedModel(), perspective)
            {
                private final ItemOverrideList overrides = new AnimationItemOverrideList(VanillaModelWrapper.this, modelState, format, bakedTextureGetter, super.getOverrides());

                @Override
                public List<BakedQuad> getQuads(@Nullable IBlockState state, @Nullable EnumFacing side, long rand)
                {
                    if(state instanceof IExtendedBlockState)
                    {
                        IExtendedBlockState exState = (IExtendedBlockState)state;
                        if(exState.getUnlistedNames().contains(Properties.AnimationProperty))
                        {
                            IModelState newState = exState.getValue(Properties.AnimationProperty);
                            IExtendedBlockState newExState = exState.withProperty(Properties.AnimationProperty, null);
                            if(newState != null)
                            {
                                return VanillaModelWrapper.this.bake(new ModelStateComposition(modelState, newState), format, bakedTextureGetter).getQuads(newExState, side, rand);
                            }
                        }
                    }
                    return super.getQuads(state, side, rand);
                }

                @Override
                public ItemOverrideList getOverrides()
                {
                    return overrides;
                }
            };
        }

        @Override
        public VanillaModelWrapper retexture(ImmutableMap<String, String> textures)
        {
            if (textures.isEmpty())
                return this;

            // the parts are copied only to remove the faces of textures set to nothing
            List<BlockPart> elements = this.model.getElements();
            if (textures.containsValue(""))
            {
                elements = Lists.newArrayList();
                for (BlockPart part : this.model.getElements())
                {
                    elements.add(new BlockPart(part.positionFrom, part.positionTo, Maps.newHashMap(part.mapFaces), part.partRotation, part.shade));
                }
            }

            ModelBlock newModel = new ModelBlock(this.model.getParentLocation(), elements,
                Maps.newHashMap(this.model.textures), this.model.isAmbientOcclusion(), this.model.isGui3d(), //New Textures man VERY IMPORTANT
                model.getAllTransforms(), Lists.newArrayList(model.getOverrides()));
            newModel.name = this.model.name;
            newModel.parent = this.model.parent;

            Set<String> removed = Sets.newHashSet();

            for (Entry<String, String> e : textures.entrySet())
            {
                if ("".equals(e.getValue()))
                {
                    removed.add(e.getKey());
                    newModel.textures.remove(e.getKey());
                }
                else
                    newModel.textures.put(e.getKey(), e.getValue());
            }

            // Map the model's texture references as if it was the parent of a model with the retexture map as its textures.
            Map<String, String> remapped = Maps.newHashMap();

            for (Entry<String, String> e : newModel.textures.entrySet())
            {
                if (e.getValue().startsWith("#"))
                {
                    String key = e.getValue().substring(1);
                    if (newModel.textures.containsKey(key))
                        remapped.put(e.getKey(), newModel.textures.get(key));
                }
            }

            newModel.textures.putAll(remapped);

            //Remove any faces that use a null texture, this is for performance reasons, also allows some cool layering stuff.
            if (!removed.isEmpty())
            {
                for (BlockPart part : newModel.getElements())
                {
                    part.mapFaces.entrySet().removeIf(entry -> removed.contains(entry.getValue().texture));
                }
            }

            return new VanillaModelWrapper(location, newModel, uvlock, animation);
        }

        @Override
        public Optional<? extends IClip> getClip(String name)
        {
            if(animation.getClips().containsKey(name))
            {
                return Optional.ofNullable(animation.getClips().get(name));
            }
            return Optional.empty();
        }

        @Override
        public VanillaModelWrapper smoothLighting(boolean value)
        {
            if(model.ambientOcclusion == value)
            {
                return this;
            }
            ModelBlock newModel = new ModelBlock(model.getParentLocation(), model.getElements(), model.textures, value, model.isGui3d(), model.getAllTransforms(), Lists.newArrayList(model.getOverrides()));
            newModel.parent = model.parent;
            newModel.name = model.name;
            return new VanillaModelWrapper(location, newModel, uvlock, animation);
        }

        @Override
        public VanillaModelWrapper gui3d(boolean value)
        {
            if(model.isGui3d() == value)
            {
                return this;
            }
            ModelBlock newModel = new ModelBlock(model.getParentLocation(), model.getElements(), model.textures, model.ambientOcclusion, value, model.getAllTransforms(), Lists.newArrayList(model.getOverrides()));
            newModel.parent = model.parent;
            newModel.name = model.name;
            return new VanillaModelWrapper(location, newModel, uvlock, animation);
        }

        @Override
        public IModel uvlock(boolean value)
        {
            if(uvlock == value)
            {
                return this;
            }
            VanillaModelWrapper wrapper = new VanillaModelWrapper(location, model, value, animation);
            wrapper.dependencies = dependencies;
            wrapper.textures = textures;
            return wrapper;
        }

        @Override
        public Optional<ModelBlock> asVanillaModel()
        {
            return Optional.of(model);
        }
    }

    private static final class WeightedRandomModel implements IModel
    {
        private final List<Variant> variants;
        private final List<ResourceLocation> locations;
        private final Set<ResourceLocation> textures;
        private final List<IModel> models;
        private final IModelState defaultState;

        public WeightedRandomModel(ResourceLocation parent, VariantList variants) throws Exception
        {
            this.variants = variants.getVariantList();
            this.locations = new ArrayList<>();
            this.textures = Sets.newHashSet();
            this.models = new ArrayList<>();
            ImmutableList.Builder<Pair<IModel, IModelState>> builder = ImmutableList.builder();
            for (Variant v : this.variants)
            {
                ResourceLocation loc = v.getModelLocation();
                locations.add(loc);

                /*
                 * Vanilla eats this, which makes it only show variants that have models.
                 * But that doesn't help debugging, so throw the exception
                 */
                IModel model;
                if(loc.equals(MODEL_MISSING))
                {
                    // explicit missing location, happens if blockstate has "model"=null
                    model = ModelLoaderRegistry.getMissingModel();
                }
                else
                {
                    model = ModelLoaderRegistry.getModel(loc);
                }

                // FIXME: is this the place? messes up dependency and texture resolution
                IModel processed = v.process(model);
                // getModel already resolved the dependencies of the model it returned
                if(processed != model)
                {
                    for(ResourceLocation location : processed.getDependencies())
                    {
                        ModelLoaderRegistry.getModelOrMissing(location);
                    }
                }
                model = processed;
                //FMLLog.getLogger().error("Exception resolving indirect dependencies for model" + loc, e);
                textures.addAll(model.getTextures()); // Kick this, just in case.

                models.add(model);

                IModelState modelDefaultState = model.getDefaultState();
                Preconditions.checkNotNull(modelDefaultState, "Model %s returned null as default state", loc);
                builder.add(Pair.of(model, new ModelStateComposition(v.getState(), modelDefaultState)));
            }

            if (models.size() == 0) //If all variants are missing, add one with the missing model and default rotation.
            {
                // FIXME: log this?
                IModel missing = ModelLoaderRegistry.getMissingModel();
                models.add(missing);
                builder.add(Pair.of(missing, TRSRTransformation.identity()));
            }

            defaultState = new MultiModelState(builder.build());
        }

        private WeightedRandomModel(List<Variant> variants, List<ResourceLocation> locations, Set<ResourceLocation> textures, List<IModel> models, IModelState defaultState)
        {
            this.variants = variants;
            this.locations = locations;
            this.textures = textures;
            this.models = models;
            this.defaultState = defaultState;
        }

        @Override
        public Collection<ResourceLocation> getDependencies()
        {
            return ImmutableList.copyOf(locations);
        }

        @Override
        public Collection<ResourceLocation> getTextures()
        {
            return ImmutableSet.copyOf(textures);
        }

        @Override
        public IBakedModel bake(IModelState state, VertexFormat format, Function<ResourceLocation, TextureAtlasSprite> bakedTextureGetter)
        {
            if(!Attributes.moreSpecific(format, Attributes.DEFAULT_BAKED_FORMAT))
            {
                throw new IllegalArgumentException("can't bake vanilla weighted models to the format that doesn't fit into the default one: " + format);
            }
            if(variants.size() == 1)
            {
                IModel model = models.get(0);
                return model.bake(MultiModelState.getPartState(state, model, 0), format, bakedTextureGetter);
            }
            WeightedBakedModel.Builder builder = new WeightedBakedModel.Builder();
            for(int i = 0; i < variants.size(); i++)
            {
                IModel model = models.get(i);
                builder.add(model.bake(MultiModelState.getPartState(state, model, i), format, bakedTextureGetter), variants.get(i).getWeight());
            }
            return builder.build();
        }

        @Override
        public IModelState getDefaultState()
        {
            return defaultState;
        }

        @Override
        public WeightedRandomModel retexture(ImmutableMap<String, String> textures)
        {
            if (textures.isEmpty())
                return this;

            // rebuild the texture list taking into account new textures
            Set<ResourceLocation> modelTextures = Sets.newHashSet();
            // also recreate the MultiModelState so IModelState data is properly applied to the retextured model
            ImmutableList.Builder<Pair<IModel, IModelState>> builder = ImmutableList.builder();
            List<IModel> retexturedModels = Lists.newArrayList();
            for(int i = 0; i < this.variants.size(); i++)
            {
                IModel retextured = this.models.get(i).retexture(textures);
                modelTextures.addAll(retextured.getTextures());
                retexturedModels.add(retextured);
                builder.add(Pair.of(retextured, this.variants.get(i).getState()));
            }

            return new WeightedRandomModel(this.variants, this.locations, modelTextures, retexturedModels, new MultiModelState(builder.build()));
        }
    }

    protected IModel getMissingModel()
    {
        if (missingModel == null)
        {
            try
            {
                missingModel = VanillaLoader.INSTANCE.loadModel(new ResourceLocation(MODEL_MISSING.getNamespace(), MODEL_MISSING.getPath()));
            }
            catch(Exception e)
            {
                throw new RuntimeException("Missing the missing model, this should never happen");
            }
        }
        return missingModel;
    }

    protected final class BakedModelCacheKey
    {
        private final VanillaModelWrapper model;
        private final IModelState state;
        private final VertexFormat format;
        private final Function<ResourceLocation, TextureAtlasSprite> bakedTextureGetter;

        public BakedModelCacheKey(VanillaModelWrapper model, IModelState state, VertexFormat format, Function<ResourceLocation, TextureAtlasSprite> bakedTextureGetter)
        {
            this.model = model;
            this.state = state;
            this.format = format;
            this.bakedTextureGetter = bakedTextureGetter;
        }

        @Override
        public boolean equals(Object o)
        {
            if (this == o)
            {
                return true;
            }
            if (o == null || getClass() != o.getClass())
            {
                return false;
            }
            BakedModelCacheKey that = (BakedModelCacheKey) o;
            return Objects.equal(model, that.model) && Objects.equal(state, that.state) && Objects.equal(format, that.format) && Objects.equal(bakedTextureGetter, that.bakedTextureGetter);
        }

        @Override
        public int hashCode()
        {
            return Objects.hashCode(model, state, format, bakedTextureGetter);
        }
    }

    protected static enum VanillaLoader implements ICustomModelLoader
    {
        INSTANCE;

        @Nullable
        private ModelLoader loader;
        private LoadingCache<BakedModelCacheKey, IBakedModel> modelCache = CacheBuilder.newBuilder().maximumSize(50).expireAfterWrite(100, TimeUnit.MILLISECONDS).build(new CacheLoader<BakedModelCacheKey, IBakedModel>() {
            @Override
            public IBakedModel load(BakedModelCacheKey key) throws Exception
            {
                return key.model.bakeImpl(key.state, key.format, key.bakedTextureGetter);
            }
        });

        void setLoader(ModelLoader loader)
        {
            this.loader = loader;
        }

        @Nullable
        ModelLoader getLoader()
        {
            return loader;
        }

        // NOOP, handled in loader
        @Override
        public void onResourceManagerReload(IResourceManager resourceManager) {}

        @Override
        public boolean accepts(ResourceLocation modelLocation)
        {
            return true;
        }

        @Override
        public IModel loadModel(ResourceLocation modelLocation) throws Exception
        {
            if(modelLocation.equals(MODEL_MISSING) && loader.missingModel != null)
            {
                return loader.getMissingModel();
            }
            String modelPath = modelLocation.getPath();
            if(modelLocation.getPath().startsWith("models/"))
            {
                modelPath = modelPath.substring("models/".length());
            }
            ResourceLocation armatureLocation = new ResourceLocation(modelLocation.getNamespace(), "armatures/" + modelPath + ".json");
            ModelBlockAnimation animation = ModelBlockAnimation.loadVanillaAnimation(loader.resourceManager, armatureLocation);
            ModelBlock model = loader.loadModel(modelLocation);
            IModel iModel = loader.new VanillaModelWrapper(modelLocation, model, false, animation);
            if(loader.missingModel == null && modelLocation.equals(MODEL_MISSING))
            {
                loader.missingModel = iModel;
            }
            return iModel;
        }

        @Override
        public String toString()
        {
            return "VanillaLoader.INSTANCE";
        }
    }

    /**
     * 16x16 pure white sprite.
     */
    public static final class White extends TextureAtlasSprite
    {
        public static final ResourceLocation LOCATION = new ResourceLocation("white");
        public static final White INSTANCE = new White();

        private White()
        {
            super(LOCATION.toString());
            this.width = this.height = 16;
        }

        @Override
        public boolean hasCustomLoader(IResourceManager manager, ResourceLocation location)
        {
            return true;
        }

        @Override
        public boolean load(IResourceManager manager, ResourceLocation location, Function<ResourceLocation, TextureAtlasSprite> textureGetter)
        {
            int[][] pixels = new int[Minecraft.getMinecraft().gameSettings.mipmapLevels + 1][];
            pixels[0] = new int[this.getIconWidth() * this.getIconHeight()];
            Arrays.fill(pixels[0], 0xFFFFFFFF);
            this.clearFramesTextureData();
            this.framesTextureData.add(pixels);
            return false;
        }

        public void register(TextureMap map)
        {
            map.setTextureEntry(White.INSTANCE);
        }
    }

    private static class ItemLoadingException extends ModelLoaderRegistry.LoaderException
    {
        private final Exception normalException;
        private final Exception blockstateException;

        public ItemLoadingException(String message, Exception normalException, Exception blockstateException)
        {
            super(message);
            this.normalException = normalException;
            this.blockstateException = blockstateException;
        }
    }

    /**
     * Internal, do not use.
     */
    private static final Field REGISTRY_OBJECTS = Index.get().declaredField(RegistrySimple.class,
        Mapping.name("registryObjects", "field_82596_a"));

    private static @Nullable ModelLoader installed;

    /**
     * Empties the previous bake's loader once this one is installed. Mods keep loaders alive through cached models and
     * wrappers, and each kept loader would hold its whole model registry.
     */
    public static void install(ModelLoader loader)
    {
        ModelLoader previous = installed;
        installed = loader;
        if (previous != null && previous != loader)
        {
            previous.release();
        }
    }

    /**
     * Every loaded variant's model, the live map.
     */
    public Map<ModelResourceLocation, IModel> stateModels()
    {
        return stateModels;
    }

    /**
     * The document behind a vanilla model, null for any other model.
     */
    public static @Nullable ModelBlock vanillaModel(IModel model)
    {
        return model instanceof VanillaModelWrapper wrapper ? wrapper.model : null;
    }

    /**
     * The models a multipart model picks from, null for any other model.
     */
    public static @Nullable Collection<IModel> parts(IModel model)
    {
        return model instanceof MultipartModel multipart ? multipart.partModels.values() : null;
    }

    private void release()
    {
        stateModels.clear();
        multipartDefinitions.clear();
        multipartModels.clear();
        missingVariants.clear();
        loadingExceptions.clear();
        textureLocations.clear();
        processedModels.clear();
        definitions.clear();
        variantModels.clear();
        stateLocations.clear();
        stateMappings.clear();
        sprites.clear();
        ((Map<?, ?>) Index.get().get(bakedRegistry, REGISTRY_OBJECTS)).clear();
        missingModel = null;
    }

    public void onPostBakeEvent(IRegistry<ModelResourceLocation, IBakedModel> modelRegistry)
    {
        if (!isLoading) return;

        IBakedModel missingModel = modelRegistry.getObject(MODEL_MISSING);
        Map<String, Integer> modelErrors = Maps.newHashMap();
        Set<ResourceLocation> printedBlockStateErrors = Sets.newHashSet();
        Multimap<ModelResourceLocation, IBlockState> reverseBlockMap = null;
        Multimap<ModelResourceLocation, String> reverseItemMap = HashMultimap.create();
        if(enableVerboseMissingInfo)
        {
            Multimap<ModelResourceLocation, IBlockState> reversed = HashMultimap.create();
            stateLocations.forEach((state, location) -> reversed.put(location, state));
            reverseBlockMap = reversed;
            ForgeRegistries.ITEMS.forEach(item ->
            {
                for(String s : getVariantNames(item))
                {
                    ModelResourceLocation memory = getInventoryVariant(s);
                    reverseItemMap.put(memory, item.getRegistryName().toString());
                }
            });
        }

        for(Map.Entry<ResourceLocation, Exception> entry : loadingExceptions.entrySet())
        {
            // ignoring pure ResourceLocation arguments, all things we care about pass ModelResourceLocation
            if(entry.getKey() instanceof ModelResourceLocation)
            {
                ModelResourceLocation location = (ModelResourceLocation)entry.getKey();
                IBakedModel model = modelRegistry.getObject(location);
                if(model == null || model == missingModel || model instanceof FancyMissingModel.BakedModel)
                {
                    String domain = entry.getKey().getNamespace();
                    Integer errorCountBox = modelErrors.get(domain);
                    int errorCount = errorCountBox == null ? 0 : errorCountBox;
                    errorCount++;
                    if(errorCount < verboseMissingInfoCount)
                    {
                        String errorMsg = "Exception loading model for variant " + entry.getKey();
                        if(enableVerboseMissingInfo)
                        {
                            Collection<IBlockState> blocks = reverseBlockMap.get(location);
                            if(!blocks.isEmpty())
                            {
                                if(blocks.size() == 1)
                                {
                                    errorMsg += " for blockstate \"" + blocks.iterator().next() + "\"";
                                }
                                else
                                {
                                    errorMsg += " for blockstates [\"" + Joiner.on("\", \"").join(blocks) + "\"]";
                                }
                            }
                            Collection<String> items = reverseItemMap.get(location);
                            if(!items.isEmpty())
                            {
                                if(!blocks.isEmpty()) errorMsg += " and";
                                if(items.size() == 1)
                                {
                                    errorMsg += " for item \"" + items.iterator().next() + "\"";
                                }
                                else
                                {
                                    errorMsg += " for items [\"" + Joiner.on("\", \"").join(items) + "\"]";
                                }
                            }
                        }
                        if(entry.getValue() instanceof ItemLoadingException)
                        {
                            ItemLoadingException ex = (ItemLoadingException)entry.getValue();
                            FMLLog.log.error("{}, normal location exception: ", errorMsg, ex.normalException);
                            FMLLog.log.error("{}, blockstate location exception: ", errorMsg, ex.blockstateException);
                        }
                        else
                        {
                            FMLLog.log.error(errorMsg, entry.getValue());
                        }
                        ResourceLocation blockstateLocation = new ResourceLocation(location.getNamespace(), location.getPath());
                        if(loadingExceptions.containsKey(blockstateLocation) && !printedBlockStateErrors.contains(blockstateLocation))
                        {
                            FMLLog.log.error("Exception loading blockstate for the variant {}: ", location, loadingExceptions.get(blockstateLocation));
                            printedBlockStateErrors.add(blockstateLocation);
                        }
                    }
                    modelErrors.put(domain, errorCount);
                }
                if(model == null)
                {
                    modelRegistry.putObject(location, missingModel);
                }
            }
        }
        for(ModelResourceLocation missing : missingVariants)
        {
            IBakedModel model = modelRegistry.getObject(missing);
            if(model == null || model == missingModel)
            {
                String domain = missing.getNamespace();
                Integer errorCountBox = modelErrors.get(domain);
                int errorCount = errorCountBox == null ? 0 : errorCountBox;
                errorCount++;
                if(errorCount < verboseMissingInfoCount)
                {
                    FMLLog.log.fatal("Model definition for location {} not found", missing);
                }
                modelErrors.put(domain, errorCount);
            }
            if(model == null)
            {
                modelRegistry.putObject(missing, missingModel);
            }
        }
        for(Map.Entry<String, Integer> e : modelErrors.entrySet())
        {
            if(e.getValue() >= verboseMissingInfoCount)
            {
                FMLLog.log.fatal("Suppressed additional {} model loading errors for domain {}", e.getValue() - verboseMissingInfoCount, e.getKey());
            }
        }
        loadingExceptions.clear();
        missingVariants.clear();
        // loading caches go, and later lookups read the resource manager again. Weather2 keeps this loader and reads stateModels
        processedModels.clear();
        definitions.clear();
        variantModels.clear();
        multipartModels.clear();
        textureLocations.clear();
        isLoading = false;
    }

    private static final Map<IRegistryDelegate<Block>, IStateMapper> customStateMappers = Maps.newHashMap();

    /**
     * Adds a custom IBlockState -> model variant logic.
     */
    public static void setCustomStateMapper(Block block, IStateMapper mapper)
    {
        Zones.MODELS.write();
        customStateMappers.put(block.delegate, mapper);
    }

    /**
     * Internal, do not use.
     */
    public static void onRegisterAllBlocks(BlockModelShapes shapes)
    {
        for (Entry<IRegistryDelegate<Block>, IStateMapper> e : customStateMappers.entrySet())
        {
            shapes.registerBlockWithStateMapper(e.getKey().get(), e.getValue());
        }
    }

    private static final Map<IRegistryDelegate<Item>, ItemMeshDefinition> customMeshDefinitions = com.google.common.collect.Maps.newHashMap();
    private static final Map<Pair<IRegistryDelegate<Item>, Integer>, ModelResourceLocation> customModels = com.google.common.collect.Maps.newHashMap();

    /**
     * Adds a simple mapping from Item + metadata to the model variant.
     * Registers the variant with the ModelBakery too.
     */
    public static void setCustomModelResourceLocation(Item item, int metadata, ModelResourceLocation model)
    {
        Zones.MODELS.write();
        customModels.put(Pair.of(item.delegate, metadata), model);
        AsyncModelLoad.customItem(mesher -> mesher.register(item.delegate.get(), metadata, model));
        ModelBakery.registerItemVariants(item, model);
    }

    /**
     * Adds generic ItemStack -> model variant logic.
     * You still need to manually call ModelBakery.registerItemVariants with all values that meshDefinition can return.
     */
    public static void setCustomMeshDefinition(Item item, ItemMeshDefinition meshDefinition)
    {
        Zones.MODELS.write();
        customMeshDefinitions.put(item.delegate, meshDefinition);
        AsyncModelLoad.customItem(mesher -> mesher.register(item.delegate.get(), meshDefinition));
    }

    /**
     * Helper method for registering all itemstacks for given item to map to universal bucket model.
     */
    public static void setBucketModelDefinition(Item item) {
        ModelLoader.setCustomMeshDefinition(item, stack -> ModelDynBucket.LOCATION);
        ModelBakery.registerItemVariants(item, ModelDynBucket.LOCATION);
    }

    /**
     * Internal, do not use.
     */
    public static void onRegisterItems(ItemModelMesher mesher)
    {
        for (Map.Entry<IRegistryDelegate<Item>, ItemMeshDefinition> e : customMeshDefinitions.entrySet())
        {
            mesher.register(e.getKey().get(), e.getValue());
        }
        for (Entry<Pair<IRegistryDelegate<Item>, Integer>, ModelResourceLocation> e : customModels.entrySet())
        {
            mesher.register(e.getKey().getLeft().get(), e.getKey().getRight(), e.getValue());
        }
        AsyncModelLoad.registeredItems(mesher);
    }

    private static enum DefaultTextureGetter implements Function<ResourceLocation, TextureAtlasSprite>
    {
        INSTANCE;

        @Override
        public TextureAtlasSprite apply(ResourceLocation location)
        {
            return Minecraft.getMinecraft().getTextureMapBlocks().getAtlasSprite(location.toString());
        }
    }

    /**
     * Get the default texture getter the models will be baked with.
     */
    public static Function<ResourceLocation, TextureAtlasSprite> defaultTextureGetter()
    {
        return DefaultTextureGetter.INSTANCE;
    }

    protected static enum VariantLoader implements ICustomModelLoader
    {
        INSTANCE;

        private ModelLoader loader;

        void setLoader(ModelLoader loader)
        {
            this.loader = loader;
        }

        // NOOP, handled in loader
        @Override
        public void onResourceManagerReload(IResourceManager resourceManager) {}

        @Override
        public boolean accepts(ResourceLocation modelLocation)
        {
            return modelLocation instanceof ModelResourceLocation;
        }

        @Override
        public IModel loadModel(ResourceLocation modelLocation) throws Exception
        {
            ModelResourceLocation variant = (ModelResourceLocation) modelLocation;
            ModelBlockDefinition definition = loader.getModelBlockDefinition(variant);

            try
            {
                VariantList variants = definition.getVariant(variant.getVariant());
                // states that list equal variants make the same model, which then bakes once
                if(!variants.getVariantList().stream().allMatch(BlockStateLoader::comparesByValue))
                {
                    return new WeightedRandomModel(variant, variants);
                }
                IModel model = loader.variantModels.get(variants);
                if(model == null)
                {
                    model = new WeightedRandomModel(variant, variants);
                    IModel raced = loader.variantModels.putIfAbsent(variants, model);
                    if(raced != null) model = raced;
                }
                return model;
            }
            catch (MissingVariantException e)
            {
                if (definition.equals(loader.multipartDefinitions.get(variant)))
                {
                    IModel model = loader.multipartModels.get(definition);
                    if (model == null)
                    {
                        model = new MultipartModel(new ResourceLocation(variant.getNamespace(), variant.getPath()), definition.getMultipartData());
                        IModel raced = loader.multipartModels.putIfAbsent(definition, model);
                        if (raced != null) model = raced;
                    }
                    return model;
                }
                throw e;
            }
        }

        @Override
        public String toString()
        {
            return "VariantLoader.INSTANCE";
        }
    }

    private static class MultipartModel implements IModel
    {
        private final ResourceLocation location;
        private final Multipart multipart;
        private final ImmutableMap<Selector, IModel> partModels;

        public MultipartModel(ResourceLocation location, Multipart multipart) throws Exception
        {
            this.location = location;
            this.multipart = multipart;
            ImmutableMap.Builder<Selector, IModel> builder = ImmutableMap.builder();
            for (Selector selector : multipart.getSelectors())
            {
                builder.put(selector, new WeightedRandomModel(location, selector.getVariantList()));
            }
            partModels = builder.build();
        }

        private MultipartModel(ResourceLocation location, Multipart multipart, ImmutableMap<Selector, IModel> partModels)
        {
            this.location = location;
            this.multipart = multipart;
            this.partModels = partModels;
        }

        // FIXME: represent selectors as dependencies?
        // FIXME
        @Override
        public IBakedModel bake(IModelState state, VertexFormat format, Function<ResourceLocation, TextureAtlasSprite> bakedTextureGetter)
        {
            MultipartBakedModel.Builder builder = new MultipartBakedModel.Builder();

            for (Selector selector : multipart.getSelectors())
            {
                builder.putModel(selector.getPredicate(multipart.getStateContainer()), partModels.get(selector).bake(partModels.get(selector).getDefaultState(), format, bakedTextureGetter));
            }

            IBakedModel bakedModel = builder.makeMultipartModel();
            return bakedModel;
        }

        @Override
        public IModel retexture(ImmutableMap<String, String> textures)
        {
            if (textures.isEmpty())
                return this;

            ImmutableMap.Builder<Selector, IModel> builder = ImmutableMap.builder();
            for (Entry<Selector, IModel> partModel : this.partModels.entrySet())
            {
                builder.put(partModel.getKey(), partModel.getValue().retexture(textures));
            }

            return new MultipartModel(location, multipart, builder.build());
        }
    }
}
