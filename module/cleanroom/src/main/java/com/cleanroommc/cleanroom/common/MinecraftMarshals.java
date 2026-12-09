/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.common;

import com.cleanroommc.cleanroom.common.network.LargePacketHooks;
import com.cleanroommc.cleanroom.label.LabelIngredient;
import com.cleanroommc.cleanroom.marshal.Marshal;
import com.cleanroommc.cleanroom.marshal.MarshalException;
import com.cleanroommc.cleanroom.marshal.Marshals;
import com.cleanroommc.cleanroom.strata.merge.Deposit;
import com.cleanroommc.cleanroom.util.BytesReader;
import com.cleanroommc.cleanroom.util.BytesWriter;
import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.cleanroom.util.Namespaced;

import org.jspecify.annotations.NullMarked;

import net.minecraft.block.Block;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.Ingredient;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTSizeTracker;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.math.Vec3i;
import net.minecraft.world.biome.Biome;
import net.minecraftforge.common.crafting.CompoundIngredient;
import net.minecraftforge.common.crafting.IngredientNBT;
import net.minecraftforge.common.util.Constants;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidRegistry;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fml.common.registry.ForgeRegistries;
import net.minecraftforge.oredict.OreIngredient;
import net.minecraftforge.registries.IForgeRegistry;
import net.minecraftforge.registries.IForgeRegistryEntry;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.List;
import java.util.function.Supplier;

import static com.cleanroommc.cleanroom.marshal.Marshals.REGISTRY;

/**
 * The default marshals for common Minecraft and Forge values. Cleanroom registers them before mod construction.
 */
@NullMarked
public final class MinecraftMarshals {

    private static final int MAX_INGREDIENT_DEPTH = 64;

