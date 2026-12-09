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

package net.minecraftforge.common;

import com.cleanroommc.cleanroom.event.EventScope;
import com.cleanroommc.cleanroom.event.internal.Space;
import com.cleanroommc.cleanroom.mod.Mods;
import com.cleanroommc.cleanroom.util.HideFromUserdev;
import net.minecraftforge.fml.common.FMLLog;
import net.minecraftforge.fml.common.Loader;
import net.minecraftforge.fml.common.eventhandler.EventBus;

import java.util.TreeSet;

import org.apache.logging.log4j.Level;

import net.minecraft.crash.CrashReport;
import net.minecraft.item.ItemStack;
import net.minecraftforge.common.ForgeHooks.SeedEntry;
import net.minecraftforge.fluids.FluidRegistry;
import net.minecraftforge.oredict.OreDictionary;

import javax.annotation.Nonnull;

public class MinecraftForge
{
    /**
     * The core Forge EventBusses, all events for Forge will be fired on these,
     * you should use this to register all your listeners.
     * This replaces every register*Handler() function in the old version of Forge.
     * TERRAIN_GEN_BUS for terrain gen events
     * ORE_GEN_BUS for ore gen events
     * EVENT_BUS for everything else
     */
    @HideFromUserdev(replacement = "com.cleanroommc.cleanroom.event.Events")
    public static final EventBus EVENT_BUS = EventScope.GLOBAL.space().bus();
    // Lanes of the global scope, so old registrations keep hearing only the bus they used
    @HideFromUserdev(replacement = "com.cleanroommc.cleanroom.event.Events")
    public static final EventBus TERRAIN_GEN_BUS = EventBus.lane(EVENT_BUS);
    @HideFromUserdev(replacement = "com.cleanroommc.cleanroom.event.Events")
    public static final EventBus ORE_GEN_BUS = EventBus.lane(EVENT_BUS);

    static
    {
        // Events.post sends these to the bus Forge always posted them on, so old listeners hear them where they did
        Space space = EVENT_BUS.space();
        space.postOn(net.minecraftforge.event.terraingen.InitNoiseGensEvent.class, TERRAIN_GEN_BUS);
        space.postOn(net.minecraftforge.event.terraingen.InitMapGenEvent.class, TERRAIN_GEN_BUS);
        space.postOn(net.minecraftforge.event.terraingen.PopulateChunkEvent.Populate.class, TERRAIN_GEN_BUS);
        space.postOn(net.minecraftforge.event.terraingen.DecorateBiomeEvent.Decorate.class, TERRAIN_GEN_BUS);
        space.postOn(net.minecraftforge.event.terraingen.SaplingGrowTreeEvent.class, TERRAIN_GEN_BUS);
        space.postOn(net.minecraftforge.event.terraingen.WorldTypeEvent.InitBiomeGens.class, TERRAIN_GEN_BUS);
        space.postOn(net.minecraftforge.event.terraingen.WorldTypeEvent.BiomeSize.class, TERRAIN_GEN_BUS);
        space.postOn(net.minecraftforge.event.terraingen.BiomeEvent.GetVillageBlockID.class, TERRAIN_GEN_BUS);
        space.postOn(net.minecraftforge.event.terraingen.BiomeEvent.CreateDecorator.class, TERRAIN_GEN_BUS);
        space.postOn(net.minecraftforge.event.terraingen.OreGenEvent.Pre.class, ORE_GEN_BUS);
        space.postOn(net.minecraftforge.event.terraingen.OreGenEvent.Post.class, ORE_GEN_BUS);
        space.postOn(net.minecraftforge.event.terraingen.OreGenEvent.GenerateMinable.class, ORE_GEN_BUS);
    }
    public static final String MC_VERSION = Loader.MC_VERSION;

    static final ForgeInternalHandler INTERNAL_HANDLER = new ForgeInternalHandler();

    /**
     * Register a new seed to be dropped when breaking tall grass.
     *
     * @param seed The item to drop as a seed.
     * @param weight The relative probability of the seeds,
     *               where wheat seeds are 10.
     *
     * Note: These functions may be going away soon, we're looking into loot tables....
     */
    public static void addGrassSeed(@Nonnull ItemStack seed, int weight)
    {
        addGrassSeed(new SeedEntry(seed, weight));
    }
    public static void addGrassSeed(SeedEntry seed)
    {
        ForgeHooks.seedList.add(seed);
    }

   /**
    * Method invoked by FML before any other mods are loaded.
    */
   public static void initialize()
   {
       FMLLog.log.info("Cleanroom v{} Initialized", Mods.get("cleanroom").version());

       OreDictionary.getOreName(0);

       UsernameCache.load();
       // Load before all the mods, so MC owns the MC fluids
       FluidRegistry.validateFluidRegistry();
       ForgeHooks.initTools();

       //For all the normal CrashReport classes to be defined. We're in MC's classloader so this should all be fine
       new CrashReport("ThisIsFake", new Exception("Not real"));
   }
}
