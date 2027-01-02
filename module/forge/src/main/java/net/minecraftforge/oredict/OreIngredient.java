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

package net.minecraftforge.oredict;

import javax.annotation.Nullable;

import com.cleanroommc.cleanroom.label.LabelIngredient;
import com.cleanroommc.cleanroom.label.Labels;
import com.cleanroommc.cleanroom.label.legacy.OreLabels;
import net.minecraft.item.ItemStack;
import net.minecraft.util.NonNullList;

/**
 * An ore name's label. It reads the facade's mirror, so writes since the last bake match at once.
 */
public class OreIngredient extends LabelIngredient
{
    // UniDict's coremod adds a field named oreName
    private final String ore;
    private final NonNullList<ItemStack> ores;
    private final int id;

    public OreIngredient(String ore)
    {
        super(Labels.ITEM.label(OreLabels.label(ore)));
        this.ore = ore;
        id = OreDictionary.getOreID(ore);
        ores = OreDictionary.getOres(ore);
    }

    public String getOreName()
    {
        return ore;
    }

    @Override
    protected Snapshot snapshot()
    {
        OreLabels.View view = OreLabels.view(ores);
        return new Snapshot(view.matching(), view.tested());
    }

    @Override
    public boolean apply(@Nullable ItemStack input)
    {
        return input != null && OreLabels.has(id, input);
    }

    // CraftingIndex trusts keys only when apply's class declares or inherits them
    @Override
    public boolean keys(Keys keys)
    {
        return super.keys(keys);
    }
}
