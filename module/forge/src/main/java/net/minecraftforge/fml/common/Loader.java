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

import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

import com.cleanroommc.cleanroom.boot.bedrock.SourceIndex;
import com.cleanroommc.cleanroom.mod.Milestone;
import com.cleanroommc.cleanroom.mod.forge.ForgeLifecycle;
import com.cleanroommc.cleanroom.mod.LaunchPasses;
import com.cleanroommc.cleanroom.mod.ModLoading;
import com.cleanroommc.cleanroom.mod.Mods;
import com.cleanroommc.cleanroom.util.CleanroomEnvironment;
import com.cleanroommc.cleanroom.util.HideFromUserdev;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.common.ForgeVersion;
import net.minecraftforge.fml.common.LoaderState.ModState;
import net.minecraftforge.fml.common.discovery.ASMDataTable;
import net.minecraftforge.fml.common.discovery.ModDiscoverer;
import net.minecraftforge.fml.common.event.FMLModIdMappingEvent;
import net.minecraftforge.fml.common.versioning.ArtifactVersion;
import net.minecraftforge.fml.common.versioning.DependencyParser;
import net.minecraftforge.fml.relauncher.FMLInjectionData;
import net.minecraftforge.fml.relauncher.Side;

import com.google.common.base.Joiner;
import com.google.common.collect.BiMap;
import com.google.common.collect.ImmutableBiMap;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import com.google.common.collect.Maps;

import javax.annotation.Nullable;

/**
 * Delegates to {@link ModLoading}, {@link ForgeLifecycle} and {@link Mods}. Every public member keeps its signature, so
 * Forge mods keep linking.
 *
 * @deprecated use {@link Mods}, and {@link CleanroomEnvironment} for the directories
 */
@Deprecated
@SuppressWarnings("unused")
@HideFromUserdev(replacement = "com.cleanroommc.cleanroom.mod.Mods")
public class Loader
{
    public static final String MC_VERSION = ForgeVersion.mcVersion;

    // Custom Main Menu reads this by reflection
    private static final String mcpversion = ForgeVersion.mcpVersion;

    // MineMenu and Base read this by reflection, and Sledgehammer shadows it, so it stays as Forge declared it
    private static File minecraftDir;

    /**
     * The singleton instance
     */
    private static final Loader instance = new Loader();

    // FTBLib and SuperMartijn642's Core Lib read this by reflection
    private LoadController modController;
    // mods' mixins shadow both, to add their late mixins at the second transition in loadMods
    private List<ModContainer> mods;
    private ModClassLoader modClassLoader;
    // WanionLib reads this by reflection
    private Map<String, ModContainer> namedMods;
    private ImmutableMap<String, String> fmlBrandingProperties;
    private volatile MinecraftServer openedServer;

    // Ender Core and The Impossible Library read this by reflection for the ASM data table
    private final ModDiscoverer discoverer = new ModDiscoverer()
    {
        @Override
        public ASMDataTable getASMTable()
        {
            return ModLoading.table();
        }
    };

    public static Loader instance()
    {
        return instance;
    }

    private Loader() { }

    void controller(LoadController controller)
    {
        modController = controller;
    }

    public List<ModContainer> getModList()
    {
        return ModLoading.mods();
    }

    /**
     * Used to setup a testharness with a single dummy mod instance for use with various testing hooks
     * @param containers A list of dummy containers that will be returned as "active" for all queries
     */
    public void setupTestHarness(ModContainer... containers)
    {
        ModLoading.setupTestHarness(containers);
    }

    /**
     * Called from the hook to start mod loading. We trigger discovery and
     * Constructing, Preinitalization, and Initalization phases here. Finally,
     * the mod list is frozen completely and is consider immutable from then on.
     * @param injectedModContainers containers to inject
     */
    public void loadMods(List<String> injectedModContainers)
    {
        minecraftDir = CleanroomEnvironment.gameDirectory().toFile();
        List<String> injected = new ArrayList<>(FMLInjectionData.containers);
        injected.addAll(injectedModContainers);
        if (modController == null)
        {
            new LoadController(this);
        }
        modController.transition(LoaderState.LOADING, false);
        ModLoading.identifyMods(injected);
        mods = ModLoading.mods();
        namedMods = ModLoading.indexed();
        modClassLoader = ModLoading.classLoader();
        modController.transition(LoaderState.CONSTRUCTING, false);
        ModLoading.constructMods();
    }

    public void preinitializeMods()
    {
        ModLoading.preinitializeMods();
    }

    /**
     * Query if we know of a mod named modname
     *
     * @param modname
     * @return If the mod is loaded
     */
    public static boolean isModLoaded(String modname)
    {
        return Mods.isLoaded(modname);
    }

    public File getConfigDir()
    {
        return CleanroomEnvironment.configDirectory().toFile();
    }

    public String getCrashInformation()
    {
        ForgeLifecycle lifecycle = ForgeLifecycle.current();
        // Handle being called before we've begun setup
        if (lifecycle == null)
        {
            return "";
        }
        StringBuilder ret = new StringBuilder();
        Joiner.on(' ').skipNulls().appendTo(ret, FMLCommonHandler.instance().getBrandings(false));
        lifecycle.printModStates(ret);
        return ret.toString();
    }

    public String getFMLVersionString()
    {
        return "8.0.99.99";
    }

    public ModClassLoader getModClassLoader()
    {
        return ModLoading.classLoader();
    }

