/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package net.minecraftforge.client.model;

import com.cleanroommc.cleanroom.strata.client.ModelBake;
import com.cleanroommc.cleanroom.strata.client.StrataResourceManager;
import com.cleanroommc.cleanroom.util.CleanroomEnvironment;
import zone.rong.imaginebreaker.Index;
import zone.rong.imaginebreaker.api.ImagineBreaker;

import com.google.common.io.MoreFiles;
import com.google.common.io.RecursiveDeleteOption;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;

import net.minecraft.block.Block;
import net.minecraft.block.BlockHorizontal;
import net.minecraft.block.material.Material;
import net.minecraft.block.properties.PropertyBool;
import net.minecraft.block.properties.PropertyDirection;
import net.minecraft.block.properties.PropertyInteger;
import net.minecraft.block.state.BlockStateContainer;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BlockModelShapes;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.IBakedModel;
import net.minecraft.client.renderer.block.model.ModelManager;
import net.minecraft.client.renderer.block.model.ModelResourceLocation;
import net.minecraft.client.renderer.block.statemap.StateMap;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.client.resources.FileResourcePack;
import net.minecraft.client.resources.IResourcePack;
import net.minecraft.client.resources.SimpleReloadableResourceManager;
import net.minecraft.client.resources.data.MetadataSerializer;
import net.minecraft.init.Bootstrap;
import net.minecraft.item.Item;
import net.minecraft.item.ItemBlock;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.common.DummyModContainer;
import net.minecraftforge.fml.common.Loader;
import net.minecraftforge.fml.common.ModMetadata;
import net.minecraftforge.fml.common.registry.ForgeRegistries;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Loads every block's and item's models as {@code ModelLoader.setupModelRegistry} does before textures stitch, over
 * vanilla's assets and a generated mod. The mod holds the shapes mods use most:
 * <ul>
 *     <li>1,200 rotated blocks with vanilla blockstates, whose items fall back from the blockstate to an item model</li>
 *     <li>1,500 rotated blocks with Forge blockstates that retexture {@code cube_all} by type, with an inventory
 *     variant</li>
 *     <li>300 fence-like multipart blocks</li>
 *     <li>300 machines with Forge blockstates whose {@code powered} property doesn't change the model, so half their
 *     states share a model</li>
 *     <li>500 blocks with their own models of 4 elements and display transforms, as machines have</li>
 *     <li>3,000 plain items and 300 items of 16 metadata models each</li>
 * </ul>
 * Needs the 1.12.2 client's assets jar, passed as {@code -Dassets}.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 3, time = 5)
@Measurement(iterations = 5, time = 5)
@Fork(1)
public class ModelLoadBenchmark {

    private static final String MOD = "bench";
    private static final int ROTATED = 1_200;
    private static final int RETEXTURED = 1_500;
    private static final int MULTIPART = 300;
    private static final int SHAPED = 500;
    private static final int MACHINES = 300;
    private static final int PLAIN_ITEMS = 3_000;
    private static final int META_ITEMS = 300;
    private static final int METAS = 16;
    private static final String[] FACINGS = { "north", "east", "south", "west" };

    private Path dir;
    private StrataResourceManager manager;
    private BlockModelShapes shapes;
    private IModel[] distinct;
    private Function<ResourceLocation, TextureAtlasSprite> sprites;

