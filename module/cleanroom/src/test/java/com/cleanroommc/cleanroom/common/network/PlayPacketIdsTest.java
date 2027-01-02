/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.common.network;

import zone.rong.imaginebreaker.Index;

import com.google.common.collect.BiMap;
import org.junit.jupiter.api.Test;

import net.minecraft.network.EnumConnectionState;
import net.minecraft.network.EnumPacketDirection;
import net.minecraft.network.Packet;

import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pins the PLAY packet ids, vanilla's without the recipe book's four. Cleanroom clients and servers must agree on every
 * id, so a patch that adds, drops or reorders a packet has to change this list on purpose.
 */
public class PlayPacketIdsTest {

    private static final List<String> CLIENTBOUND = List.of("SPacketSpawnObject", "SPacketSpawnExperienceOrb",
            "SPacketSpawnGlobalEntity", "SPacketSpawnMob", "SPacketSpawnPainting", "SPacketSpawnPlayer",
            "SPacketAnimation", "SPacketStatistics", "SPacketBlockBreakAnim", "SPacketUpdateTileEntity",
            "SPacketBlockAction", "SPacketBlockChange", "SPacketUpdateBossInfo", "SPacketServerDifficulty",
            "SPacketTabComplete", "SPacketChat", "SPacketMultiBlockChange", "SPacketConfirmTransaction",
            "SPacketCloseWindow", "SPacketOpenWindow", "SPacketWindowItems", "SPacketWindowProperty", "SPacketSetSlot",
            "SPacketCooldown", "SPacketCustomPayload", "SPacketCustomSound", "SPacketDisconnect", "SPacketEntityStatus",
            "SPacketExplosion", "SPacketUnloadChunk", "SPacketChangeGameState", "SPacketKeepAlive", "SPacketChunkData",
            "SPacketEffect", "SPacketParticles", "SPacketJoinGame", "SPacketMaps", "SPacketEntity",
            "SPacketEntity$S15PacketEntityRelMove", "SPacketEntity$S17PacketEntityLookMove",
            "SPacketEntity$S16PacketEntityLook", "SPacketMoveVehicle", "SPacketSignEditorOpen",
            "SPacketPlayerAbilities", "SPacketCombatEvent", "SPacketPlayerListItem", "SPacketPlayerPosLook",
            "SPacketUseBed", "SPacketDestroyEntities", "SPacketRemoveEntityEffect", "SPacketResourcePackSend",
            "SPacketRespawn", "SPacketEntityHeadLook", "SPacketSelectAdvancementsTab", "SPacketWorldBorder",
            "SPacketCamera", "SPacketHeldItemChange", "SPacketDisplayObjective", "SPacketEntityMetadata",
            "SPacketEntityAttach", "SPacketEntityVelocity", "SPacketEntityEquipment", "SPacketSetExperience",
            "SPacketUpdateHealth", "SPacketScoreboardObjective", "SPacketSetPassengers", "SPacketTeams",
            "SPacketUpdateScore", "SPacketSpawnPosition", "SPacketTimeUpdate", "SPacketTitle", "SPacketSoundEffect",
            "SPacketPlayerListHeaderFooter", "SPacketCollectItem", "SPacketEntityTeleport", "SPacketAdvancementInfo",
            "SPacketEntityProperties", "SPacketEntityEffect");
    private static final List<String> SERVERBOUND = List.of("CPacketConfirmTeleport", "CPacketTabComplete",
            "CPacketChatMessage", "CPacketClientStatus", "CPacketClientSettings", "CPacketConfirmTransaction",
            "CPacketEnchantItem", "CPacketClickWindow", "CPacketCloseWindow", "CPacketCustomPayload",
            "CPacketUseEntity", "CPacketKeepAlive", "CPacketPlayer", "CPacketPlayer$Position",
            "CPacketPlayer$PositionRotation", "CPacketPlayer$Rotation", "CPacketVehicleMove", "CPacketSteerBoat",
            "CPacketPlayerAbilities", "CPacketPlayerDigging", "CPacketEntityAction", "CPacketInput",
            "CPacketResourcePackStatus", "CPacketSeenAdvancements", "CPacketHeldItemChange",
            "CPacketCreativeInventoryAction", "CPacketUpdateSign", "CPacketAnimation", "CPacketSpectate",
            "CPacketPlayerTryUseItemOnBlock", "CPacketPlayerTryUseItem");

    @SuppressWarnings("unchecked")
    private static List<String> ids(EnumPacketDirection direction) {
        var access = Index.get();
        var maps = (Map<EnumPacketDirection, BiMap<Integer, Class<? extends Packet<?>>>>) access.get(
                EnumConnectionState.PLAY, access.declaredField(EnumConnectionState.class, "directionMaps"));
        BiMap<Integer, Class<? extends Packet<?>>> map = maps.get(direction);
        assertThat(map.keySet())
                .as(direction + " ids run from 0 without gaps")
                .containsExactlyInAnyOrderElementsOf(IntStream.range(0, map.size()).boxed().toList());
        return IntStream.range(0, map.size())
                .mapToObj(id -> map.get(id).getName().substring(map.get(id).getPackageName().length() + 1))
                .toList();
    }

    @Test
    void clientboundIdsAreFixed() {
        assertThat(ids(EnumPacketDirection.CLIENTBOUND)).containsExactlyElementsOf(CLIENTBOUND);
    }

    @Test
    void serverboundIdsAreFixed() {
        assertThat(ids(EnumPacketDirection.SERVERBOUND)).containsExactlyElementsOf(SERVERBOUND);
    }

}