    public static final Marshal<Namespaced> NAMESPACED = Marshal.of((out, id) -> out.text(id.namespace()
                            .equals("minecraft")
                            ? ""
                            : id.namespace())
                    .text(id.path()),
            in -> new Identifier(in.text(), in.text()));
    public static final Marshal<ResourceLocation> RESOURCE_LOCATION = REGISTRY.register(ResourceLocation.class,
            NAMESPACED.xmap(Deposit::location, id -> id));
    public static final Marshal<BlockPos> BLOCK_POS = REGISTRY.register(BlockPos.class, (out,
                    pos) -> out.varSignedInt(pos.getX()).varSignedInt(pos.getY()).varSignedInt(pos.getZ()),
            in -> new BlockPos(in.varSignedInt(), in.varSignedInt(), in.varSignedInt()));
    public static final Marshal<ChunkPos> CHUNK_POS = REGISTRY.register(ChunkPos.class, (out,
                    pos) -> out.varSignedInt(pos.x).varSignedInt(pos.z),
            in -> new ChunkPos(in.varSignedInt(), in.varSignedInt()));
    public static final Marshal<Vec3i> VEC3I = REGISTRY.register(Vec3i.class, (out, pos) -> out.varSignedInt(pos.getX())
                    .varSignedInt(pos.getY())
                    .varSignedInt(pos.getZ()),
            in -> new Vec3i(in.varSignedInt(), in.varSignedInt(), in.varSignedInt()));
    public static final Marshal<Vec3d> VEC3D = REGISTRY.register(Vec3d.class, (out, vec) -> out.float64(vec.x)
                    .float64(vec.y)
                    .float64(vec.z),
            in -> new Vec3d(in.float64(), in.float64(), in.float64()));
    public static final Marshal<AxisAlignedBB> AABB = REGISTRY.register(AxisAlignedBB.class, (out,
                    box) -> out.float64(box.minX)
                    .float64(box.minY)
                    .float64(box.minZ)
                    .float64(box.maxX)
                    .float64(box.maxY)
                    .float64(box.maxZ),
            in -> new AxisAlignedBB(in.float64(), in.float64(), in.float64(), in.float64(), in.float64(),
                    in.float64()));
    public static final Marshal<EnumFacing> FACING = REGISTRY.register(EnumFacing.class,
            Marshal.constant(EnumFacing.class));
    public static final Marshal<Block> BLOCK = registered(Block.class, () -> ForgeRegistries.BLOCKS);
    public static final Marshal<Item> ITEM = registered(Item.class, () -> ForgeRegistries.ITEMS);
    public static final Marshal<Biome> BIOME = registered(Biome.class, () -> ForgeRegistries.BIOMES);
    public static final Marshal<Fluid> FLUID = REGISTRY.register(Fluid.class, Marshals.TEXT.xmap(name -> {
                Fluid fluid = FluidRegistry.getFluid(name);
                if (fluid == null) {
                    throw new MarshalException("Unknown fluid " + name);
                }
                return fluid;
            }, fluid -> {
                String name = FluidRegistry.getFluidName(fluid);
                if (name == null) {
                    throw new MarshalException("Unregistered fluid " + fluid.getName());
                }
                return name;
            }));
    /**
     * Uncompressed vanilla binary NBT. A read may allocate 64 bytes for each byte left, more than any NBT needs, at
     * least vanilla's 2 MiB and at most the joined packet size limit.
     */
    public static final Marshal<NBTTagCompound> NBT = REGISTRY.register(NBTTagCompound.class,
            MinecraftMarshals::writeNbt, MinecraftMarshals::readNbt);
    /**
     * Uses registry names and preserves the stack's full tag and serialized Forge capabilities.
     */
    public static final Marshal<ItemStack> ITEM_STACK = REGISTRY.register(ItemStack.class,
            MinecraftMarshals::writeStack, MinecraftMarshals::readStack);
    public static final Marshal<FluidStack> FLUID_STACK = REGISTRY.register(FluidStack.class, (out, stack) -> out.write(
                    stack.getFluid(), FLUID)
                    .varSignedInt(stack.amount)
                    .nullable(stack.tag, NBT),
            in -> {
                FluidStack stack = new FluidStack(in.read(FLUID), in.varSignedInt());
                stack.tag = in.nullable(NBT);
                return stack;
            });
    /**
     * Preserves vanilla item matches and Forge's NBT, ore dictionary and compound ingredients. Custom ingredient
     * classes need their own marshal.
     */
    public static final Marshal<Ingredient> INGREDIENT = REGISTRY.register(Ingredient.class, (out,
                    ingredient) -> writeIngredient(out, ingredient, 0),
            in -> readIngredient(in, 0));

    private MinecraftMarshals() { }

    /**
     * Registers the defaults when the game loader starts loading mods.
     */
    public static void init() { }

    private static <T extends IForgeRegistryEntry<T>> Marshal<T> registered(Class<T> type,
            Supplier<IForgeRegistry<T>> registry) {
        return REGISTRY.register(type, RESOURCE_LOCATION.xmap(id -> {
                    IForgeRegistry<T> values = registry.get();
                    if (!values.containsKey(id)) {
                        throw new MarshalException("Unknown " + type.getSimpleName() + " " + id);
                    }
                    return values.getValue(id);
                }, value -> {
                    IForgeRegistry<T> values = registry.get();
                    if (!values.containsValue(value)) {
                        throw new MarshalException("Unregistered " + type.getSimpleName() + " " + value);
                    }
                    return values.getKey(value);
                }));
    }

    private static void writeNbt(BytesWriter out, NBTTagCompound tag) {
        try {
            CompressedStreamTools.write(tag,
                    new DataOutputStream(new OutputStream() {

                        @Override
                        public void write(int value) {
                            out.int8(value);
                        }

                        @Override
                        public void write(byte[] bytes, int offset, int length) {
                            out.raw(bytes, offset, length);
                        }

                    }));
        } catch (IOException e) {
            throw new MarshalException("Couldn't write NBT", e);
        }
    }