    private static void write(Path file, String text) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }

    private static void rotated(Path assets, String name) throws IOException {
        StringBuilder variants = new StringBuilder();
        for (int i = 0; i < FACINGS.length; i++) {
            for (String lit : new String[] { "false", "true" }) {
                if (!variants.isEmpty()) {
                    variants.append(',');
                }
                variants.append("\"facing=%s,lit=%s\":{\"model\":\"%s:%s%s\",\"y\":%d}"
                    .formatted(FACINGS[i], lit, MOD, name, lit.equals("true") ? "_on" : "", i * 90));
            }
        }
        write(assets.resolve("blockstates/" + name + ".json"), "{\"variants\":{" + variants + "}}");
        for (String suffix : new String[] { "", "_on" }) {
            write(
                assets.resolve("models/block/" + name + suffix + ".json"),
                ("{\"parent\":\"block/orientable\",\"textures\":{\"top\":\"%1$s:blocks/%2$s_top\"," +
                    "\"front\":\"%1$s:blocks/%2$s_front%3$s\",\"side\":\"%1$s:blocks/%2$s_side\"}}")
                    .formatted(MOD, name, suffix)
            );
        }
        write(assets.resolve("models/item/" + name + ".json"), "{\"parent\":\"%s:block/%s\"}".formatted(MOD, name));
    }

    private static void retextured(Path assets, String name) throws IOException {
        StringBuilder types = new StringBuilder();
        for (int i = 0; i < 4; i++) {
            if (i > 0) {
                types.append(',');
            }
            types.append("\"%d\":{\"textures\":{\"all\":\"%s:blocks/%s_%d\"}}".formatted(i, MOD, name, i));
        }
        StringBuilder facings = new StringBuilder();
        for (int i = 0; i < FACINGS.length; i++) {
            if (i > 0) {
                facings.append(',');
            }
            facings.append("\"%s\":{\"y\":%d}".formatted(FACINGS[i], i * 90));
        }
        write(
            assets.resolve("blockstates/" + name + ".json"),
            ("{\"forge_marker\":1,\"defaults\":{\"model\":\"minecraft:cube_all\",\"textures\":{\"all\":\"%s:blocks/%s_0\"}}," +
                "\"variants\":{\"type\":{%s},\"facing\":{%s},\"inventory\":[{}]}}").formatted(MOD, name, types, facings)
        );
    }

    private static void multipart(Path assets, String name) throws IOException {
        StringBuilder parts = new StringBuilder("{\"apply\":{\"model\":\"%s:%s_post\"}}".formatted(MOD, name));
        for (int i = 0; i < FACINGS.length; i++) {
            parts.append(",{\"when\":{\"%s\":\"true\"},\"apply\":{\"model\":\"%s:%s_side\",\"y\":%d,\"uvlock\":true}}"
                .formatted(FACINGS[i], MOD, name, i * 90));
        }
        write(assets.resolve("blockstates/" + name + ".json"), "{\"multipart\":[" + parts + "]}");
        write(
            assets.resolve("models/block/" + name + "_post.json"),
            "{\"parent\":\"block/fence_post\",\"textures\":{\"texture\":\"%s:blocks/%s\"}}".formatted(MOD, name)
        );
        write(
            assets.resolve("models/block/" + name + "_side.json"),
            "{\"parent\":\"block/fence_side\",\"textures\":{\"texture\":\"%s:blocks/%s\"}}".formatted(MOD, name)
        );
        write(
            assets.resolve("models/item/" + name + ".json"),
            "{\"parent\":\"block/fence_inventory\",\"textures\":{\"texture\":\"%s:blocks/%s\"}}".formatted(MOD, name)
        );
    }

    private static void shaped(Path assets, String name) throws IOException {
        write(
            assets.resolve("blockstates/" + name + ".json"),
            "{\"variants\":{\"normal\":{\"model\":\"%s:%s\"}}}".formatted(MOD, name)
        );
        StringBuilder elements = new StringBuilder();
        for (int i = 0; i < 4; i++) {
            if (i > 0) {
                elements.append(',');
            }
            StringBuilder faces = new StringBuilder();
            for (String face : new String[] { "down", "up", "north", "south", "west", "east" }) {
                if (!faces.isEmpty()) {
                    faces.append(',');
                }
                faces.append("\"%1$s\":{\"uv\":[0,0,16,%2$d],\"texture\":\"#side\",\"cullface\":\"%1$s\"}"
                    .formatted(face, 4 * (i + 1)));
            }
            elements.append("{\"from\":[0,%d,0],\"to\":[16,%d,16],\"faces\":{%s}}".formatted(4 * i, 4 * (i + 1), faces));
        }
        write(
            assets.resolve("models/block/" + name + ".json"),
            ("{\"parent\":\"block/block\",\"textures\":{\"particle\":\"%1$s:blocks/%2$s\",\"side\":\"%1$s:blocks/%2$s\"}," +
                "\"display\":{\"gui\":{\"rotation\":[30,225,0],\"translation\":[0,0,0],\"scale\":[0.625,0.625,0.625]}," +
                "\"thirdperson_righthand\":{\"rotation\":[75,45,0],\"translation\":[0,2.5,0],\"scale\":[0.375,0.375,0.375]}}," +
                "\"elements\":[%3$s]}").formatted(MOD, name, elements)
        );
        write(assets.resolve("models/item/" + name + ".json"), "{\"parent\":\"%s:block/%s\"}".formatted(MOD, name));
    }

    private static void machine(Path assets, String name) throws IOException {
        StringBuilder facings = new StringBuilder();
        for (int i = 0; i < FACINGS.length; i++) {
            if (i > 0) {
                facings.append(',');
            }
            facings.append("\"%s\":{\"y\":%d}".formatted(FACINGS[i], i * 90));
        }
        write(
            assets.resolve("blockstates/" + name + ".json"),
            ("{\"forge_marker\":1,\"defaults\":{\"model\":\"minecraft:orientable\",\"textures\":{\"top\":\"%1$s:blocks/%2$s_top\"," +
                "\"front\":\"%1$s:blocks/%2$s_front\",\"side\":\"%1$s:blocks/%2$s_side\"}},\"variants\":{\"facing\":{%3$s}," +
                "\"active\":{\"true\":{\"textures\":{\"front\":\"%1$s:blocks/%2$s_front_on\"}},\"false\":{}}," +
                "\"inventory\":[{}]}}").formatted(MOD, name, facings)
        );
    }

    private static void item(Path assets, String name) throws IOException {
        write(
            assets.resolve("models/item/" + name + ".json"),
            "{\"parent\":\"item/generated\",\"textures\":{\"layer0\":\"%s:items/%s\"}}".formatted(MOD, name)
        );
    }

    private static <T extends Block> T block(T block, String name) {
        ForgeRegistries.BLOCKS.register(block.setRegistryName(MOD, name));
        ForgeRegistries.ITEMS.register(new ItemBlock(block).setRegistryName(MOD, name));
        return block;
    }

    @Setup
    public void setUp() throws IOException {
        String assets = System.getProperty("assets");
        if (assets == null) {
            throw new IllegalStateException("Pass the 1.12.2 client's assets jar with -jvmArgsAppend -Dassets=<path>");
        }
        CleanroomEnvironment.setup(true, true, true);
        System.setProperty("fml.queryResult", "confirm");
        System.setProperty("fml.doNotBackup", "true");
        Loader.instance();
        Bootstrap.register();
        ModMetadata metadata = new ModMetadata();
        metadata.modId = MOD;
        Loader.instance().setupTestHarness(new DummyModContainer(metadata));

        // ModelLoaderRegistry registers its loaders as reload listeners of the client's resource manager
        ImagineBreaker breaker = Index.get();
        Minecraft minecraft = breaker.allocate(Minecraft.class);
        breaker.set(
            minecraft, breaker.declaredField(Minecraft.class, "resourceManager"),
            new SimpleReloadableResourceManager(new MetadataSerializer())
        );
        breaker.set(null, breaker.declaredField(Minecraft.class, "instance"), minecraft);

        dir = Files.createTempDirectory("model-load");
        Path root = dir.resolve("assets/" + MOD);
        for (int i = 0; i < ROTATED; i++) {
            rotated(root, "rotated_" + i);
            block(new Rotated(), "rotated_" + i);
        }
        for (int i = 0; i < RETEXTURED; i++) {
            retextured(root, "retextured_" + i);
            block(new Retextured(), "retextured_" + i);
        }
        for (int i = 0; i < MULTIPART; i++) {
            multipart(root, "fence_" + i);
            block(new Fence(), "fence_" + i);
        }
        for (int i = 0; i < SHAPED; i++) {
            shaped(root, "shaped_" + i);
            block(new Block(Material.IRON), "shaped_" + i);
        }
        List<Block> machines = new ArrayList<>();
        for (int i = 0; i < MACHINES; i++) {
            machine(root, "machine_" + i);
            machines.add(block(new Machine(), "machine_" + i));
        }
        for (int i = 0; i < PLAIN_ITEMS; i++) {
            item(root, "item_" + i);
            ForgeRegistries.ITEMS.register(new Item().setRegistryName(MOD, "item_" + i));
        }
        for (int i = 0; i < META_ITEMS; i++) {
            Item item = new Item().setHasSubtypes(true).setRegistryName(MOD, "meta_" + i);
            ForgeRegistries.ITEMS.register(item);
            for (int meta = 0; meta < METAS; meta++) {
                item(root, "meta_" + i + "_" + meta);
                ModelLoader.setCustomModelResourceLocation(
                    item, meta, new ModelResourceLocation(MOD + ":meta_" + i + "_" + meta, "inventory")
                );
            }
        }

        manager = new StrataResourceManager(Map.of(), new MetadataSerializer());
        IResourcePack vanilla = new FileResourcePack(new File(assets));
        // mods ship as jars, which Strata indexes differently from folders
        Path jar = dir.resolve("mod.jar");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(jar)); Stream<Path> files = Files.walk(root)) {
            for (Path file : (Iterable<Path>) files.filter(Files::isRegularFile)::iterator) {
                zip.putNextEntry(new ZipEntry(dir.relativize(file).toString().replace('\\', '/')));
                Files.copy(file, zip);
                zip.closeEntry();
            }
        }
        IResourcePack mod = new FileResourcePack(jar.toFile());
        manager.begin();
        manager.add(vanilla, vanilla.getResourceDomains());
        manager.add(mod, mod.getResourceDomains());
        manager.publish(true);
        TextureMap map = new TextureMap("textures");
        shapes = new BlockModelShapes(new ModelManager(map));
        // mods such as Mekanism share one mapper between their machines
        StateMap machineMapper = new StateMap.Builder().ignore(Machine.POWERED).build();
        for (Block machine : machines) {
            shapes.registerBlockWithStateMapper(machine, machineMapper);
        }
        ModelLoader loader = load("manager");
        // as setupModelRegistry is, which bakes outside Forge's bake cache
        breaker.set(loader, breaker.declaredField(ModelLoader.class, "isLoading"), true);
        @SuppressWarnings("unchecked")
        Map<ModelResourceLocation, IModel> models = (Map<ModelResourceLocation, IModel>) breaker.get(
            loader, breaker.declaredField(ModelLoader.class, "stateModels")
        );
        Set<ResourceLocation> textures = new HashSet<>();
        ModelLoaderRegistry.getTextures().forEach(textures::add);
        Set<IModel> distinct = Collections.newSetFromMap(new IdentityHashMap<>());
        distinct.addAll(models.values());
        this.distinct = distinct.toArray(new IModel[0]);
        // keyed by string as TextureMap is, and looked up as ModelLoader's default texture getter does
        Map<String, TextureAtlasSprite> atlas = new HashMap<>();
        for (ResourceLocation texture : textures) {
            atlas.put(texture.toString(), new Sprite(texture.toString()));
        }
        TextureAtlasSprite missingno = new Sprite("missingno");
        sprites = location -> atlas.getOrDefault(location.toString(), missingno);
    }

    @TearDown
    public void tearDown() throws IOException {
        manager.begin();
        manager.publish(false);
        MoreFiles.deleteRecursively(dir, RecursiveDeleteOption.ALLOW_INSECURE);
    }

    /**
     * Bakes every distinct model loaded in setup as {@code setupModelRegistry} does, with a 16x16 sprite per texture.
     */
    @Benchmark
    public int bake(Threads threads) {
        int quads = 0;
        for (IBakedModel baked : bake(threads.count).models()) {
            quads += baked.getQuads(null, null, 0).size();
        }
        return quads;
    }

    private ModelBake.Baked bake(int threads) {
        ModelBake.Baked baked = new ModelBake(
            distinct, model -> model.bake(model.getDefaultState(), DefaultVertexFormats.ITEM, sprites),
            ModelLoader::bakedChildren
        ).run(threads, i -> { }, () -> { });
        for (Exception failure : baked.failures()) {
            if (failure != null) {
                throw new IllegalStateException(failure);
            }
        }
        return baked;
    }

    private static int hash(int hash, IBakedModel baked) {
        for (EnumFacing side : SIDES_AND_NULL) {
            for (BakedQuad quad : baked.getQuads(null, side, 0)) {
                hash = 31 * hash + Arrays.hashCode(quad.getVertexData());
                hash = 31 * hash + Objects.hash(quad.getTintIndex(), quad.getFace().ordinal(), quad.getSprite().getIconName(), quad.shouldApplyDiffuseLighting());
            }
        }
        return 31 * hash + Objects.hash(baked.getParticleTexture() == null ? null : baked.getParticleTexture().getIconName(), baked.isAmbientOcclusion(), baked.isGui3d());
    }

    private int[] hashes(int threads) {
        return Arrays.stream(bake(threads).models()).mapToInt(baked -> hash(0, baked)).toArray();
    }

    /**
     * Threads baking, the calling one included. One bakes inline as {@code cleanroom.serial} does.
     */
    @State(Scope.Benchmark)
    public static class Threads {

        @Param({ "1", "4", "8" })
        public int count;

        /**
         * Fails unless 20 parallel bakes each match the serial one, model for model.
         */
        @Setup
        public void setUp(ModelLoadBenchmark benchmark) {
            if (count == 1) {
                return;
            }
            int[] serial = benchmark.hashes(1);
            for (int run = 0; run < 20; run++) {
                if (!Arrays.equals(serial, benchmark.hashes(count))) {
                    throw new IllegalStateException("Bake " + run + " on " + count + " threads differs from the serial bake");
                }
            }
        }

    }

    private static final EnumFacing[] SIDES_AND_NULL = { null, EnumFacing.DOWN, EnumFacing.UP, EnumFacing.NORTH, EnumFacing.SOUTH, EnumFacing.WEST, EnumFacing.EAST };

    private static final class Sprite extends TextureAtlasSprite {

        // an item-like shape, opaque inside a circle and transparent outside
        private static final int[] PIXELS = new int[16 * 16];

        static {
            for (int y = 0; y < 16; y++) {
                for (int x = 0; x < 16; x++) {
                    PIXELS[y * 16 + x] = Math.hypot(x - 7.5, y - 7.5) < 7 ? 0xFF00FF00 : 0;
                }
            }
        }

        Sprite(String name) {
            super(name);
            setIconWidth(16);
            setIconHeight(16);
            initSprite(256, 256, 0, 0, false);
            setFramesTextureData(List.<int[][]>of(new int[][] { PIXELS }));
        }

    }

    /**
     * Maps every block state to its variant, as loading and {@code BlockModelShapes.reloadModels} each do.
     */
    @Benchmark
    public Map<IBlockState, ModelResourceLocation> map() {
        return shapes.getBlockStateMapper().putAllStateModelLocations();
    }

    /**
     * Loads every block's and item's models before textures stitch.
     */
    @Benchmark
    public ModelLoader load(Resolution resolution) {
        return load(resolution.mode);
    }

    /**
     * @param mode {@code serial} reads each file through the resource manager on one thread, and {@code parallel} reads
     *             them on {@code Parallelism.threads()} beside it
     */
    private ModelLoader load(String mode) {
        ModelLoader loader = new ModelLoader(manager, new TextureMap("textures"), shapes);
        // setupModelRegistry makes it before the load
        loader.getMissingModel();
        if (mode.equals("serial")) {
            System.setProperty("cleanroom.serial", "true");
        }
        try {
            loader.loadBlocks();
            loader.loadItemModels();
        } finally {
            System.clearProperty("cleanroom.serial");
        }
        return loader;
    }

    /**
     * Each variant's baked model, and the textures the load asked for.
     */
    private List<Integer> signature(ModelLoader loader) {
        Index.get().set(loader, Index.get().declaredField(ModelLoader.class, "isLoading"), true);
        @SuppressWarnings("unchecked")
        Map<ModelResourceLocation, IModel> models = (Map<ModelResourceLocation, IModel>) Index.get().get(
            loader, Index.get().declaredField(ModelLoader.class, "stateModels")
        );
        List<Map.Entry<ModelResourceLocation, IModel>> sorted = new ArrayList<>(models.entrySet());
        sorted.sort(Map.Entry.comparingByKey(Comparator.comparing(ModelResourceLocation::toString)));
        List<Integer> signature = new ArrayList<>();
        for (Map.Entry<ModelResourceLocation, IModel> entry : sorted) {
            IModel model = entry.getValue();
            signature.add(entry.getKey().hashCode());
            signature.add(hash(0, model.bake(model.getDefaultState(), DefaultVertexFormats.ITEM, sprites)));
        }
        Set<ResourceLocation> textures = new HashSet<>();
        ModelLoaderRegistry.getTextures().forEach(textures::add);
        signature.add(textures.hashCode());
        return signature;
    }

    /**
     * How the load reads its files.
     */
    @State(Scope.Benchmark)
    public static class Resolution {

        @Param({ "serial", "parallel" })
        public String mode;

        /**
         * Fails for {@code parallel} unless 20 loads each match the serial load.
         */
        @Setup
        public void setUp(ModelLoadBenchmark benchmark) {
            if (mode.equals("serial")) {
                return;
            }
            List<Integer> expected = benchmark.signature(benchmark.load("serial"));
            for (int run = 0; run < 20; run++) {
                if (!expected.equals(benchmark.signature(benchmark.load(mode)))) {
                    throw new IllegalStateException("Load " + run + " in mode " + mode + " differs from the serial load");
                }
            }
        }

    }

    private static final class Rotated extends Block {

        static final PropertyDirection FACING = BlockHorizontal.FACING;
        static final PropertyBool LIT = PropertyBool.create("lit");

        Rotated() {
            super(Material.ROCK);
        }

        @Override
        protected BlockStateContainer createBlockState() {
            return new BlockStateContainer(this, FACING, LIT);
        }

        @Override
        public int getMetaFromState(IBlockState state) {
            return 0;
        }

    }

    private static final class Retextured extends Block {

        static final PropertyInteger TYPE = PropertyInteger.create("type", 0, 3);

        Retextured() {
            super(Material.ROCK);
        }

        @Override
        protected BlockStateContainer createBlockState() {
            return new BlockStateContainer(this, TYPE, Rotated.FACING);
        }

        @Override
        public int getMetaFromState(IBlockState state) {
            return state.getValue(TYPE);
        }

    }

    private static final class Machine extends Block {

        static final PropertyBool ACTIVE = PropertyBool.create("active");
        static final PropertyBool POWERED = PropertyBool.create("powered");

        Machine() {
            super(Material.IRON);
        }

        @Override
        protected BlockStateContainer createBlockState() {
            return new BlockStateContainer(this, Rotated.FACING, ACTIVE, POWERED);
        }

        @Override
        public int getMetaFromState(IBlockState state) {
            return 0;
        }

    }

    private static final class Fence extends Block {

        static final Map<String, PropertyBool> SIDES = Map.of(
            "north", PropertyBool.create("north"), "east", PropertyBool.create("east"),
            "south", PropertyBool.create("south"), "west", PropertyBool.create("west")
        );

        Fence() {
            super(Material.WOOD);
        }

        @Override
        protected BlockStateContainer createBlockState() {
            return new BlockStateContainer(
                this, SIDES.get("north"), SIDES.get("east"), SIDES.get("south"), SIDES.get("west")
            );
        }

        @Override
        public int getMetaFromState(IBlockState state) {
            return 0;
        }

    }

}