    /**
     * @deprecated use {@link DependencyParser#parseDependencies(String)}
     */
    @Deprecated // TODO: remove in 1.13
    public void computeDependencies(String dependencyString, Set<ArtifactVersion> requirements, List<ArtifactVersion> dependencies, List<ArtifactVersion> dependants)
    {
        DependencyParser dependencyParser = new DependencyParser("unknown", FMLCommonHandler.instance().getSide());
        DependencyParser.DependencyInfo info = dependencyParser.parseDependencies(dependencyString);
        requirements.addAll(info.requirements);
        dependencies.addAll(info.dependencies);
        dependants.addAll(info.dependants);
    }

    public Map<String,ModContainer> getIndexedModList()
    {
        return ModLoading.indexed();
    }

    public void initializeMods()
    {
        ModLoading.initializeMods();
    }

    public ICrashCallable getCallableCrashInformation()
    {
        return new ICrashCallable() {
            @Override
            public String call() throws Exception
            {
                return getCrashInformation();
            }

            @Override
            public String getLabel()
            {
                return "FML";
            }
        };
    }

    public List<ModContainer> getActiveModList()
    {
        ForgeLifecycle lifecycle = ForgeLifecycle.current();
        return lifecycle != null ? lifecycle.active() : ImmutableList.of();
    }

    public ModState getModState(ModContainer selectedMod)
    {
        return lifecycle().state(selectedMod);
    }

    public String getMCVersionString()
    {
        return "Minecraft " + MC_VERSION;
    }

    public boolean serverStarting(Object server)
    {
        lifecycle().run(Milestone.WORLD_LOADED, (MinecraftServer) server);
        return true;
    }

    public void serverStarted()
    {
        lifecycle().run(Milestone.SERVER_READY, FMLCommonHandler.instance().getMinecraftServerInstance());
    }

    public void serverStopping()
    {
        lifecycle().run(Milestone.SERVER_CLOSING, FMLCommonHandler.instance().getMinecraftServerInstance());
    }

    public BiMap<ModContainer, Object> getModObjectList()
    {
        return lifecycle().objects();
    }

    public BiMap<Object, ModContainer> getReversedModObjectList()
    {
        return getModObjectList().inverse();
    }

    @Nullable
    public ModContainer activeModContainer()
    {
        ForgeLifecycle lifecycle = ForgeLifecycle.current();
        return lifecycle != null ? lifecycle.activeMod() : null;
    }

    public boolean isInState(LoaderState state)
    {
        return lifecycle().state() == state;
    }

    public MinecraftDummyContainer getMinecraftModContainer()
    {
        return ModLoading.minecraft();
    }

    public boolean hasReachedState(LoaderState state)
    {
        ForgeLifecycle lifecycle = ForgeLifecycle.current();
        return lifecycle != null && lifecycle.hasReachedState(state);
    }

    public String getMCPVersionString()
    {
        return String.format("MCP %s", ForgeVersion.mcpVersion);
    }

    public void serverStopped()
    {
        // the client may have dropped its server already when a world failed to open
        MinecraftServer server = openedServer;
        openedServer = null;
        if (server == null)
        {
            server = FMLCommonHandler.instance().getMinecraftServerInstance();
        }
        lifecycle().run(Milestone.SERVER_CLOSED, server);
    }

    public boolean serverAboutToStart(Object server)
    {
        MinecraftServer opened = (MinecraftServer) server;
        openedServer = opened;
        lifecycle().run(Milestone.SERVER_OPENING, opened);
        return true;
    }

    public Map<String,String> getFMLBrandingProperties()
    {
        if (fmlBrandingProperties == null)
        {
            Properties loaded = new Properties();
            try
            {
                try (InputStream stream = getClass().getClassLoader().getResourceAsStream("fmlbranding.properties"))
                {
                    loaded.load(stream);
                }
            }
            catch (Exception e)
            {
                // File not found - ignore
            }
            fmlBrandingProperties = Maps.fromProperties(loaded);
        }
        return fmlBrandingProperties;
    }


    public Map<String,String> getCustomModProperties(String modId)
    {
        return getIndexedModList().get(modId).getCustomModProperties();
    }

    boolean checkRemoteModList(Map<String, String> modList, Side side)
    {
        return ModLoading.checkRemoteModList(modList, side);
    }

    public void fireRemapEvent(Map<ResourceLocation, Map<ResourceLocation, Integer[]>> remaps, boolean isFreezing)
    {
        ForgeLifecycle lifecycle = ForgeLifecycle.current();
        if (lifecycle != null)
        {
            lifecycle.remap(new FMLModIdMappingEvent(remaps, isFreezing));
        }
    }

    public void runtimeDisableMod(String modId)
    {
        FMLLog.log.warn("Ignoring the request to disable mod {}, because Forge's mod disabling is gone", modId);
    }

    public void loadingComplete()
    {
        ModLoading.loadingComplete();
    }

    List<ArtifactVersion> getInjectedBefore(String modId)
    {
        return injected(modId).dependants;
    }

    List<ArtifactVersion> getInjectedAfter(String modId)
    {
        return injected(modId).dependencies;
    }

    private static DependencyParser.DependencyInfo injected(String modId)
    {
        SourceIndex index = SourceIndex.current();
        String rules = index == null ? "" : index.mods().injected(modId);
        return new DependencyParser(modId, FMLCommonHandler.instance().getSide()).parseDependencies(rules);
    }

    public final LoaderState getLoaderState()
    {
        ForgeLifecycle lifecycle = ForgeLifecycle.current();
        return lifecycle != null ? lifecycle.state() : LoaderState.NOINIT;
    }

    public void setActiveModContainer(@Nullable ModContainer container)
    {
        lifecycle().setActive(container);
    }

    private static ForgeLifecycle lifecycle()
    {
        ForgeLifecycle lifecycle = ForgeLifecycle.current();
        if (lifecycle == null)
        {
            throw new IllegalStateException("Mods have not started loading");
        }
        return lifecycle;
    }
}
