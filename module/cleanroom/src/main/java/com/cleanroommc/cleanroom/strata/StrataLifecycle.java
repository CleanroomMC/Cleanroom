/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata;

import com.cleanroommc.cleanroom.boot.bedrock.SourceIndex;
import com.cleanroommc.cleanroom.boot.bedrock.SourceScan;
import com.cleanroommc.cleanroom.boot.util.Parallelism;
import com.cleanroommc.cleanroom.command.CommandHand;
import com.cleanroommc.cleanroom.command.CommandView;
import com.cleanroommc.cleanroom.common.crafting.CraftingLookup;
import com.cleanroommc.cleanroom.event.Event;
import com.cleanroommc.cleanroom.event.Events;
import com.cleanroommc.cleanroom.label.Labels;
import com.cleanroommc.cleanroom.mod.forge.ForgeLifecycle;
import com.cleanroommc.cleanroom.profiler.CommandProfile;
import com.cleanroommc.cleanroom.profiler.Profiler;
import com.cleanroommc.cleanroom.profiler.ReportMessage;
import com.cleanroommc.cleanroom.profiler.client.ProfilerClient;
import com.cleanroommc.cleanroom.strata.client.VanillaSounds;
import com.cleanroommc.cleanroom.strata.command.CommandStrata;
import com.cleanroommc.cleanroom.strata.dialect.JsonDialect;
import com.cleanroommc.cleanroom.strata.event.StrataSetupEvent;
import com.cleanroommc.cleanroom.strata.source.Discovery;
import com.cleanroommc.cleanroom.strata.source.StratumIndex;
import com.cleanroommc.cleanroom.strata.source.StratumProviders;
import com.cleanroommc.cleanroom.strata.source.WorldMigration;
import com.cleanroommc.cleanroom.strata.sync.StrataSync;
import com.cleanroommc.cleanroom.unify.UnifyDigest;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.Debugging;

import com.google.common.eventbus.Subscribe;
import org.jspecify.annotations.Nullable;

import net.minecraft.command.CommandBase;
import net.minecraft.command.ICommand;
import net.minecraft.command.ICommandSender;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.JsonUtils;
import net.minecraft.util.text.TextComponentTranslation;
import net.minecraft.util.text.TextFormatting;
import net.minecraft.world.storage.ISaveFormat;
import net.minecraftforge.event.furnace.FurnaceFuelBurnTimeEvent;
import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraftforge.fml.common.ModContainer;
import net.minecraftforge.fml.common.event.FMLLoadCompleteEvent;
import net.minecraftforge.fml.common.event.FMLModIdMappingEvent;
import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
import net.minecraftforge.fml.common.event.FMLServerAboutToStartEvent;
import net.minecraftforge.fml.common.event.FMLServerStartedEvent;
import net.minecraftforge.fml.common.event.FMLServerStartingEvent;
import net.minecraftforge.fml.common.event.FMLServerStoppedEvent;
import net.minecraftforge.fml.common.gameevent.PlayerEvent;
import net.minecraftforge.fml.relauncher.Side;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.stream.Collectors;

/**
 * Wires Strata into the game lifecycle.
 */
public final class StrataLifecycle {

    private static final String FACTORIES = "_factories.json";

    public static void setup() {
        StrataRegistry registry = StrataSystem.registry().open();
        registry.register("minecraft", VanillaAdvancements.ADVANCEMENTS, VanillaLootTables.LOOT_TABLES,
                VanillaFunctions.FUNCTIONS, VanillaStructures.STRUCTURES, VanillaRecipes.RECIPES,
                VanillaSmelting.SMELTING, VanillaFuels.FUELS);
        if (FMLCommonHandler.instance().getSide().isServer()) {
            registry.register("minecraft", VanillaLang.LANG);
        } else {
            registry.register("minecraft", VanillaLang.CLIENT_LANG);
            registry.register("minecraft", VanillaSounds.SOUNDS);
        }
        Labels.register(registry);
        Debugging.run("cleanroom.strata.debug", () -> StrataDebug.register(registry));
        Events.post(new StrataSetupEvent(registry));
        SourceIndex bedrock = SourceIndex.current();
        for (ModContainer mod : ForgeLifecycle.current().active()) {
            factories(registry, bedrock, mod);
        }
        Labels.registered(registry);
        registry.freeze();
    }

    public static void reloadCommand(MinecraftServer server, ICommandSender sender, ICommand command) {
        if (!server.isCallingFromMinecraftThread()) {
            server.addScheduledTask(() -> reloadCommand(server, sender, command));
            return;
        }
        report(sender, StrataSystem.reload(), server::addScheduledTask, command);
    }

