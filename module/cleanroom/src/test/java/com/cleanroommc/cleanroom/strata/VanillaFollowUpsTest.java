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

import zone.rong.imaginebreaker.Index;
import zone.rong.imaginebreaker.api.ImagineBreaker;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import net.minecraft.advancements.AdvancementManager;
import net.minecraft.advancements.FunctionManager;
import net.minecraft.init.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.management.PlayerList;
import net.minecraft.world.WorldServer;
import net.minecraft.world.gen.structure.template.TemplateManager;
import net.minecraft.world.storage.loot.LootTableManager;
import net.minecraftforge.fml.common.IFMLSidedHandler;

import java.util.Set;

import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Which of vanilla's managers reload after each category.
 */
class VanillaFollowUpsTest {

    private static final ImagineBreaker BREAKER = Index.get();

    private final AdvancementManager advancements = mock(AdvancementManager.class);
    private final FunctionManager functions = mock(FunctionManager.class);
    private final PlayerList players = mock(PlayerList.class);
    private final LootTableManager loot = mock(LootTableManager.class);
    private final TemplateManager structures = mock(TemplateManager.class);

    private IFMLSidedHandler before;

    private static void followUps(Set<Vein<?, ?>> applied, Set<Vein<?, ?>> failed) {
        StrataSystem.followUps(new StrataPipeline.Generation(Set.of(Basin.DATA), applied, failed, 0, 0));
    }

    @BeforeEach
    void start() {
        Bootstrap.register();
        WorldServer world = mock(WorldServer.class);
        when(world.getLootTableManager()).thenReturn(loot);
        when(world.getStructureTemplateManager()).thenReturn(structures);
        MinecraftServer server = mock(MinecraftServer.class);
        server.worlds = new WorldServer[] { world };
        when(server.getAdvancementManager()).thenReturn(advancements);
        when(server.getFunctionManager()).thenReturn(functions);
        when(server.getPlayerList()).thenReturn(players);
        before = StrataFixture.sidedHandler((_, method, _) -> method.getName().equals("getServer") ? server : null);
    }

    @AfterEach
    void stop() {
        StrataFixture.sidedHandler(before);
    }

    @Test
    void functionsReloadBeforeTheAdvancementsThatRewardThemAndPlayersSaveFirst() {
        followUps(Set.of(VanillaFunctions.FUNCTIONS), Set.of());
        InOrder order = inOrder(functions, players, advancements);
        order.verify(functions).reload();
        order.verify(players).saveAllPlayerData();
        order.verify(advancements).reload();
        order.verify(players).reloadResources();
        verifyNoInteractions(loot, structures);
    }

}
