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

package net.minecraftforge.common.crafting;

import java.util.Collection;
import java.util.Collections;
import java.util.List;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import com.cleanroommc.cleanroom.common.crafting.CraftingIndex;
import com.cleanroommc.cleanroom.common.crafting.CraftingLookup;
import com.google.common.collect.Lists;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntComparators;
import it.unimi.dsi.fastutil.ints.IntList;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.Ingredient;

public class CompoundIngredient extends Ingredient
{
    private Collection<Ingredient> children;
    // children's contents change with the ore dictionary and labels, which CraftingLookup counts
    private volatile Expanded expanded;

    private final boolean isSimple;

    public CompoundIngredient(Collection<Ingredient> children)
    {
        super(0);
        this.children = children;

        boolean simple = true;
        for (Ingredient child : children)
            simple &= child.isSimple();
        this.isSimple = simple;
    }

    @Override
    @Nonnull
    public ItemStack[] getMatchingStacks()
    {
        return expanded().stacks();
    }

    @Override
    @Nonnull
    public IntList getValidItemStacksPacked()
    {
        return expanded().itemIds();
    }

    private Expanded expanded()
    {
        int revision = CraftingLookup.revision();
        Expanded cached = this.expanded;
        if (cached != null && cached.revision() == revision)
            return cached;
        List<ItemStack> stacks = Lists.newArrayList();
        IntList itemIds = new IntArrayList();
        for (Ingredient child : children)
        {
            Collections.addAll(stacks, child.getMatchingStacks());
            itemIds.addAll(child.getValidItemStacksPacked());
        }
        itemIds.sort(IntComparators.NATURAL_COMPARATOR);
        cached = new Expanded(revision, stacks.toArray(new ItemStack[0]), itemIds);
        this.expanded = cached;
        return cached;
    }

    @Override
    public boolean apply(@Nullable ItemStack target)
    {
        if (target == null)
            return false;

        for (Ingredient child : children)
            if (child.apply(target))
                return true;

        return false;
    }

    @Override
    protected void invalidate()
    {
        this.expanded = null;
        //Shouldn't need to invalidate children as this is only called form invalidateAll..
    }

    @Override
    public boolean isSimple()
    {
        return isSimple;
    }

    @Override
    public boolean keys(Keys keys)
    {
        for (Ingredient child : children)
            if (!CraftingIndex.keys(child, keys))
                return false;
        return true;
    }
    
    @Nonnull
    public Collection<Ingredient> getChildren()
    {
        return Collections.unmodifiableCollection(this.children);
    }

    /**
     * One published snapshot, so a thread never sees stacks and ids from different revisions.
     */
    private record Expanded(int revision, ItemStack[] stacks, IntList itemIds) { }
}
