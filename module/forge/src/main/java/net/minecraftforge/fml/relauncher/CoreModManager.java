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

import com.cleanroommc.cleanroom.bedrock.legacy.LegacyLaunch;
import com.cleanroommc.cleanroom.bedrock.legacy.TweakSorting;
import org.jspecify.annotations.Nullable;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A shell mods link by name. Cleanroom's legacy module loads coremods.
 */
public class CoreModManager {

    private static final List<String> ignoredModFiles = new ArrayList<>();
    private static final List<String> candidateModFiles = new ArrayList<>();
    private static final Map<String, List<String>> transformers = new HashMap<>();
    private static final Map<String, Integer> tweakSorting = TweakSorting.INSTANCE;
    // OreLib and the many copies of HookLib read this by reflection
    private static final boolean deobfuscatedEnvironment = FMLLaunchHandler.isDeobfuscatedEnvironment();

    /**
     * The file names of coremod and tweaker jars that hold no mod, as Forge listed them. Mods may add to it, and
     * nothing Cleanroom runs reads it.
     */
    public static List<String> getIgnoredMods()
    {
        return ignoredModFiles;
    }

    /**
     * The file names of coremod and tweaker jars that also hold a mod, by {@code FMLCorePluginContainsFMLMod}. Mods add
     * to and remove from it, and nothing Cleanroom runs reads it.
     */
    public static List<String> getReparseableCoremods()
    {
        return candidateModFiles;
    }

    public static boolean isCoreModLoaded(String coreModClass)
    {
        return LegacyLaunch.coremodLoaded(coreModClass);
    }

    /**
     * The access transformer classes the coremods named. Read-only, as they are applied by the time a mod can call it.
     */
    public static List<String> getAccessTransformers()
    {
        return LegacyLaunch.accessTransformers();
    }

    /**
     * Each coremod, as "name (file)", and the transformers it registered.
     */
    public static Map<String, List<String>> getTransformers()
    {
        return transformers;
    }

    /**
     * A constructed {@code IFMLLoadingPlugin}, which plugins see in {@code coremodList}. It keeps the public fields of
     * Forge's wrapper, which mods reflect on.
     */
    public static final class FMLPluginWrapper
    {
        public final String name;
        public final IFMLLoadingPlugin coreModInstance;
        public final List<String> predepends;
        public final @Nullable File location;
        public final int sortIndex;

        /**
         * @param predepends {@code @DependsOn}, kept for mods that read it. It doesn't affect the order
         */
        public FMLPluginWrapper(String name, IFMLLoadingPlugin coreModInstance, @Nullable File location, int sortIndex, String... predepends)
        {
            this.name = name;
            this.coreModInstance = coreModInstance;
            this.location = location;
            this.sortIndex = sortIndex;
            this.predepends = List.of(predepends);
        }

        @Override
        public String toString()
        {
            return predepends.isEmpty() ? name : name + " {" + predepends + "}";
        }
    }

}
