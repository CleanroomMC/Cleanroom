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

import com.cleanroommc.cleanroom.event.Events;
import com.cleanroommc.cleanroom.strata.event.StrataReloadedEvent;
import com.cleanroommc.cleanroom.strata.event.VeinReloadedEvent;
import com.cleanroommc.cleanroom.strata.sync.StrataSync;
import com.cleanroommc.cleanroom.util.CleanroomLog;

import org.jspecify.annotations.Nullable;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.text.translation.LanguageMap;
import net.minecraft.world.WorldServer;
import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraftforge.fml.common.gameevent.PlayerEvent;
import net.minecraftforge.fml.relauncher.Side;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

/**
 * Reloads layered data and assets.
 * <p>
 * Mods register each {@link Vein} during {@link com.cleanroommc.cleanroom.strata.event.StrataSetupEvent}. Server
 * categories load when a server starts, and client ones when the game finishes loading and on every resource reload.
 * The {@code reload} methods load any of them again, with whatever depends on them, and may be called from any thread.
 * {@link VeinReloadedEvent} follows for each category, and {@link StrataReloadedEvent} once a side reloaded them all.
 */
public final class StrataSystem {

    private static final StrataRegistry REGISTRY = new StrataRegistry();
    private static final StrataPipeline INITIAL_PIPELINE = new StrataPipeline(REGISTRY, _ -> { });
    private static final StrataPipeline CLIENT_PIPELINE = new StrataPipeline(REGISTRY, ClientStrataHooks::reading,
            generation -> {
                ClientStrataHooks.applied(generation);
                reloaded(Side.CLIENT, generation);
            });

    private static volatile @Nullable Server server;

    private StrataSystem() { }

    public static StrataRegistry registry() {
        return REGISTRY;
    }

    public static StrataPipeline pipeline() {
        Server current = server;
        return current == null ? INITIAL_PIPELINE : current.pipeline();
    }

    public static StrataPipeline clientPipeline() {
        return CLIENT_PIPELINE;
    }

    public static CompletableFuture<StrataPipeline.Generation> reload() {
        Reported.forget();
        return reloadServer(veins(Side.SERVER));
    }

    public static CompletableFuture<StrataPipeline.Generation> reload(Basin basin) {
        Objects.requireNonNull(basin, "basin");
        if (REGISTRY.basins().stream().noneMatch(registered -> registered == basin)) {
            throw new IllegalArgumentException("Strata basin '" + basin.id() + "' is not registered");
        }
        return reload(REGISTRY.veins().stream().filter(vein -> vein.basin() == basin).toList());
    }

    public static CompletableFuture<StrataPipeline.Generation> reload(Vein<?, ?> first, Vein<?, ?>... more) {
        List<Vein<?, ?>> veins = new ArrayList<>(List.of(more));
        veins.addFirst(first);
        return reload(veins);
    }

    public static CompletableFuture<StrataPipeline.Generation> reload(Collection<? extends Vein<?, ?>> veins) {
        Set<Side> sides = EnumSet.noneOf(Side.class);
        for (Vein<?, ?> vein : veins) {
            if (REGISTRY.get(vein.key()) != vein) {
                throw new IllegalArgumentException("Strata category '" + vein + "' is not registered");
            }
            sides.add(vein.basin().side());
        }
        if (sides.size() > 1) {
            throw new IllegalArgumentException("Strata categories on both sides can't reload together: " + veins);
        }
        if (veins.isEmpty()) {
            return CompletableFuture.completedFuture(StrataPipeline.Generation.EMPTY);
        }
        Reported.forget();
        if (sides.contains(Side.CLIENT)) {
            return FMLCommonHandler.instance().getSide().isClient()
                    ? ClientStrataHooks.reload(veins)
                    : CompletableFuture.completedFuture(StrataPipeline.Generation.EMPTY);
        }
        return reloadServer(veins);
    }

    public static @Nullable StrataSync sync() {
        Server current = server;
        return current == null ? null : current.sync();
    }

    /**
     * Posts a {@link VeinReloadedEvent} for each of {@code veins}, dependencies first.
     */
    public static void veinsReloaded(Side side, Set<Vein<?, ?>> veins) {
        for (List<Vein<?, ?>> wave : REGISTRY.waves()) {
            for (Vein<?, ?> vein : wave) {
                if (veins.contains(vein)) {
                    StrataPipeline.guarded("A VeinReloadedEvent listener threw for category '" + vein + "'",
                            () -> Events.post(new VeinReloadedEvent(side, vein)));
                }
            }
        }
    }

