/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.config;

import net.minecraftforge.common.config.Config;

@Config(modid = "cleanroom", name = "cleanroom/compatibility")
@Config.RequiresMcRestart
public final class CompatibilityConfig {

    @Config.Comment("Allow Field.get/set calls to work again when they hit final/inaccessible fields.")
    public static boolean reflectFields = true;

    @Config.Comment("Allow URLClassLoader casts followed by getURLs() to work on loaders that are no longer URLClassLoaders.")
    public static boolean classLoaderUrls = true;

    @Config.Comment("new ScriptEngineManager() returns a manager that knows the bundled Nashorn.")
    public static boolean scriptEngine = true;

    @Config.Comment("UUID::fromString accepts malformed UUIDs that Java 8 accepted.")
    public static boolean malformedUuid = true;

    @Config.Comment("Redirect removed javax (Java EE) packages to their new jakarta replacements.")
    public static boolean jakarta = true;

    @Config.Comment("Redirect removed internal sun.reflect.Reflection class to a mocked class.")
    public static boolean sunReflection = true;

    @Config.Comment("Redirect oshi.SystemInfo to the new bundled FFM-based oshi.") public static boolean oshi = true;

    @Config.Comment("getCodeSource().getLocation().toURI() yields the jar file for classes loaded from a jar.")
    public static boolean codeSourceUri = true;

    @Config.Comment("HashMap.computeIfAbsent tolerates mapping functions that modify the map, as Java 8 did.")
    public static boolean computeIfAbsent = true;

    @Config.Comment("Redirect old Futures.addCallback overload that newer Guava removed.")
    public static boolean futuresAddCallback = true;

    @Config.Comment("(X[]) collection.toArray() becomes collection.toArray(new X[0]).")
    public static boolean toArrayCast = true;

    @Config.Comment("Redirect AWT clipboard, screen, Desktop, JOptionPane and JFileChooser calls, which fail headless, to SDL on the client.")
    public static boolean awt = true;

    @Config.Comment("Redirect the JDK's removed jdk.nashorn and jdk.internal.dynalink to the bundled Nashorn and jdk.dynalink.")
    public static boolean nashorn = true;

    @Config.Comment("Unsafe.ensureClassInitialized, which Java 22 removed, initializes the class through ImagineBreaker.")
    public static boolean unsafeClassInit = true;

    @Config.Comment("Field.class.getDeclaredField(\"modifiers\"), which Java 12 hid, returns a stand-in whose writes do nothing.")
    public static boolean fieldModifiers = true;

    @Config.Comment("Thread.stop, which Java 20 made throw, interrupts the thread instead.")
    public static boolean threadStop = true;

    @Config.Comment("Patches for single mods, for when a mod fixes the problem on its own side")
    public static final Mods MODS = new Mods();

    public static final class Mods {

        @Config.Comment({ "Patch Advanced Rocketry", "https://www.curseforge.com/minecraft/mc-mods/advanced-rocketry" })
        public boolean advancedRocketry = true;
        @Config.Comment({
                        "Patch AE2 Unofficial Extended Life",
                        "https://www.curseforge.com/minecraft/mc-mods/ae2-extended-life"
                })
        public boolean appliedEnergistics2 = true;
        @Config.Comment({
                        "Patch Armourer's Workshop", "https://www.curseforge.com/minecraft/mc-mods/armourers-workshop"
                })
        public boolean armourersWorkshop = true;
        @Config.Comment({ "Patch Barkifier", "https://www.curseforge.com/minecraft/mc-mods/barkifier" })
        public boolean barkifier = true;
        @Config.Comment({
                        "Patch Bauble Shulker Boxes",
                        "https://www.curseforge.com/minecraft/mc-mods/bauble-shulker-boxes"
                })
        public boolean baubleShulkerBoxes = true;
        @Config.Comment({ "Patch Better Diving", "https://www.curseforge.com/minecraft/mc-mods/better-diving" })
        public boolean betterDiving = true;
        @Config.Comment({ "Patch Better Records", "https://www.curseforge.com/minecraft/mc-mods/better-records" })
        public boolean betterRecords = true;

