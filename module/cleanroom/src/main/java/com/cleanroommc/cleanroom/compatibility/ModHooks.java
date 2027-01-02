/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.compatibility;

import com.cleanroommc.cleanroom.common.crafting.CraftingPattern;
import com.cleanroommc.cleanroom.label.Labelable;
import com.cleanroommc.cleanroom.label.legacy.BiomeLabels;
import com.cleanroommc.cleanroom.label.legacy.OreLabels;
import com.cleanroommc.cleanroom.mod.ModLoading;
import com.cleanroommc.cleanroom.mod.forge.ForgeLifecycle;
import com.cleanroommc.cleanroom.util.Mapping;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;
import com.cleanroommc.vectra.api.multimap.ints.Int2ObjMultimap;
import zone.rong.imaginebreaker.Index;
import zone.rong.imaginebreaker.api.ImagineBreaker;

import com.google.common.collect.Iterators;
import com.google.common.eventbus.EventBus;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;
import org.jspecify.annotations.Nullable;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

import net.minecraft.creativetab.CreativeTabs;
import net.minecraft.init.Items;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.IRecipe;
import net.minecraft.nbt.NBTBase;
import net.minecraft.nbt.NBTPrimitive;
import net.minecraft.nbt.NBTTagByte;
import net.minecraft.nbt.NBTTagByteArray;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagDouble;
import net.minecraft.nbt.NBTTagFloat;
import net.minecraft.nbt.NBTTagInt;
import net.minecraft.nbt.NBTTagIntArray;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.nbt.NBTTagLong;
import net.minecraft.nbt.NBTTagShort;
import net.minecraft.nbt.NBTTagString;
import net.minecraft.util.NonNullList;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.registry.RegistryNamespaced;
import net.minecraft.world.biome.Biome;
import net.minecraftforge.common.BiomeDictionary;
import net.minecraftforge.common.crafting.IShapedRecipe;
import net.minecraftforge.fml.common.FMLModContainer;
import net.minecraftforge.fml.common.LoaderState;
import net.minecraftforge.fml.common.ModContainer;
import net.minecraftforge.fml.common.registry.ForgeRegistries;
import net.minecraftforge.oredict.OreDictionary;
import net.minecraftforge.registries.ForgeRegistry;

import java.io.StringReader;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

import static com.cleanroommc.cleanroom.unify.MachineRecipes.type;

/**
 * Call targets for the per-mod transformers in this package, loaded by the game loader so they can name game types.
 */
@SuppressWarnings("unused")
public final class ModHooks {

