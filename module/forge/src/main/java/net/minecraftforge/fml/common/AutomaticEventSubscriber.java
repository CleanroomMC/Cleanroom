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

package net.minecraftforge.fml.common;

import com.cleanroommc.cleanroom.discovery.IndexedSubscribers;
import com.cleanroommc.cleanroom.util.HideFromUserdev;

import net.minecraftforge.fml.common.discovery.ASMDataTable;
import net.minecraftforge.fml.relauncher.Side;

/**
 * Registers a mod's {@link net.minecraftforge.fml.common.Mod.EventBusSubscriber} classes through {@link IndexedSubscribers}.
 */
@HideFromUserdev(replacement = "com.cleanroommc.cleanroom.event.Events")
public class AutomaticEventSubscriber
{
    public static void inject(ModContainer mod, ASMDataTable data, Side side)
    {
        IndexedSubscribers.inject(mod, side);
    }
}