        @Config.Comment({ "Patch Better Sprinting", "https://www.curseforge.com/minecraft/mc-mods/better-sprinting" })
        public boolean betterSprinting = true;
        @Config.Comment({ "Patch Controllable", "https://www.curseforge.com/minecraft/mc-mods/controllable" })
        public boolean controllable = true;
        @Config.Comment({ "Patch CraftTweaker", "https://www.curseforge.com/minecraft/mc-mods/crafttweaker" })
        public boolean craftTweaker = true;
        @Config.Comment({ "Patch Crossbow", "https://www.curseforge.com/minecraft/mc-mods/crossbow-mod" })
        public boolean crossbow = true;
        @Config.Comment({ "Patch Dark Theme Mod", "https://www.curseforge.com/minecraft/mc-mods/dark-theme-mod" })
        public boolean darkTheme = true;
        @Config.Comment({
                        "Patch Enchantments Control",
                        "https://www.curseforge.com/minecraft/mc-mods/enchantments-control"
                })
        public boolean enchantmentsControl = true;
        @Config.Comment({ "Patch EnderCore", "https://www.curseforge.com/minecraft/mc-mods/endercore" })
        public boolean enderCore = true;
        @Config.Comment({ "Patch Ender IO", "https://www.curseforge.com/minecraft/mc-mods/ender-io" })
        public boolean enderIO = true;
        @Config.Comment({ "Patch Ender Utilities", "https://www.curseforge.com/minecraft/mc-mods/ender-utilities" })
        public boolean enderUtilities = true;
        @Config.Comment({
                        "Patch EXCore's quad helper, and the copies of it in Ender Compass and Ender's Magic",
                        "https://www.curseforge.com/minecraft/mc-mods/excore"
                })
        public boolean exCore = true;
        @Config.Comment("Patch Extra Utilities 2") public boolean extraUtilities2 = true;
        @Config.Comment("Patch Forge Multipart CBE") public boolean forgeMultipart = true;
        @Config.Comment({
                        "Patch FTB Quests and Item Filters",
                        "https://www.curseforge.com/minecraft/mc-mods/ftb-quests-forge"
                })
        public boolean ftbQuests = true;
        @Config.Comment({
                        "Patch Forgelin-Continuous", "https://www.curseforge.com/minecraft/mc-mods/forgelin-continuous"
                })
        public boolean forgelinContinuous = true;
        @Config.Comment({ "Patch Future MC", "https://www.curseforge.com/minecraft/mc-mods/future-mc" })
        public boolean futureMC = true;
        @Config.Comment({ "Patch HammerLib", "https://www.curseforge.com/minecraft/mc-mods/hammer-lib" })
        public boolean hammerLib = true;
        @Config.Comment({ "Patch Hwyla", "https://www.curseforge.com/minecraft/mc-mods/hwyla" })
        public boolean hwyla = true;
        @Config.Comment({ "Patch LagGoggles", "https://www.curseforge.com/minecraft/mc-mods/laggoggles" })
        public boolean lagGoggles = true;
        @Config.Comment({ "Patch IndustrialCraft 2", "https://www.curseforge.com/minecraft/mc-mods/industrial-craft" })
        public boolean industrialCraft2 = true;
        @Config.Comment({ "Patch LibrarianLib", "https://www.curseforge.com/minecraft/mc-mods/librarianlib" })
        public boolean librarianLib = true;
        @Config.Comment({ "Patch LittleTiles", "https://www.curseforge.com/minecraft/mc-mods/littletiles" })
        public boolean littleTiles = true;
        @Config.Comment({ "Patch Logistics Pipes", "https://www.curseforge.com/minecraft/mc-mods/logistics-pipes" })
        public boolean logisticsPipes = true;
        @Config.Comment({
                        "Load the models of many mods' own model loaders on several threads, such as Tinkers' Construct,",
                        "CTM, Forestry, Mekanism and HBM"
                })
        public boolean modelLoaders = true;
        @Config.Comment({ "Patch Lockdown", "https://www.curseforge.com/minecraft/mc-mods/lockdown" })
        public boolean lockdown = true;
        @Config.Comment({ "Patch Lootr", "https://www.curseforge.com/minecraft/mc-mods/lootr" })
        public boolean lootr = true;
        @Config.Comment("Patch the fuel handlers of mods made with MCreator") public boolean mcreator = true;
        @Config.Comment({ "Patch MCEF", "https://www.curseforge.com/minecraft/mc-mods/mcef" })
        public boolean mcef = true;
        @Config.Comment({ "Patch McJtyLib", "https://www.curseforge.com/minecraft/mc-mods/mcjtylib" })
        public boolean mcjtyLib = true;
        @Config.Comment({
                        "Patch Sound Device Options", "https://www.curseforge.com/minecraft/mc-mods/more-sound-config"
                })
        public boolean moreSoundConfig = true;
        @Config.Comment({ "Patch OpenComputers", "https://www.curseforge.com/minecraft/mc-mods/opencomputers" })
        public boolean openComputers = true;
        @Config.Comment({ "Patch OpenModsLib", "https://www.curseforge.com/minecraft/mc-mods/openmodslib" })
        public boolean openMods = true;
        @Config.Comment({
                        "Patch Open Terrain Generator",
                        "https://www.curseforge.com/minecraft/mc-mods/open-terrain-generator"
                })
        public boolean openTerrainGenerator = true;
        @Config.Comment({ "Patch Patchouli", "https://www.curseforge.com/minecraft/mc-mods/patchouli" })
        public boolean patchouli = true;
        @Config.Comment({ "Patch Project Red - Core", "https://www.curseforge.com/minecraft/mc-mods/project-red-core" })
        public boolean projectRedCore = true;
        @Config.Comment({
                        "Patch Project Red - Integration",
                        "https://www.curseforge.com/minecraft/mc-mods/project-red-integration"
                })
        public boolean projectRedIntegration = true;
        @Config.Comment({
                        "Patch PTRLib, Decocraft's model library", "https://www.curseforge.com/minecraft/mc-mods/ptrlib"
                })
        public boolean ptrLib = true;
        @Config.Comment({ "Patch RebornCore", "https://www.curseforge.com/minecraft/mc-mods/reborncore" })
        public boolean rebornCore = true;
        @Config.Comment({ "Patch Recurrent Complex", "https://www.curseforge.com/minecraft/mc-mods/recurrent-complex" })
        public boolean recurrentComplex = true;
        @Config.Comment({ "Patch Serene Seasons", "https://www.curseforge.com/minecraft/mc-mods/serene-seasons" })
        public boolean sereneSeasons = true;
        @Config.Comment({
                        "Patch Simply Hot Springs", "https://www.curseforge.com/minecraft/mc-mods/simply-hot-springs"
                })
        public boolean simplyHotSprings = true;
        @Config.Comment({ "Patch Solar Flux Reborn", "https://www.curseforge.com/minecraft/mc-mods/solar-flux-reborn" })
        public boolean solarFlux = true;
        @Config.Comment({ "Patch Sounds Extended", "https://www.curseforge.com/minecraft/mc-mods/sounds-extended" })
        public boolean soundsExtended = true;
        @Config.Comment({ "Patch Subaquatic", "https://www.curseforge.com/minecraft/mc-mods/subaquatic" })
        public boolean subaquatic = true;
        @Config.Comment({
                        "Patch SuperMartijn642's Core Lib and Fusion",
                        "https://www.curseforge.com/minecraft/mc-mods/supermartijn642s-core-lib"
                })
        public boolean superMartijn642 = true;
        @Config.Comment({ "Patch Thaumcraft", "https://www.curseforge.com/minecraft/mc-mods/thaumcraft" })
        public boolean thaumcraft = true;
        @Config.Comment("Patch Thaumcraft Fix") public boolean thaumcraftFix = true;
        @Config.Comment({ "Patch TombManyGraves", "https://www.curseforge.com/minecraft/mc-mods/tomb-many-graves" })
        public boolean tombManyGraves = true;
        @Config.Comment({ "Patch Water Power", "https://www.curseforge.com/minecraft/mc-mods/water-power" })
        public boolean waterPower = true;
        @Config.Comment({ "Patch ZeroCore 2", "https://www.curseforge.com/minecraft/mc-mods/zerocore" })
        public boolean zeroCore = true;

        private Mods() { }

    }

    private CompatibilityConfig() { }

}