    private static final ImagineBreaker IB = Index.get();
    private static final Pattern TYPED_CONSTANT = Pattern.compile("( LDC -?(?:[0-9][0-9.E-]*|Infinity|NaN))[DFL](?= "
                    + "|$)");
    private static final Obj2ObjMap<List<?>, Fuels> FUELS = Obj2ObjMap.concurrentIdentity();
    private static final ThreadLocal<SeenTuples> SEEN_TUPLES = new ThreadLocal<>();
    /**
     * Empty until the first filter of a refresh asks
     */
    private static final ThreadLocal<NonNullList<ItemStack>> FILTERED_STACKS = new ThreadLocal<>();
    // Guarded by itself
    private static final Obj2ObjOrderedMap<Biome, Set<BiomeDictionary.Type>> OTG_TYPES = Obj2ObjMap.linked();
    private static final ThreadLocal<Obj2ObjMap<Object, Collection<?>>> IC2_NODES = ThreadLocal.withInitial(Obj2ObjMap::identity);
    private static final ClassValue<MethodHandle[]> TUPLE_STACKS = new ClassValue<>() {

        @Override
        protected MethodHandle[] computeValue(Class<?> type) {
            MethodHandle[] stacks = new MethodHandle[3];
            for (int i = 0; i < 3; i++) {
                try {
                    stacks[i] = IB.trustedLookup()
                            .findGetter(type, "stack" + i, ItemStack.class)
                            .asType(MethodType.methodType(ItemStack.class, Object.class));
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
            }
            return stacks;
        }

    };

    private static @Nullable RecipesByOutput recipesByOutput;
    private static @Nullable RemovedOutputs removedOutputs;
    private static volatile @Nullable Map<?, ?> swampCanopy;

    private static volatile Field stringReaderSource;
    private static volatile Field stringReaderNext;
    private static volatile MethodHandle ic2GetAll;

    private ModHooks() { }

    /**
     * IC2's {@code UuGraph.getAll(input)}, found once per input object while a calculation spreads UU values. Inputs
     * name nodes that exist before values spread, so the answer holds until the calculation ends.
     */
    public static @Nullable Collection<?> ic2Nodes(Object input) throws Throwable {
        Obj2ObjMap<Object, Collection<?>> known = IC2_NODES.get();
        Collection<?> nodes = known.get(input);
        if (nodes == null) {
            MethodHandle getAll = ic2GetAll;
            if (getAll == null) {
                Class<?> graph = Class.forName("ic2.core.uu.UuGraph", false, input.getClass().getClassLoader());
                getAll = IB.trustedLookup()
                        .findStatic(graph, "getAll", MethodType.methodType(Collection.class, input.getClass()))
                        .asType(MethodType.methodType(Collection.class, Object.class));
                ic2GetAll = getAll;
            }
            nodes = (Collection<?>) getAll.invokeExact(input);
            if (nodes != null) {
                known.put(input, nodes);
            }
        }
        return nodes;
    }

    public static @Nullable Map<?, ?> swampCanopy() {
        return swampCanopy;
    }

    public static void swampCanopy(Map<?, ?> built) {
        swampCanopy = built;
    }

    /**
     * The {@code (ingredient, nbtMatch)} pairs of {@code outputs} that can match {@code stack}. A plain stack only
     * matches its own item, so those are found by item, and every other ingredient is always tried.
     */
    public static Iterator<?> craftTweakerOutputs(List<? extends Map.Entry<?, ?>> outputs, Object stack)
            throws Throwable {
        RemovedOutputs known = removedOutputs;
        if (known == null || known.outputs() != outputs) {
            ClassLoader loader = stack.getClass().getClassLoader();
            Class<?> plain = Class.forName("crafttweaker.mc1120.item.MCItemStack", false, loader);
            MethodHandle internal = IB.trustedLookup()
                    .findVirtual(Class.forName("crafttweaker.api.item.IIngredient", false, loader), "getInternal",
                            MethodType.methodType(Object.class))
                    .asType(MethodType.methodType(Object.class, Object.class));
            known = new RemovedOutputs(outputs, internal, Obj2ObjMap.identity(), new ArrayList<>());
            for (Map.Entry<?, ?> output : outputs) {
                if (output.getKey().getClass() == plain) {
                    ItemStack removed = (ItemStack) (Object) internal.invokeExact((Object) output.getKey());
                    known.byItem().computeIfAbsent(removed.getItem(), _ -> new ArrayList<>()).add(output);
                } else {
                    known.others().add(output);
                }
            }
            removedOutputs = known;
        }
        Item item = ((ItemStack) (Object) known.internal().invokeExact(stack)).getItem();
        List<Map.Entry<?, ?>> same = known.byItem().getOrDefault(item, List.of());
        return known.others().isEmpty()
                ? same.iterator()
                : Iterators.concat(same.iterator(), known.others().iterator());
    }

    public static void craftTweakerForgetOutputs() {
        removedOutputs = null;
    }

    /**
     * {@code location.matches(pattern)} for OpenComputers' {@code ^namespace:name#.*}.
     */
    public static boolean openComputersModel(String location, String pattern) {
        return location.startsWith(pattern.substring(1, pattern.length() - 2));
    }

    /**
     * The names of the recipes that make {@code stack}'s item, in the registry's order.
     */
    public static synchronized Set<ResourceLocation> thaumcraftRecipes(
            RegistryNamespaced<ResourceLocation, IRecipe> registry, ItemStack stack) {
        int changes = ((ForgeRegistry<IRecipe>) ForgeRegistries.RECIPES).changes();
        // A mod's outputs may settle between load stages without a change to the registry
        LoaderState state = ForgeLifecycle.current().state();
        RecipesByOutput known = recipesByOutput;
        if (known == null || known.changes() != changes || known.state() != state) {
            Obj2ObjMap<Item, Set<ResourceLocation>> names = Obj2ObjMap.identity();
            for (ResourceLocation name : registry.getKeys()) {
                IRecipe recipe = registry.getObject(name);
                ItemStack output = recipe == null ? null : recipe.getRecipeOutput();
                if (output != null) {
                    names.computeIfAbsent(output.getItem(), _ -> new LinkedHashSet<>()).add(name);
                }
            }
            known = new RecipesByOutput(changes, state, names);
            recipesByOutput = known;
        }
        return known.names().getOrDefault(stack.getItem(), Set.of());
    }

    public static void itemFiltersShare() {
        FILTERED_STACKS.set(NonNullList.create());
    }

    public static void itemFiltersForget() {
        FILTERED_STACKS.remove();
    }

    /**
     * Every stack the creative search lists, which Item Filters only reads.
     */
    public static NonNullList<ItemStack> itemFiltersStacks() {
        NonNullList<ItemStack> stacks = FILTERED_STACKS.get();
        if (stacks == null) {
            stacks = NonNullList.create();
        }
        if (stacks.isEmpty()) {
            for (Item item : Item.REGISTRY) {
                item.getSubItems(CreativeTabs.SEARCH, stacks);
            }
        }
        return stacks;
    }

    public static void ic2ForgetNodes() {
        IC2_NODES.remove();
    }

    /**
     * Ender IO's {@code seen.contains(tuple)} while splitting an alloy recipe, which adds {@code tuple} when it answers
     * false as Ender IO then does. Combinations sit in buckets by their items, and only one bucket is compared.
     */
    public static boolean enderIOSeen(List<?> seen, Object tuple) throws Throwable {
        SeenTuples known = SEEN_TUPLES.get();
        if (known == null || known.list() != seen) {
            known = new SeenTuples(seen, Int2ObjMultimap.list());
            SEEN_TUPLES.set(known);
        }
        int key = 0;
        for (MethodHandle stack : TUPLE_STACKS.get(tuple.getClass())) {
            ItemStack item = (ItemStack) stack.invokeExact(tuple);
            key += item.isEmpty() ? 0 : System.identityHashCode(item.getItem());
        }
        if (known.buckets().containsEntry(key, tuple)) {
            return true;
        }
        known.buckets().put(key, tuple);
        return false;
    }

    /**
     * The elements of an MCreator mod that override {@code addFuel}, in order. The others always answer 0.
     */
    public static List<?> mcreatorFuels(List<?> elements) {
        Fuels known = FUELS.get(elements);
        if (known != null && known.size() == elements.size()) {
            return known.elements();
        }
        List<Object> overriding = new ArrayList<>();
        for (Object element : elements) {
            if (addsFuel(element.getClass())) {
                overriding.add(element);
            }
        }
        FUELS.put(elements, new Fuels(elements.size(), overriding));
        return overriding;
    }

    public static RecipeInputIndex enderIORecipeIndex() {
        return new RecipeInputIndex(Items.AIR);
    }

    /**
     * Drops the vertices of every rotation but the first from each node of a PTRLib model. PTRLib bakes rotation 0 into
     * its VBOs and rotates on the GPU, so only the model's own constructor reads the other rotations.
     */
    public static void ptrLibTrimVertices(Map<?, ?> nodes) {
        for (Object node : nodes.values()) {
            Object[] vertices = (Object[]) IB.get(node, PtrLibNode.VERTICES);
            Arrays.fill(vertices, 1, vertices.length, null);
        }
    }

    /**
     * Shares the UVs and normals of a baked Project Red gate model with every other baked model, and its positions
     * within the model. Project Red bakes 48 orientations of each gate part and never changes them afterwards.
     */
    public static void projectRedShare(Object model) {
        Map<Object, Object> positions = new HashMap<>();
        for (Object vertex : (Object[]) IB.get(model, CCModelFields.VERTS)) {
            Object position = IB.get(vertex, CCModelFields.VEC);
            IB.set(vertex, CCModelFields.VEC, positions.computeIfAbsent(CCModelFields.key(position), _ -> position));
            Object uv = IB.get(vertex, CCModelFields.UV);
            Object key = new SharedUV(IB.getDouble(uv, CCModelFields.U), IB.getDouble(uv, CCModelFields.V), IB.getInt(
                            uv, CCModelFields.TEX));
            IB.set(vertex, CCModelFields.UV, CCModelFields.SHARED.computeIfAbsent(key, _ -> uv));
        }
        for (Object attribute : (List<?>) IB.get(model, CCModelFields.ATTRIBUTES)) {
            if (attribute instanceof Object[] normals
                    && normals.getClass().getComponentType() == CCModelFields.VECTOR) {
                for (int i = 0; i < normals.length; i++) {
                    Object normal = normals[i];
                    if (normal != null) {
                        normals[i] = CCModelFields.SHARED.computeIfAbsent(CCModelFields.key(normal), _ -> normal);
                    }
                }
            }
        }
    }

    /**
     * The index of the first {@code setSprinting(Z)V} call after {@code entry}, or {@code entry + 130} so Better
     * Sprinting's own check fails as before when there is none.
     */
    public static int betterSprintingCall(int entry, MethodNode method) {
        String setSprinting = Mapping.name("setSprinting", "func_70031_b", "f");
        AbstractInsnNode[] instructions = method.instructions.toArray();
        for (int i = entry; i < instructions.length; i++) {
            if (instructions[i] instanceof MethodInsnNode call
                    && call.desc.equals("(Z)V")
                    && call.name.equals(setSprinting)) {
                return i;
            }
        }
        return entry + 130;
    }

    /**
     * Adds Enchantment Control's names to {@code Locale.properties} before each return of
     * {@code loadLocaleDataFiles}, which Strata's language loading returns from early.
     */
    public static boolean enchantmentControlLocale(ClassNode locale) {
        String propertiesName = Mapping.name("properties", "field_135032_a", "a");
        String load = Mapping.name("loadLocaleDataFiles", "func_135022_a", "a");
        FieldNode properties = locale.fields
                .stream()
                .filter(field -> field.name.equals(propertiesName))
                .findFirst()
                .orElse(null);
        if (properties == null) {
            return false;
        }
        boolean patched = false;
        for (MethodNode method : locale.methods) {
            if (!method.name.equals(load) || !method.desc.endsWith(";Ljava/util/List;)V")) {
                continue;
            }
            for (AbstractInsnNode instruction : method.instructions.toArray()) {
                if (instruction.getOpcode() == Opcodes.RETURN) {
                    InsnList call = new InsnList();
                    call.add(new VarInsnNode(Opcodes.ALOAD, 2));
                    call.add(new VarInsnNode(Opcodes.ALOAD, 0));
                    call.add(new FieldInsnNode(Opcodes.GETFIELD, locale.name, properties.name, properties.desc));
                    call.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "austeretony/enchcontrol/common/core/ECHooks",
                            "loadCustomLocalization", "(Ljava/util/List;Ljava/util/Map;)V", false));
                    method.instructions.insertBefore(instruction, call);
                    patched = true;
                }
            }
        }
        return patched;
    }

    /**
     * LagGoggles retargets calls without setting {@code MethodInsnNode.itf}.
     */
    public static boolean isInterface(int opcode) {
        return opcode == Opcodes.INVOKEINTERFACE;
    }

    /**
     * Forge Multipart hands internal names to {@code Type.getType}, which ASM 9 rejects.
     */
    public static Type getType(String descriptor) {
        try {
            return Type.getType(descriptor);
        } catch (IllegalArgumentException e) {
            return Type.getObjectType(descriptor);
        }
    }

    /**
     * Hwyla's plugin order, with its own plugins first and each group sorted by name.
     */
    public static int hwylaPluginOrder(Map.Entry<Class<?>, ?> left, Map.Entry<Class<?>, ?> right) {
        String leftName = left.getKey().getCanonicalName();
        String rightName = right.getKey().getCanonicalName();
        int own = Boolean.compare(!leftName.startsWith("mcp.mobius.waila"), !rightName.startsWith("mcp.mobius.waila"));
        return own != 0 ? own : leftName.compareToIgnoreCase(rightName);
    }

    /**
     * Recurrent Complex's guess at the NBT type a JSON value came from, for Gson versions that parse numbers lazily and
     * write typed values as objects.
     */
    public static Class<? extends NBTBase> nbtType(JsonElement element) {
        if (element.isJsonArray()) {
            JsonArray array = element.getAsJsonArray();
            if (array.isEmpty()) {
                return NBTTagList.class;
            }
            boolean allByte = true;
            boolean allInt = true;
            for (JsonElement entry : array) {
                Number number = entry.isJsonPrimitive() && entry.getAsJsonPrimitive().isNumber()
                        ? entry.getAsNumber()
                        : null;
                allByte &= number instanceof Byte;
                allInt &= number instanceof Integer;
            }
            return allByte ? NBTTagByteArray.class : allInt ? NBTTagIntArray.class : NBTTagList.class;
        }
        if (element.isJsonObject()) {
            JsonPrimitive type = element.getAsJsonObject().getAsJsonPrimitive("nbtType");
            return switch (type == null ? "" : type.getAsString()) {
                case "int" -> NBTTagInt.class;
                case "long" -> NBTTagLong.class;
                case "short" -> NBTTagShort.class;
                case "float" -> NBTTagFloat.class;
                case "double" -> NBTTagDouble.class;
                case "byte" -> NBTTagByte.class;
                case "list" -> NBTTagList.class;
                case "string" -> NBTTagString.class;
                default -> NBTTagCompound.class;
            };
        }
        if (element.isJsonPrimitive()) {
            JsonPrimitive primitive = element.getAsJsonPrimitive();
            if (primitive.isString()) {
                return NBTTagString.class;
            }
            if (primitive.isNumber()) {
                return NBTPrimitive.class;
            }
        }
        return null;
    }

    /**
     * Recurrent Complex reads {@code StringReader.next}, which Java 24 moved into the reader that
     * {@code StringReader} wraps.
     */
    public static int index(StringReader reader) throws NoSuchFieldException {
        if (stringReaderNext == null) {
            Field source = StringReader.class.getDeclaredField("r");
            stringReaderNext = IB.get(reader, source).getClass().getDeclaredField("next");
            stringReaderSource = source;
        }
        return IB.getInt(IB.get(reader, stringReaderSource), stringReaderNext);
    }

    /**
     * CraftTweaker mirrors a shaped recipe up and down as well as left and right, which a pattern can't describe.
     */
    public static @Nullable CraftingPattern craftTweakerPattern(IShapedRecipe recipe, boolean mirrored) {
        return mirrored
                ? null
                : new CraftingPattern.Shaped(recipe.getRecipeWidth(), recipe.getRecipeHeight(), recipe.getIngredients(),
                        false);
    }

    /**
     * CraftTweaker's recipe text without its {@code .withTag(...)} parts.
     */
    public static String withoutTags(String text) {
        int at = text.indexOf(".withTag(");
        if (at < 0) {
            return text;
        }
        StringBuilder out = new StringBuilder(text.length());
        int from = 0;
        while (at >= 0) {
            out.append(text, from, at);
            int depth = 0;
            char quote = 0;
            int i = at + ".withTag".length();
            for (; i < text.length(); i++) {
                char c = text.charAt(i);
                if (quote != 0) {
                    if (c == '\\') {
                        i++;
                    } else if (c == quote) {
                        quote = 0;
                    }
                } else if (c == '"' || c == '\'') {
                    quote = c;
                } else if (c == '(') {
                    depth++;
                } else if (c == ')' && --depth == 0) {
                    break;
                }
            }
            from = Math.min(i + 1, text.length());
            at = text.indexOf(".withTag(", from);
        }
        return out.append(text, from, text.length()).toString();
    }

    /**
     * Logistics Pipes' method text as ASM 5's {@code Textifier} prints it, which its checksums were taken from. Later
     * versions add {@code (itf)} to interface calls and a type suffix to {@code long}, {@code float} and
     * {@code double} constants.
     */
    public static String logisticsPipesText(String text) {
        return TYPED_CONSTANT.matcher(text.replace(" (itf)", "")).replaceAll("$1");
    }

    /**
     * The bus a mod's container received, which SuperMartijn642's Core Lib read from {@code LoadController}'s
     * removed {@code eventChannels}.
     */
    public static @Nullable EventBus modEventBus(String modId) {
        ModContainer mod = ModLoading.named().get(modId);
        return mod instanceof FMLModContainer
                ? (EventBus) IB.get(mod, IB.declaredField(FMLModContainer.class, "eventBus"))
                : null;
    }

    /**
     * Open Terrain Generator's {@code BiomeDictionary.addTypes}, for biomes it creates when a world loads. The types
     * show in {@code BiomeDictionary} at once and reach the biome labels on the next bake.
     */
    public static void openTerrainGeneratorTypes(Biome biome, BiomeDictionary.Type... types) {
        synchronized (OTG_TYPES) {
            OTG_TYPES.computeIfAbsent(biome, _ -> new LinkedHashSet<>()).addAll(List.of(types));
        }
        BiomeLabels.show(biome, types);
    }

    /**
     * The biome kind's entries for the types {@link #openTerrainGeneratorTypes} took, on each bake.
     */
    public static void openTerrainGeneratorLabels(Labelable.Editor<Biome> editor) {
        synchronized (OTG_TYPES) {
            OTG_TYPES.forEach((biome, types) -> {
                for (BiomeDictionary.Type type : types) {
                    editor.label(BiomeLabels.label(type)).add(biome);
                }
            });
        }
    }

    /**
     * Open Terrain Generator clears {@code BiomeDictionary} through the maps of its declared fields, which Labels
     * replaced, to drop the types of the biomes it unregistered.
     */
    public static Field[] openTerrainGeneratorFields(Class<?> owner) {
        if (owner == BiomeDictionary.class) {
            synchronized (OTG_TYPES) {
                OTG_TYPES.removeIf((biome, _) -> !ForgeRegistries.BIOMES.containsValue(biome));
                BiomeLabels.reset();
                OTG_TYPES.forEach((biome, types) -> BiomeLabels.show(biome,
                        types.toArray(BiomeDictionary.Type[]::new)));
            }
        }
        return new Field[0];
    }

    /**
     * GroovyScript reloads its scripts in a running game, and undoes and repeats their ore dictionary changes there.
     */
    public static void groovyScriptRegisterOre(String name, ItemStack stack) {
        OreLabels.late(() -> OreDictionary.registerOre(name, stack));
    }

    public static boolean groovyScriptRemoveOres(List<ItemStack> ores, Predicate<ItemStack> removed) {
        int before = ores.size();
        OreLabels.late(() -> ores.removeIf(removed));
        return ores.size() != before;
    }

    /**
     * CraftTweaker's ore dictionary actions, which run once while mods load and again when ZenRecipeReloading reloads
     * scripts in a running game.
     */
    public static void craftTweakerRegisterOre(String name, ItemStack stack) {
        if (OreLabels.settled()) {
            groovyScriptRegisterOre(name, stack);
        } else {
            OreDictionary.registerOre(name, stack);
        }
    }

    public static boolean craftTweakerRemoveOre(List<ItemStack> ores, Object stack) {
        return craftTweakerRemoveOres(ores, ore -> ore == stack);
    }

    public static boolean craftTweakerRemoveOres(List<ItemStack> ores, Predicate<ItemStack> removed) {
        return OreLabels.settled() ? groovyScriptRemoveOres(ores, removed) : ores.removeIf(removed);
    }

    /**
     * ZenRecipeReloading's reads of {@code OreDictionary.stackToId}, which Cleanroom keeps empty.
     */
    public static Object zenRecipeReloadingOreIds(Map<?, ?> ids, Object hash) {
        Object found = ids.get(hash);
        return found == null ? new ArrayList<>() : found;
    }

    /**
     * WanionLib's {@code itemStackHasOres}.
     */
    public static boolean wanionHasOres(ItemStack stack) {
        return !stack.isEmpty() && OreDictionary.getOreIDs(stack).length > 0;
    }

    /**
     * BiomeTweaker's {@code BiomeHelper.modifyBiomeDicType}, which its scripts may call at any time.
     */
    public static void biomeTweakerType(@Nullable Biome biome, BiomeDictionary.Type type, boolean remove) {
        if (biome == null) {
            return;
        }
        if (remove) {
            BiomeLabels.remove(biome, List.of(type));
        } else if (OreLabels.settled()) {
            openTerrainGeneratorTypes(biome, type);
        } else {
            BiomeDictionary.addTypes(biome, type);
        }
    }

    /**
     * BiomeTweaker's {@code BiomeHelper.removeAllBiomeDicType}.
     */
    public static void biomeTweakerClear(@Nullable Biome biome) {
        if (biome != null) {
            BiomeLabels.remove(biome, BiomeLabels.types(biome));
        }
    }

    /**
     * Whether more than one class from {@code type} up declares {@code addFuel}, so it overrides the base element's.
     */
    private static boolean addsFuel(Class<?> type) {
        int declaring = 0;
        for (Class<?> at = type; at != null; at = at.getSuperclass()) {
            for (Method method : at.getDeclaredMethods()) {
                if (method.getName().equals("addFuel") && method.getParameterCount() == 1) {
                    declaring++;
                    break;
                }
            }
        }
        return declaring != 1;
    }

    private record SeenTuples(List<?> list, Int2ObjMultimap<Object> buckets) { }

    private record Fuels(int size, List<?> elements) { }

    private record SharedUV(double u, double v, int tex) { }

    private record RemovedOutputs(List<?> outputs,
            MethodHandle internal,
            Obj2ObjMap<Item, List<Map.Entry<?, ?>>> byItem,
            List<Map.Entry<?, ?>> others) { }

    private record RecipesByOutput(int changes, LoaderState state, Obj2ObjMap<Item, Set<ResourceLocation>> names) { }

    private record SharedVector(double x, double y, double z) { }

    private static final class PtrLibNode {

        static final Field VERTICES = IB.declaredField(
                type("com.mia.craftstudio.minecraft.CraftStudioModelWrapper$NodeWrapper"), "vertices");

    }

    private static final class CCModelFields {

        static final Class<?> VECTOR = type("codechicken.lib.vec.Vector3");
        static final Field VERTS = IB.declaredField(type("codechicken.lib.render.CCModel"), "verts");
        static final Field ATTRIBUTES = IB.declaredField(type("codechicken.lib.render.CCModel"), "attributes");
        static final Field VEC = IB.declaredField(type("codechicken.lib.vec.Vertex5"), "vec");
        static final Field UV = IB.declaredField(type("codechicken.lib.vec.Vertex5"), "uv");
        static final Field U = IB.declaredField(type("codechicken.lib.vec.uv.UV"), "u");
        static final Field V = IB.declaredField(type("codechicken.lib.vec.uv.UV"), "v");
        static final Field TEX = IB.declaredField(type("codechicken.lib.vec.uv.UV"), "tex");
        static final Field X = IB.declaredField(VECTOR, "x");
        static final Field Y = IB.declaredField(VECTOR, "y");
        static final Field Z = IB.declaredField(VECTOR, "z");
        static final Obj2ObjMap<Object, Object> SHARED = Obj2ObjMap.concurrent();

        static SharedVector key(Object vector) {
            return new SharedVector(IB.getDouble(vector, X), IB.getDouble(vector, Y), IB.getDouble(vector, Z));
        }

    }

}