    /**
     * @param command tells operators too when the reload went well, null for the sender alone
     */
    public static void report(ICommandSender sender, CompletableFuture<StrataPipeline.Generation> reload,
            Executor scheduler, @Nullable ICommand command) {
        reload.whenComplete((generation, error) -> scheduler.execute(() -> {
            if (error != null) {
                sender.sendMessage(colored("cleanroom.reload.failed", TextFormatting.RED, Parallelism.unwrap(error)));
                return;
            }
            String kept = generation.failed().stream().map(Vein::key).collect(Collectors.joining(", "));
            if (generation.basins().isEmpty()) {
                sender.sendMessage(colored("cleanroom.reload.skipped", TextFormatting.YELLOW));
            } else if (generation.applied().isEmpty() && !generation.failed().isEmpty()) {
                sender.sendMessage(colored("cleanroom.reload.failed", TextFormatting.RED, kept));
            } else if (!generation.failed().isEmpty()) {
                sender.sendMessage(colored("cleanroom.reload.partial", TextFormatting.YELLOW,
                        generation.applied().size(), generation.millis()));
                sender.sendMessage(colored("cleanroom.reload.kept", TextFormatting.RED, kept));
            } else {
                Object[] result = { generation.applied().size(), generation.millis() };
                if (command == null) {
                    sender.sendMessage(new TextComponentTranslation("cleanroom.reload.applied", result));
                } else {
                    CommandBase.notifyCommandListener(sender, command, "cleanroom.reload.applied", result);
                }
            }
            if (generation.malformed() > 0) {
                sender.sendMessage(colored("cleanroom.reload.malformed", TextFormatting.YELLOW,
                        generation.malformed()));
            }
        }));
    }

    private static TextComponentTranslation colored(String key, TextFormatting color, Object... args) {
        TextComponentTranslation text = new TextComponentTranslation(key, args);
        text.getStyle().setColor(color);
        return text;
    }

    private static void factories(StrataRegistry registry, @Nullable SourceIndex bedrock, ModContainer mod) {
        File file = mod.getResource();
        if (file == null || !file.exists()) {
            return;
        }
        List<String> kinds = List.of("recipes", "advancements");
        SourceScan scan = bedrock == null ? null : bedrock.source(file.toPath());
        if (scan != null
                && kinds.stream().noneMatch(kind -> scan.has(Discovery.legacyPath(mod.getModId(), kind) + FACTORIES))) {
            return;
        }
        try (StratumIndex source = StratumIndex.open(file.toPath())) {
            for (String kind : kinds) {
                String name = Discovery.legacyPath(mod.getModId(), kind) + FACTORIES;
                try {
                    if (source.has(name)) {
                        registry.conditions()
                                .legacyBridge()
                                .factories(mod.getModId(), kind, JsonUtils.getJsonObject(JsonDialect.parse(
                                                        source.read(name), () -> name + " of '" + mod.getModId() + "'"),
                                                FACTORIES));
                    }
                } catch (Exception e) {
                    CleanroomLog.strata()
                            .error("Skipping the conditions in {} of mod '{}': {}", name, mod.getModId(), e.toString());
                }
            }
        } catch (IOException e) {
            CleanroomLog.strata()
                    .error("Skipping the condition factories of mod '{}': {}", mod.getModId(), e.toString());
        }
    }

    @Subscribe
    public void preInit(FMLPreInitializationEvent event) {
        StrataSync.init();
        ReportMessage.init();
        Events.on(PlayerEvent.PlayerLoggedInEvent.class).listen(StrataSystem::login);
        Events.on(FurnaceFuelBurnTimeEvent.class).at(Event.Priority.HIGH).listen(VanillaFuels::onBurnTime);
        Debugging.runWith("cleanroom.unify.digest", UnifyDigest::init);
        if (event.getSide().isClient()) {
            ClientStrataHooks.init();
            ProfilerClient.init();
        }
    }

    @Subscribe
    public void idMapping(FMLModIdMappingEvent event) {
        if (event.isFrozen) {
            VanillaRecipes.reverted();
        }
    }

    @Subscribe
    public void loadComplete(FMLLoadCompleteEvent event) {
        if (event.getSide().isClient()) {
            StrataSystem.load(Side.CLIENT);
        }
    }

    @Subscribe
    public void serverAboutToStart(FMLServerAboutToStartEvent event) {
        MinecraftServer server = event.getServer();
        StrataSystem.serverStarting(server);
        if (server.getFolderName() != null) {
            ISaveFormat saves = server.getActiveAnvilConverter();
            WorldMigration.migrate(saves.getFile(server.getFolderName(), "data").toPath(), saves.getFile(
                            server.getFolderName(), StratumProviders.PACKS_DIR)
                            .toPath()
                            .resolve(WorldMigration.PACK)
                            .resolve(Basin.DATA.directory()),
                    StrataSystem.registry()
                            .veins()
                            .stream()
                            .filter(vein -> vein.basin() == Basin.DATA && vein.legacyWorld())
                            .map(Vein::category)
                            .toList());
        }
        VanillaLang.serverStarting(server);
        StrataSystem.load(Side.SERVER);
    }

    @Subscribe
    public void serverStarting(FMLServerStartingEvent event) {
        event.registerServerCommand(new CommandStrata("strata", Side.SERVER, event.getServer()::addScheduledTask));
        event.registerServerCommand(new CommandHand());
        event.registerServerCommand(new CommandView());
        event.registerServerCommand(new CommandProfile());
    }

    @Subscribe
    public void serverStarted(FMLServerStartedEvent event) {
        CraftingLookup.invalidate();
        CraftingLookup.prepare();
    }

    @Subscribe
    public void serverStopped(FMLServerStoppedEvent event) {
        StrataSystem.serverStopped();
        Profiler.serverStopped();
    }

}
