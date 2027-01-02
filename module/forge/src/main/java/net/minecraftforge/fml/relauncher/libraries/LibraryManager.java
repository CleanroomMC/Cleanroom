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

package net.minecraftforge.fml.relauncher.libraries;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import com.cleanroommc.cleanroom.bedrock.legacy.LegacyLaunch;

public class LibraryManager
{
    public static final boolean DISABLE_EXTERNAL_MANIFEST = Boolean.parseBoolean(System.getProperty("forge.disable_external_manifest", "false"));

    // Bedrock resolves mod lists into the sources gatherLegacyCanidates returns
    public static List<Artifact> flattenLists(File mcDir)
    {
        return new ArrayList<>();
    }

    public static List<File> gatherLegacyCanidates(File mcDir)
    {
        return LegacyLaunch.modFiles();
    }

    public static Repository getDefaultRepo()
    {
        return Repository.get("libraries");
    }

}
