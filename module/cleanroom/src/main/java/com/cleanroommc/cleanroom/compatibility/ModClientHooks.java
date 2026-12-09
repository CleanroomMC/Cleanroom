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

import com.cleanroommc.cleanroom.label.legacy.OreLabels;
import com.cleanroommc.cleanroom.strata.client.VertexPool;
import zone.rong.imaginebreaker.Index;

import org.jspecify.annotations.Nullable;

import net.minecraft.block.Block;
import net.minecraft.block.BlockLog;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.vertex.VertexFormat;
import net.minecraft.creativetab.CreativeTabs;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.NonNullList;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.client.model.pipeline.LightUtil;
import net.minecraftforge.client.model.pipeline.UnpackedBakedQuad;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodType;
import java.util.List;

/**
 * Client call targets for the per-mod transformers in this package.
 */
@SuppressWarnings("unused")
public final class ModClientHooks {

    // Stands in for LoliASM's vertex data pool, and goes when LoliASM drops its own
    private static volatile @Nullable VertexPool loliVertices = new VertexPool();

    private ModClientHooks() { }

    public static int[] loliVertices(int[] data) {
        VertexPool pool = loliVertices;
        // A quad may be built without vertices, which LoliASM's own pool allows
        return pool == null || data == null ? data : pool.canonical(data);
    }

    public static int[] loliVertices(int[] data, BakedQuad quad) {
        // LoliASM leaves these unshared, as piping one may write to its vertices
        return quad instanceof UnpackedBakedQuad ? data : loliVertices(data);
    }

    public static void dropLoliVertices() {
        loliVertices = null;
    }

    /**
     * {@code ModelLoader}'s private wrapper around vanilla's JSON models.
     */
    public static Class<?> vanillaModelWrapper() throws ClassNotFoundException {
        return Class.forName("net.minecraftforge.client.model.ModelLoader$VanillaModelWrapper", false,
                ModClientHooks.class.getClassLoader());
    }

    /**
     * Runs {@code owner.method()} on the client thread. Finalizers that free GL objects call this, because the
     * finalizer thread has no GL context and LWJGL 3 aborts the JVM on a GL call there.
     */
    public static void onClientThread(Object owner, Class<?> declarer, String method)
            throws ReflectiveOperationException {
        MethodHandle handle = Index.get()
                .trustedLookup()
                .findVirtual(declarer, method, MethodType.methodType(void.class))
                .bindTo(owner);
        Minecraft.getMinecraft().addScheduledTask(() -> {
            try {
                handle.invokeExact();
            } catch (Throwable t) {
                throw new RuntimeException(t);
            }
        });
    }

    /**
     * Lockdown reads the main menu's buttons by index, and Cleanroom's menu has no Realms button at index 2.
     */
    public static Object lockdownButton(List<GuiButton> buttons, int index) {
        if (index == 2) {
            return new GuiButton(0, 0, 0, "");
        }
        return buttons.get(index > 2 ? index - 1 : index);
    }

    /**
     * The quad's vertices as {@code UnpackedBakedQuad.unpackedData} held them, indexed by vertex, element and component.
     */
    public static float[][][] unpackedData(BakedQuad quad) {
        VertexFormat format = quad.getFormat();
        float[][][] unpacked = new float[4][format.getElementCount()][4];
        for (int vertex = 0; vertex < unpacked.length; vertex++) {
            for (int element = 0; element < unpacked[vertex].length; element++) {
                LightUtil.unpack(quad.getVertexData(), unpacked[vertex][element], format, vertex, element);
            }
        }
        return unpacked;
    }

    /**
     * Barkifier's bark logs as its {@code getSubItems} lists them, in one pass over the block registry. Blocks that
     * {@code logWood} names without a log axis list four copies of each stack, as Barkifier does.
     */
    public static void barkifierSubItems(Item bark, CreativeTabs tab, NonNullList<ItemStack> items) {
        if (tab != CreativeTabs.BUILDING_BLOCKS) {
            return;
        }
        List<ItemStack> logs = OreLabels.shown(OreLabels.mirror(OreLabels.id("logWood")));
        for (ResourceLocation name : Block.REGISTRY.getKeys()) {
            Block block = Block.REGISTRY.getObject(name);
            String id = block.getRegistryName().toString();
            if (block.getDefaultState().getProperties().containsKey(BlockLog.LOG_AXIS)) {
                int meta = block.getMetaFromState(block.getDefaultState()
                                .withProperty(BlockLog.LOG_AXIS, BlockLog.EnumAxis.NONE));
                for (int k = meta; k < 16; k++) {
                    barkifierLog(bark, block, id, k, items);
                }
                continue;
            }
            Item item = Item.getItemFromBlock(block);
            for (int k = 0; k < logs.size(); k++) {
                if (logs.get(k).getItem() != item) {
                    continue;
                }
                if (id.equals("randomthings:spectrelog")) {
                    items.add(barkifierStack(bark, id, 3));
                } else {
                    for (int j = 12; j < 16; j++) {
                        barkifierLog(bark, block, id, k, items);
                    }
                }
            }
        }
    }

    private static void barkifierLog(Item bark, Block block, String id, int meta, NonNullList<ItemStack> items) {
        ItemStack stack = barkifierStack(bark, id, meta);
        try {
            block.getStateFromMeta(meta);
            items.add(stack);
        } catch (Exception ignored) { }
    }

    private static ItemStack barkifierStack(Item bark, String id, int meta) {
        NBTTagCompound tag = new NBTTagCompound();
        tag.setString("block", id);
        tag.setInteger("meta", meta);
        ItemStack stack = new ItemStack(bark, 1, 0);
        stack.setTagCompound(tag);
        return stack;
    }

}
