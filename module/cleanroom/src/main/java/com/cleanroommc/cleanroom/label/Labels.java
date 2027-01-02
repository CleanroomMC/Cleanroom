/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.label;

import com.cleanroommc.cleanroom.compatibility.ModHooks;
import com.cleanroommc.cleanroom.compatibility.unify.UniDictConfig;
import com.cleanroommc.cleanroom.event.Event;
import com.cleanroommc.cleanroom.event.Events;
import com.cleanroommc.cleanroom.label.legacy.BiomeLabels;
import com.cleanroommc.cleanroom.label.legacy.OreLabels;
import com.cleanroommc.cleanroom.strata.StrataPipeline;
import com.cleanroommc.cleanroom.strata.StrataRegistry;
import com.cleanroommc.cleanroom.strata.StrataSystem;
import com.cleanroommc.cleanroom.strata.Vein;
import com.cleanroommc.cleanroom.strata.event.VeinChangedEvent;
import com.cleanroommc.cleanroom.unify.Unification;
import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.cleanroom.util.Namespaced;

import com.google.gson.JsonParseException;
import com.google.gson.JsonSyntaxException;
import org.jspecify.annotations.Nullable;

import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.IBlockState;
import net.minecraft.entity.EntityLiving;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.monster.IMob;
import net.minecraft.entity.passive.EntityAnimal;
import net.minecraft.init.Biomes;
import net.minecraft.init.Blocks;
import net.minecraft.init.Items;
import net.minecraft.item.Item;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemBoat;
import net.minecraft.item.ItemDoor;
import net.minecraft.item.ItemFood;
import net.minecraft.item.ItemHoe;
import net.minecraft.item.ItemStack;
import net.minecraft.item.ItemSword;
import net.minecraft.item.ItemTool;
import net.minecraft.world.biome.Biome;
import net.minecraftforge.common.BiomeDictionary;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidRegistry;
import net.minecraftforge.fml.common.registry.EntityEntry;
import net.minecraftforge.fml.common.registry.ForgeRegistries;
import net.minecraftforge.fml.relauncher.Side;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * The built-in {@link Labelable} families and generic element lookup shortcuts.
 * {@snippet lang = java:
 * Set<Label<ItemStack>> onStack = Labels.of(stack);
 * if (Labels.has("cleanroom:ingots/iron", stack)) { }
 * }
 * <p>
 * {@link Labelable#byId} and {@link Labelable#all} query the families initialized so far.
 * Build one with {@link Labelable#forRegistry}, {@link Labelable#of} or {@link Labelable#selecting}.
 * Register it during setup and edit it through
 * {@link com.cleanroommc.cleanroom.strata.event.StrataSetupEvent#labels} before the registry freezes.
 * <p>
 * Use {@link LabelEntry#builder} for contributions, {@link NbtTest} for stack tags and
 * {@link LabelIngredient} to match a live item label in recipes.
 */
public final class Labels {

    /**
     * {@code OreDictionary.WILDCARD_VALUE}: an item element matching every metadata value.
     */
    public static final int WILDCARD = Short.MAX_VALUE;
    /**
     * Namespace for shared vocabulary across every kind, such as {@code cleanroom:ingots/iron}.
     */
    public static final String SHARED = "cleanroom";
    public static final Labelable<ItemStack> ITEM = new LabelableImpl<>(Labelable.selecting("minecraft:item",
                    ItemStack.class, ItemSupport::items, ItemSupport::itemName)
                    .universe(() -> LabelableImpl.registryNames(ForgeRegistries.ITEMS))
                    .classOf(stack -> stack.getItem().getClass())
                    .flag("food", stack -> stack.getItem() instanceof ItemFood)
                    .flag("block", stack -> stack.getItem() instanceof ItemBlock)
                    .query("tool",
                            tool -> stack -> {
                                Set<String> classes = stack.getItem().getToolClasses(oneMeta(stack));
                                return tool == null ? !classes.isEmpty() : classes.contains(tool);
                            })
                    .flag("burns", stack -> intrinsicBurnTime(oneMeta(stack)) > 0)
                    .after(Unification.RULES)
                    .sync(),
            new LabelableImpl.Internal<ItemStack>()
                    .widen(ItemSupport::everyMeta)
                    .tests()
                    .layout(ItemSupport.ItemLayout::new)
                    .arrange(Unification::arranger)
                    .entries(OreLabels::code)
                    .edits(OreLabels::edits)
                    .edits(UniDictConfig::entries));
    public static final Labelable<IBlockState> BLOCK = Labelable
            .selecting("minecraft:block", IBlockState.class, ItemSupport::states, ItemSupport::stateName)
            .universe(() -> LabelableImpl.registryNames(ForgeRegistries.BLOCKS))
            .classOf(state -> state.getBlock().getClass())
            .query("harvest_tool",
                    tool -> state -> {
                        String required = state.getBlock().getHarvestTool(state);
                        return tool == null ? required != null : tool.equals(required);
                    })
            .query("harvest_level", level -> {
                int target = parseIntQuery("harvest_level", level);
                return state -> state.getBlock().getHarvestLevel(state) == target;
            })
            .flag("tile_entity", state -> state.getBlock().hasTileEntity(state))
            .flag("full_cube", IBlockState::isFullCube)
            .sync()
            .build();
    public static final Labelable<Fluid> FLUID = new LabelableImpl<>(Labelable.of("minecraft:fluid", Fluid.class,
                    FluidRegistry::getFluid, Fluid::getName)
                    .universe(() -> FluidRegistry.getRegisteredFluids().keySet())
                    .classOf(Fluid::getClass)
                    .key(Fluid::getName)
                    .flag("gaseous", Fluid::isGaseous)
                    .query("luminosity", value -> {
                        if (value == null) {
                            return fluid -> fluid.getLuminosity() > 0;
                        }
                        int target = parseIntQuery("luminosity", value);
                        return fluid -> fluid.getLuminosity() == target;
                    })
                    .sync(),
            new LabelableImpl.Internal<Fluid>().current(fluid -> Objects.requireNonNullElse(
                    FluidRegistry.getFluid(fluid.getName()), fluid)));
    public static final Labelable<EntityEntry> ENTITY = Labelable
            .forRegistry("minecraft:entity", EntityEntry.class, () -> ForgeRegistries.ENTITIES)
            .classOf(EntityEntry::getEntityClass)
            .flag("living", entry -> EntityLivingBase.class.isAssignableFrom(entry.getEntityClass()))
            .flag("mob", entry -> EntityLiving.class.isAssignableFrom(entry.getEntityClass()))
            .flag("animal", entry -> EntityAnimal.class.isAssignableFrom(entry.getEntityClass()))
            .flag("monster", entry -> IMob.class.isAssignableFrom(entry.getEntityClass()))
            .sync()
            .build();
    public static final Labelable<Biome> BIOME = new LabelableImpl<>(Labelable.forRegistry("minecraft:biome",
                    Biome.class, () -> ForgeRegistries.BIOMES)
                    .sync(),
            new LabelableImpl.Internal<Biome>()
                    .entries(BiomeLabels::code)
                    .entries(ModHooks::openTerrainGeneratorLabels)
                    .edits(BiomeLabels::edits));

    private static final List<Labelable<?>> BUILT_IN = List.of(ITEM, BLOCK, FLUID, ENTITY, BIOME);
    private static final Namespaced LABEL_EMPTY = new Identifier("cleanroom", "label_empty");
    private static final Namespaced LABEL_CONTAINS = new Identifier("cleanroom", "label_contains");

    private static List<Vein<?, ?>> registered = List.of();

    static {
        Events.on(VeinChangedEvent.class).at(Event.Priority.HIGHEST).listen(event -> {
            if (event.vein() == ITEM.vein()) {
                OreLabels.install(() -> legacyView(ITEM));
            } else if (event.vein() == BIOME.vein()) {
                BiomeLabels.install(() -> legacyView(BIOME));
            }
        });
    }

    private Labels() { }

    /**
     * Every label on {@code element} in its {@link Labelable}'s live index.
     *
     * @throws IllegalStateException if no unique {@link Labelable} matches {@code element}'s runtime type
     */
    public static <T> Set<Label<T>> of(T element) {
        return LabelableImpl.forElement(element).labelSet(element);
    }

    /**
     * Whether {@code element} belongs to the label named {@code labelId} in its {@link Labelable}'s live index.
     *
     * @throws IllegalStateException if no unique {@link Labelable} matches {@code element}'s runtime type
     */
    public static <T> boolean has(String labelId, T element) {
        LabelableImpl<T> kind = LabelableImpl.forElement(element);
        return kind.live().has(kind.label(labelId), element);
    }

    /**
     * Called before mod listeners run in {@code StrataLifecycle.setup}.
     */
    public static void register(StrataRegistry registry) {
        BiomeDictionary.hasAnyType(Biomes.PLAINS);
        registry.register("cleanroom", Unification.RULES);
        for (Labelable<?> kind : BUILT_IN) {
            registry.register("cleanroom", kind.vein());
        }
        registry.conditions().register(LABEL_EMPTY, (condition, _) -> {
            Namespaced id = Identifier.parse(condition.string("kind", "minecraft:item"));
            Labelable<?> kind = Labelable.byId(id);
            if (kind == null) {
                throw new JsonSyntaxException("Unknown label kind: " + id);
            }
            return empty(kind, Identifier.parse(condition.string("label")));
        });
        registry.conditions().register(LABEL_CONTAINS, (condition, _) -> {
            Namespaced id = Identifier.parse(condition.string("kind", "minecraft:item"));
            Labelable<?> kind = Labelable.byId(id);
            if (kind == null) {
                throw new JsonSyntaxException("Unknown label kind: " + id);
            }
            return contains(kind, Identifier.parse(condition.string("label")), condition.string("value"));
        });
    }

    /**
     * Called after mod listeners run in {@code StrataLifecycle.setup}.
     */
    public static void registered(StrataRegistry registry) {
        List<Vein<?, ?>> veins = registry.veins();
        List<Vein<?, ?>> kinds = new ArrayList<>();
        for (Labelable<?> kind : Labelable.all()) {
            if (veins.contains(kind.vein())) {
                kinds.add(kind.vein());
            }
        }
        Vein<?, ?>[] readVeins = kinds.toArray(Vein<?, ?>[]::new);
        registry.conditions().reads(LABEL_EMPTY, readVeins);
        registry.conditions().reads(LABEL_CONTAINS, readVeins);
        registered = List.copyOf(kinds);
    }

    /**
     * Called when mods finish loading. Freezes legacy writes.
     */
    public static void settle() {
        ForgeRegistries.BIOMES.getValuesCollection().forEach(BiomeDictionary::getTypes);
        StrataSystem.pipeline().prepareNow(registered);
        OreLabels.settle();
    }

    private static <T> LabelIndex<T> legacyView(Labelable<T> kind) {
        Side side = StrataSystem.sync() != null ? Side.SERVER : Side.CLIENT;
        return kind.vein().schema() == null ? kind.live() : kind.vein().live(side);
    }

    private static <T> boolean empty(Labelable<T> kind, Namespaced label) {
        LabelIndex<T> index = StrataPipeline.preparing() ? kind.vein().prepared() : kind.live();
        return index.isEmpty(kind.label(label));
    }

    private static <T> boolean contains(Labelable<T> kind, Namespaced label, String value) {
        LabelIndex<T> index = StrataPipeline.preparing() ? kind.vein().prepared() : kind.live();
        Label<T> handle = kind.label(label);
        if (index.isEmpty(handle)) {
            return false;
        }
        List<T> matched;
        try {
            matched = kind.read(value);
        } catch (JsonParseException _) {
            return false;
        }
        for (T element : matched) {
            if (index.has(handle, element)) {
                return true;
            }
        }
        return false;
    }

    private static int parseIntQuery(String name, @Nullable String value) {
        if (value == null) {
            throw new JsonSyntaxException("Expected '?" + name + "=<integer>'");
        }
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw new JsonSyntaxException("Invalid integer for '?" + name + "': '" + value + "'", e);
        }
    }

    private static ItemStack oneMeta(ItemStack stack) {
        return stack.getMetadata() == WILDCARD ? new ItemStack(stack.getItem()) : stack;
    }

    /**
     * Intrinsic fuel burn time without posting {@code FurnaceFuelBurnTimeEvent} or invoking legacy
     * {@code IFuelHandler}s, so the {@code ?burns} selector stays safe on Strata worker threads.
     */
    private static int intrinsicBurnTime(ItemStack stack) {
        if (stack.isEmpty()) {
            return 0;
        }
        int burnTime = stack.getItem().getItemBurnTime(stack);
        if (burnTime >= 0) {
            return burnTime;
        }
        Item item = stack.getItem();
        if (item == Item.getItemFromBlock(Blocks.WOODEN_SLAB)) {
            return 150;
        }
        if (item == Item.getItemFromBlock(Blocks.WOOL)) {
            return 100;
        }
        if (item == Item.getItemFromBlock(Blocks.CARPET)) {
            return 67;
        }
        if (item == Item.getItemFromBlock(Blocks.LADDER)) {
            return 300;
        }
        if (item == Item.getItemFromBlock(Blocks.WOODEN_BUTTON)) {
            return 100;
        }
        if (Block.getBlockFromItem(item).getDefaultState().getMaterial() == Material.WOOD) {
            return 300;
        }
        if (item == Item.getItemFromBlock(Blocks.COAL_BLOCK)) {
            return 16000;
        }
        if (item instanceof ItemTool tool && "WOOD".equals(tool.getToolMaterialName())) {
            return 200;
        }
        if (item instanceof ItemSword sword && "WOOD".equals(sword.getToolMaterialName())) {
            return 200;
        }
        if (item instanceof ItemHoe hoe && "WOOD".equals(hoe.getMaterialName())) {
            return 200;
        }
        if (item == Items.STICK) {
            return 100;
        }
        if (item == Items.BOW || item == Items.FISHING_ROD) {
            return 300;
        }
        if (item == Items.SIGN) {
            return 200;
        }
        if (item == Items.COAL) {
            return 1600;
        }
        if (item == Items.LAVA_BUCKET) {
            return 20000;
        }
        if (item == Item.getItemFromBlock(Blocks.SAPLING) || item == Items.BOWL) {
            return 100;
        }
        if (item == Items.BLAZE_ROD) {
            return 2400;
        }
        if (item instanceof ItemDoor && item != Items.IRON_DOOR) {
            return 200;
        }
        return item instanceof ItemBoat ? 400 : 0;
    }

}
