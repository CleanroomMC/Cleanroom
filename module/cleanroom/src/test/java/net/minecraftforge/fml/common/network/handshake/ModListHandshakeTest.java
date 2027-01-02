/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package net.minecraftforge.fml.common.network.handshake;

import com.cleanroommc.cleanroom.common.network.CleanroomHandshake;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import net.minecraftforge.fml.common.network.ByteBufUtils;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ModListHandshakeTest {

    @Test
    void forgeModListHasNoProtocol() {
        ByteBuf buffer = Unpooled.buffer();
        ByteBufUtils.writeVarInt(buffer, 1, 2);
        ByteBufUtils.writeUTF8String(buffer, "forge");
        ByteBufUtils.writeUTF8String(buffer, "14.23.5.2860");
        FMLHandshakeMessage.ModList read = new FMLHandshakeMessage.ModList();
        read.fromBytes(buffer);
        assertThat(read.cleanroom).isEqualTo(CleanroomHandshake.ABSENT);
        assertThat(read.modList()).containsEntry("forge", "14.23.5.2860");
    }

    @Test
    void cachedDigestsFillOnlyTheSpaceLeftInTheClientPayload() {
        FMLHandshakeMessage.ModList message = new FMLHandshakeMessage.ModList(List.of());
        message.modList().put("one", "1".repeat(16_300));
        message.modList().put("two", "2".repeat(16_300));
        Map<String, byte[]> digests = new LinkedHashMap<>();
        for (int i = 0; i < 20; i++) {
            digests.put("data/category" + i, new byte[32]);
        }
        message.cleanroom = CleanroomHandshake.local(Map.of(), digests, message.cleanroomBudget());

        ByteBuf buffer = Unpooled.buffer();
        try {
            buffer.writeByte(0);
            message.toBytes(buffer);
            assertThat(buffer.readableBytes()).isLessThanOrEqualTo(32_767);
            buffer.skipBytes(1);
            FMLHandshakeMessage.ModList read = new FMLHandshakeMessage.ModList();
            read.fromBytes(buffer);
            assertThat(read.modList()).isEqualTo(message.modList());
            assertThat(read.cleanroom.protocol()).isEqualTo(CleanroomHandshake.PROTOCOL_VERSION);
            assertThat(read.cleanroom.digests()).containsOnlyKeys("data/category0", "data/category1", "data/category2");
            assertThat(buffer.isReadable()).isFalse();
        } finally {
            buffer.release();
        }
    }

}
