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

package net.minecraftforge.fml.relauncher;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.launchwrapper.Launch;
import net.minecraftforge.common.ForgeVersion;

public class FMLInjectionData
{
    static String major = String.valueOf(ForgeVersion.majorVersion);
    static String minor = String.valueOf(ForgeVersion.minorVersion);
    static String rev = String.valueOf(ForgeVersion.revisionVersion);
    static String build = String.valueOf(ForgeVersion.buildVersion);
    static String mccversion = ForgeVersion.mcVersion;
    static String mcpversion = ForgeVersion.mcpVersion;

    public static final List<String> containers = new ArrayList<>();

    public static Object[] data()
    {
        return new Object[] { major, minor, rev, build, mccversion, mcpversion, Launch.minecraftHome, containers };
    }
}
