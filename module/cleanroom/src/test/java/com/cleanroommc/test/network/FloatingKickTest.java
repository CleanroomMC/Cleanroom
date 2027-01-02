/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */
package com.cleanroommc.test.network;

import zone.rong.imaginebreaker.Index;
import zone.rong.imaginebreaker.api.ImagineBreaker;

import com.google.common.util.concurrent.Futures;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.entity.player.PlayerCapabilities;
import net.minecraft.init.Bootstrap;
import net.minecraft.network.NetHandlerPlayServer;
import net.minecraft.network.NetworkManager;
import net.minecraft.network.play.client.CPacketPlayer;
import net.minecraft.profiler.Profiler;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.management.PlayerInteractionManager;
import net.minecraft.server.management.PlayerList;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.world.WorldServer;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A server that forbids flight kicks whoever stays in the air for 80 ticks without falling.
 */
public class FloatingKickTest {

    private final NetworkManager network = mock(NetworkManager.class);
    private final EntityPlayerMP player = mock(EntityPlayerMP.class);

    private NetHandlerPlayServer connection;

    @BeforeAll
    static void bootstrap() {
        Bootstrap.register();
    }

    @BeforeEach
    void setUp() {
        ImagineBreaker breaker = Index.get();
        WorldServer world = mock(WorldServer.class);
        when(world.isCallingFromMinecraftThread()).thenReturn(true);

        MinecraftServer server = mock(MinecraftServer.class);
        PlayerList players = mock(PlayerList.class);
        when(server.getWorld(0)).thenReturn(world);
        when(server.getPlayerList()).thenReturn(players);
        when(server.addScheduledTask(any(Runnable.class))).thenReturn(Futures.immediateFuture(null));
        breaker.set(server, breaker.declaredField(MinecraftServer.class, "profiler"), new Profiler());

        when(player.getServerWorld()).thenReturn(world);
        when(player.isInvulnerableDimensionChange()).thenReturn(true);
        when(player.getEntityBoundingBox()).thenReturn(new AxisAlignedBB(0, 0, 0, 1, 2, 1));
        when(player.getLowestRidingEntity()).thenReturn(player);
        doAnswer(call -> {
            player.posY += call.getArgument(2, Double.class);
            return null;
        }).when(player).move(any(), anyDouble(), anyDouble(), anyDouble());
        breaker.set(player, breaker.declaredField(EntityPlayer.class, "capabilities"), new PlayerCapabilities());
        breaker.set(player, breaker.declaredField(EntityPlayerMP.class, "interactionManager"),
                mock(PlayerInteractionManager.class));
        connection = new NetHandlerPlayServer(server, network, player);
    }

    @Test
    void aLongFallIsNotFloating() {
        move(-0.5);
        verify(network, never()).disableAutoRead();
    }

    @Test
    void hoveringIsFloating() {
        move(0);
        verify(network, atLeastOnce()).disableAutoRead();
    }

    private void move(double perTick) {
        for (int tick = 0; tick < 100; tick++) {
            connection.processPlayer(new CPacketPlayer.Position(0, player.posY + perTick, 0, false));
            connection.update();
        }
    }

}
