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

package net.minecraftforge.fml.common.toposort;

import com.cleanroommc.cleanroom.util.HideFromUserdev;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import net.minecraftforge.fml.common.DummyModContainer;
import net.minecraftforge.fml.common.FMLLog;
import net.minecraftforge.fml.common.Loader;
import net.minecraftforge.fml.common.ModAPIManager;
import net.minecraftforge.fml.common.ModContainer;
import net.minecraftforge.fml.common.toposort.TopologicalSort.DirectedGraph;
import net.minecraftforge.fml.common.versioning.ArtifactVersion;

import com.google.common.collect.Maps;

/**
 * @author cpw
 *
 */
@HideFromUserdev(replacement = "com.cleanroommc.cleanroom.mod.Mods")
public class ModSorter
{
    private DirectedGraph<ModContainer> modGraph;

    private ModContainer beforeAll = new DummyModContainer("BeforeAll");
    private ModContainer before = new DummyModContainer("Before");
    private ModContainer after = new DummyModContainer("After");

    public ModSorter(List<ModContainer> modList, Map<String, ModContainer> nameLookup)
    {
        HashMap<String, ModContainer> sortingNameLookup = Maps.newHashMap(nameLookup);
        ModAPIManager.INSTANCE.injectAPIModContainers(modList, sortingNameLookup);
        buildGraph(modList, sortingNameLookup);
    }

    private void buildGraph(List<ModContainer> modList, Map<String, ModContainer> nameLookup)
    {
        modGraph = new DirectedGraph<ModContainer>();
        modGraph.addNode(beforeAll);
        modGraph.addNode(before);
        modGraph.addNode(after);
        modGraph.addEdge(before, after);
        modGraph.addEdge(beforeAll, before);

        for (ModContainer mod : modList)
        {
            modGraph.addNode(mod);
        }

        for (ModContainer mod : modList)
        {
            if (mod.isImmutable())
            {
                // Immutable mods are always before everything
                modGraph.addEdge(beforeAll, mod);
                modGraph.addEdge(mod, before);
                continue;
            }
            modGraph.addEdge(before, mod);
            modGraph.addEdge(mod, after);

            for (ArtifactVersion dep : mod.getDependencies())
            {
                if ("*".equals(dep.getLabel())) {
                    wildcard(mod, "after");
                    continue;
                }
                ModContainer dependency = nameLookup.get(dep.getLabel());
                if (dependency != null) {
                    modGraph.addEdge(dependency, mod);
                }
            }

            for (ArtifactVersion dep : mod.getDependants())
            {
                String modid = dep.getLabel();
                if ("*".equals(modid)) {
                    wildcard(mod, "before");
                    continue;
                }
                ModContainer dependant = nameLookup.get(modid);
                if (dependant != null && Loader.isModLoaded(modid)) {
                    modGraph.addEdge(mod, dependant);
                }
            }
        }
    }

    private static void wildcard(ModContainer mod, String order)
    {
        FMLLog.log.error(
            "Mod '{}' ({}) asks to load {} every other mod with '{}:*'. Cleanroom does not support wildcard ordering, " +
                "so the rule is dropped and only the mod's named dependencies order it. If the mod misbehaves because " +
                "of its load order, report it to Cleanroom",
            mod.getModId(), mod.getSource(), order, order
        );
    }

    public List<ModContainer> sort()
    {
        List<ModContainer> sortedList = TopologicalSort.topologicalSort(modGraph);
        sortedList.removeAll(Arrays.asList(new ModContainer[] {beforeAll, before, after}));
        return sortedList;
    }
}