    private static NBTTagCompound readNbt(BytesReader in) {
        try {
            return CompressedStreamTools.read(new DataInputStream(new InputStream() {

                        @Override
                        public int read() {
                            return in.hasRemaining() ? in.unsignedInt8() : -1;
                        }

                        @Override
                        public int read(byte[] bytes, int offset, int length) {
                            if (length != 0 && !in.hasRemaining()) {
                                return -1;
                            }
                            int count = Math.min(length, in.remaining());
                            in.read(bytes, offset, count);
                            return count;
                        }

                    }),
                    new NBTSizeTracker(Math.clamp(64L * in.remaining(), 2L << 20, LargePacketHooks.MAX_PACKET_BYTES)));
            // The size tracker and nested tags throw unchecked
        } catch (IOException | RuntimeException e) {
            throw new MarshalException("Couldn't read NBT", e);
        }
    }

    private static void writeStack(BytesWriter out, ItemStack stack) {
        if (stack.isEmpty()) {
            out.varUnsignedInt(0);
            return;
        }
        NBTTagCompound full = stack.serializeNBT();
        out.varUnsignedInt(stack.getCount())
                .write(stack.getItem(), ITEM)
                .varUnsignedInt(Short.toUnsignedInt(full.getShort("Damage")))
                .nullable(stack.getTagCompound(), NBT)
                .nullable(full.hasKey("ForgeCaps", Constants.NBT.TAG_COMPOUND)
                                ? full.getCompoundTag("ForgeCaps")
                                : null,
                        NBT);
    }

    private static ItemStack readStack(BytesReader in) {
        int count = in.varUnsignedInt();
        if (count == 0) {
            return ItemStack.EMPTY;
        }
        if (count < 0) {
            throw new MarshalException("Item count is too large");
        }
        Item item = in.read(ITEM);
        int damage = in.varUnsignedInt();
        if ((damage & ~0xFFFF) != 0) {
            throw new MarshalException("Item damage is out of range");
        }
        NBTTagCompound tag = in.nullable(NBT);
        ItemStack stack = new ItemStack(item, count, damage, in.nullable(NBT));
        stack.setTagCompound(tag);
        return stack;
    }

    private static void writeIngredient(BytesWriter out, Ingredient ingredient, int depth) {
        if (depth >= MAX_INGREDIENT_DEPTH) {
            throw new MarshalException("Ingredient is nested too deeply");
        }
        switch (ingredient) {
            case Ingredient empty when empty == Ingredient.EMPTY -> out.int8(0);
            case Ingredient basic when basic.getClass() == Ingredient.class ->
                    out.int8(1).list(Arrays.asList(basic.getMatchingStacksRaw()), ITEM_STACK);
            case IngredientNBT tagged when tagged.getClass() == IngredientNBT.class ->
                    out.int8(2).write(tagged.getStack(), ITEM_STACK);
            case LabelIngredient label when label.getClass() == LabelIngredient.class
                    || label.getClass() == OreIngredient.class -> out.int8(3).text(label.label().id().toString());
            case CompoundIngredient any when any.getClass() == CompoundIngredient.class ->
                    out.int8(4).list(any.getChildren(), (to, child) -> writeIngredient(to, child, depth + 1));
            default ->
                    throw new MarshalException("No default encoding for ingredient " + ingredient.getClass().getName());
        }
    }

    private static Ingredient readIngredient(BytesReader in, int depth) {
        if (depth >= MAX_INGREDIENT_DEPTH) {
            throw new MarshalException("Ingredient is nested too deeply");
        }
        int kind = in.unsignedInt8();
        return switch (kind) {
            case 0 -> Ingredient.EMPTY;
            case 1 -> {
                List<ItemStack> stacks = in.list(ITEM_STACK);
                yield stacks.isEmpty()
                        ? Ingredient.merge(List.of())
                        : Ingredient.fromStacks(stacks.toArray(ItemStack[]::new));
            }
            case 2 -> new IngredientNBT(in.read(ITEM_STACK));
            case 3 -> LabelIngredient.of(in.text());
            case 4 -> new CompoundIngredient(in.list(from -> readIngredient(from, depth + 1)));
            default -> throw new MarshalException("Unknown ingredient kind " + kind);
        };
    }

}