    static void login(PlayerEvent.PlayerLoggedInEvent event) {
        Server current = server;
        if (current != null && event.player instanceof EntityPlayerMP player) {
            current.sync().login(player);
        }
    }

    /**
     * Loads every category of {@code side} and waits for it on the side's game thread.
     *
     * @throws IllegalStateException if one of them fails, since it has no earlier result to keep
     */
    static void load(Side side) {
        List<Vein<?, ?>> veins = veins(side);
        StrataPipeline pipeline = side.isClient() ? CLIENT_PIPELINE : pipeline();
        pipeline.await(side.isClient() ? ClientStrataHooks.submit(veins) : reloadServer(veins));
        String missing = veins.stream()
                .filter(vein -> vein.applied() == null)
                .map(Vein::key)
                .collect(Collectors.joining(", "));
        if (!missing.isEmpty()) {
            throw new IllegalStateException("Strata categories " + missing
                            + " failed to load and have no valid result, see the log for why");
        }
    }

    static List<Vein<?, ?>> veins(Side side) {
        return REGISTRY.veins().stream().filter(vein -> vein.basin().side() == side).toList();
    }

    /**
     * Refreshes the vanilla managers that read a reloaded category.
     */
    static void followUps(StrataPipeline.Generation generation) {
        if (generation.applied(VanillaRecipes.RECIPES)) {
            VanillaRecipes.announceServerRebuild();
        }
        if (generation.applied(VanillaLang.LANG)) {
            LanguageMap.apply(VanillaLang.LANG.live(Side.SERVER));
        }
        MinecraftServer server = FMLCommonHandler.instance().getMinecraftServerInstance();
        if (server == null || server.worlds == null || server.worlds.length == 0 || server.worlds[0] == null) {
            return;
        }
        // Fills the manager's own tables again, which GroovyScript reads when this call returns
        if (generation.applied(VanillaLootTables.LOOT_TABLES)
                || generation.attempted(VanillaLootTables.LOOT_TABLES)
                        && VanillaLootTables.LOOT_TABLES.applied() == null) {
            server.worlds[0].getLootTableManager().reloadLootTables();
        }
        boolean functions = generation.attempted(VanillaFunctions.FUNCTIONS);
        if (functions) {
            server.getFunctionManager().reload();
        }
        if (functions || generation.attempted(VanillaAdvancements.ADVANCEMENTS)) {
            server.getPlayerList().saveAllPlayerData();
            server.getAdvancementManager().reload();
            server.getPlayerList().reloadResources();
        }
        if (generation.attempted(VanillaStructures.STRUCTURES)) {
            for (WorldServer world : server.worlds) {
                world.getStructureTemplateManager().clear();
            }
        }
    }

    static void serverStarting(MinecraftServer game) {
        StrataSync sync = new StrataSync(game);
        StrataPipeline pipeline = new StrataPipeline(REGISTRY, generation -> {
            try {
                StrataPipeline.guarded("Vanilla failed to follow a Strata reload", () -> followUps(generation));
                reloaded(Side.SERVER, generation);
            } finally {
                sync.applied(generation);
            }
        });
        server = new Server(game, pipeline, sync);
    }

    static void serverStopped() {
        Server stopped = server;
        if (stopped == null) {
            return;
        }
        stopped.pipeline().stop();
        stopped.sync().stop();
        server = null;
    }

    private static void reloaded(Side side, StrataPipeline.Generation generation) {
        veinsReloaded(side, generation.applied());
        if (veins(side).stream().allMatch(generation::attempted)) {
            Events.post(new StrataReloadedEvent(side, generation));
        }
    }

    private static CompletableFuture<StrataPipeline.Generation> reloadServer(Collection<? extends Vein<?, ?>> veins) {
        Server current = server;
        if (current == null) {
            CleanroomLog.strata().debug("Skipping the Strata reload of {}, because no server is running", veins);
            return CompletableFuture.completedFuture(StrataPipeline.Generation.EMPTY);
        }
        return current.pipeline().reload(veins, current.game()::addScheduledTask);
    }

    private record Server(MinecraftServer game, StrataPipeline pipeline, StrataSync sync) { }

}
