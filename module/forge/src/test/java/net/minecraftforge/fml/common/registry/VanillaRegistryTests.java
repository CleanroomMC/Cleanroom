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

package net.minecraftforge.fml.common.registry;

import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.init.Blocks;
import net.minecraft.init.Bootstrap;
import net.minecraft.init.Items;
import net.minecraft.item.Item;
import net.minecraft.item.ItemKnowledgeBook;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.common.Loader;
import net.minecraftforge.registries.ForgeRegistry;
import net.minecraftforge.registries.IForgeRegistry;
import net.minecraftforge.registries.RegistryManager;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Field;

/**
 * Vanilla registry tests
 */
@ForgeTestRunner.Isolated
public class VanillaRegistryTests
{
    @BeforeAll
    public static void setupHarness()
    {
        Loader.instance();
        Bootstrap.register();
    }

    @Test
    public void testSetup()
    {
        // All the blocks loaded
        assertThat(Block.REGISTRY.getKeys().size()).as("We have all the blocks via GameData").isEqualTo(254);

        // All the items loaded
        assertThat(Item.REGISTRY.getKeys().size()).as("We have all the items via GameData").isEqualTo(411);

        // Our lookups find the same stuff vanilla sees
        final IForgeRegistry<Block> blocks = RegistryManager.ACTIVE.getRegistry(Block.class);
        assertThat(getDelegate(Block.REGISTRY)).as("We have a different block registry then vanilla").isEqualTo(blocks);

        // We can look up stuff through our APIs
        Block bl = blocks.getValue(new ResourceLocation("minecraft:air"));
        assertThat(bl).as("We got air when we asked for it").isEqualTo(Blocks.AIR);

        // Default values work
        Block blch = blocks.getValue(new ResourceLocation("minecraft:cheese"));
        assertThat(blch).as("We got air when we asked for cheese").isEqualTo(Blocks.AIR);

        // Our lookups find the same stuff vanilla sees
        final IForgeRegistry<Item> items = RegistryManager.ACTIVE.getRegistry(Item.class);
        assertThat(getDelegate(Item.REGISTRY)).as("We have a different item registry then vanilla").isEqualTo(items);

        // We can look up stuff through our APIs
        Item it = items.getValue(new ResourceLocation("minecraft:bed"));
        assertThat(it).as("We got a bed item when we asked for it").isEqualTo(Items.BED);

        Item book = items.getValue(new ResourceLocation("minecraft:knowledge_book"));
        assertThat(book).isSameAs(Items.KNOWLEDGE_BOOK);
        assertThat(book).isInstanceOf(ItemKnowledgeBook.class);
        assertThat(Item.getIdFromItem(book)).isEqualTo(453);

        // We find nothing for a non-defaulted registry
        Item none = items.getValue(new ResourceLocation("minecraft:cheese"));
        assertThat(none).as("We got nothing (items) when we asked for cheese").isNull();
    }

    private Object getDelegate(Object obj)
    {
        try
        {
            Field f = obj.getClass().getDeclaredField("delegate");
            f.setAccessible(true);
            return f.get(obj);
        }
        catch (Exception e)
        {
            throw new RuntimeException(e);
        }
    }

    @Test
    public void testRegistration()
    {
        final IForgeRegistry<Block> blocks = RegistryManager.ACTIVE.getRegistry(Block.class);
        Block myBlock = (new Block(Material.CAKE){}).setRegistryName(new ResourceLocation("minecraft:testy"));
        blocks.register(myBlock);

        // Our lookups find the same stuff vanilla sees
        assertThat(getDelegate(Block.REGISTRY)).as("We have a different block registry then vanilla").isEqualTo(blocks);

        Block found = blocks.getValue(new ResourceLocation("minecraft:testy"));
        assertThat(found).as("Registry lookup works").isEqualTo(myBlock);
    }

    @Test
    public void testRegistryStates()
    {
        final ForgeRegistry<Block> blockVanilla = (ForgeRegistry<Block>)RegistryManager.VANILLA.getRegistry(Block.class);
        final ForgeRegistry<Block> blockActive = (ForgeRegistry<Block>)RegistryManager.ACTIVE.getRegistry(Block.class);

        assertThat(blockVanilla).as("Registry states are distinct").isNotEqualTo(blockActive);

        final Block stoneActive = blockActive.getValue(new ResourceLocation("minecraft:stone"));
        final Block stoneVanilla = blockVanilla.getValue(new ResourceLocation("minecraft:stone"));

        assertThat(stoneVanilla).as("Stone from active and vanilla are the same").isEqualTo(stoneActive);

        int activeId = blockActive.getID(stoneActive);
        int vanillaId = blockVanilla.getID(stoneVanilla);

        assertThat(activeId).as("Stone has correct id").isEqualTo(1);
        assertThat(vanillaId).as("Stone has correct id").isEqualTo(1);
    }

}
