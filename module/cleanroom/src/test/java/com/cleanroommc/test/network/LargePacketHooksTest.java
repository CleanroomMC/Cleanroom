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

import com.cleanroommc.cleanroom.common.network.CleanroomHandshake;
import com.cleanroommc.cleanroom.common.network.LargePacketHooks;
import com.cleanroommc.cleanroom.util.BytesWriter;
import zone.rong.imaginebreaker.Index;
import zone.rong.imaginebreaker.api.ImagineBreaker;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.network.EnumConnectionState;
import net.minecraft.network.EnumPacketDirection;
import net.minecraft.network.NettyCompressionDecoder;
import net.minecraft.network.NettyCompressionEncoder;
import net.minecraft.network.NettyPacketDecoder;
import net.minecraft.network.NettyPacketEncoder;
import net.minecraft.network.NettyVarint21FrameDecoder;
import net.minecraft.network.NettyVarint21FrameEncoder;
import net.minecraft.network.NetworkManager;
import net.minecraft.network.Packet;
import net.minecraft.network.PacketBuffer;
import net.minecraft.network.play.server.SPacketCustomPayload;
import net.minecraft.network.play.server.SPacketUpdateTileEntity;
import net.minecraft.util.math.BlockPos;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public class LargePacketHooksTest {

    private static SPacketUpdateTileEntity update(int bytes) {
        NBTTagCompound tag = new NBTTagCompound();
        tag.setByteArray("data", new byte[bytes]);
        return new SPacketUpdateTileEntity(BlockPos.ORIGIN, 1, tag);
    }

    /**
     * @return the first part of a packet whose other parts never arrive
     */
    private static ByteBuf firstPart() {
        List<ByteBuf> frames = send(update(5 << 20));
        frames.subList(1, frames.size()).forEach(ByteBuf::release);
        return frames.getFirst();
    }

    private static ByteBuf part(int packetBytes) {
        return Unpooled.wrappedBuffer(new BytesWriter()
                        .varUnsignedInt(0x18)
                        .text("cleanroom:part")
                        .varUnsignedInt(packetBytes)
                        .int8(0)
                        .toArray());
    }

    private static List<ByteBuf> send(Packet<?> packet) {
        return send(packet, true);
    }

    private static List<ByteBuf> send(Packet<?> packet, boolean negotiated) {
        EmbeddedChannel channel = play(new EmbeddedChannel(new NettyPacketEncoder(EnumPacketDirection.CLIENTBOUND)),
                negotiated);
        channel.writeOutbound(packet);
        List<ByteBuf> frames = new ArrayList<>();
        for (ByteBuf frame; (frame = channel.readOutbound()) != null;) {
            if (frame.isReadable()) {
                frames.add(frame);
            }
        }
        return frames;
    }

    private static List<Object> receive(List<? extends ByteBuf> frames) {
        EmbeddedChannel channel = play(new EmbeddedChannel(new NettyPacketDecoder(EnumPacketDirection.CLIENTBOUND)));
        frames.forEach(channel::writeInbound);
        channel.checkException();
        List<Object> packets = new ArrayList<>();
        for (Object packet; (packet = channel.readInbound()) != null;) {
            packets.add(packet);
        }
        return packets;
    }

    private static EmbeddedChannel play(EmbeddedChannel channel) {
        return play(channel, true);
    }

    private static EmbeddedChannel play(EmbeddedChannel channel, boolean negotiated) {
        NetworkManager manager = new ForwardingNetworkManager();
        channel.pipeline().addLast("packet_handler", manager);
        channel.attr(NetworkManager.PROTOCOL_ATTRIBUTE_KEY).set(EnumConnectionState.PLAY);
        if (negotiated) {
            ImagineBreaker breaker = Index.get();
            breaker.set(manager, breaker.declaredField(NetworkManager.class, "channel"), channel);
            CleanroomHandshake.local(Map.of()).join(manager, Map.of());
        }
        return channel;
    }

    @Test
    void largePacketCrossesFramedAndCompressed() {
        NBTTagCompound tag = new NBTTagCompound();
        byte[] data = new byte[5 << 20];
        new Random(2).nextBytes(data);
        tag.setByteArray("data", data);

        EmbeddedChannel server = play(new EmbeddedChannel(new NettyVarint21FrameEncoder(),
                new NettyCompressionEncoder(256), new NettyPacketEncoder(EnumPacketDirection.CLIENTBOUND)));
        EmbeddedChannel client = play(new EmbeddedChannel(new NettyVarint21FrameDecoder(),
                new NettyCompressionDecoder(256), new NettyPacketDecoder(EnumPacketDirection.CLIENTBOUND)));
        server.writeOutbound(new SPacketUpdateTileEntity(BlockPos.ORIGIN, 1, tag));
        for (ByteBuf bytes; (bytes = server.readOutbound()) != null;) {
            client.writeInbound(bytes);
        }
        client.checkException();

        List<Object> received = new ArrayList<>();
        for (Object packet; (packet = client.readInbound()) != null;) {
            received.add(packet);
        }
        assertThat(received)
                .singleElement()
                .isInstanceOfSatisfying(SPacketUpdateTileEntity.class,
                        packet -> assertThat(packet.getNbtCompound()).isEqualTo(tag));
    }

    @Test
    void closeMidJoinReleasesParts() {
        ByteBuf first = firstPart();

        EmbeddedChannel channel = play(new EmbeddedChannel(new NettyPacketDecoder(EnumPacketDirection.CLIENTBOUND)));
        channel.writeInbound(first);
        assertThat(first.refCnt()).isPositive();

        channel.close();
        assertThat(first.refCnt()).isZero();
    }

    @Test
    void serverboundPartsAreNeverJoined() throws IOException {
        ByteBuf part = part(3 << 20);
        EmbeddedChannel channel = play(new EmbeddedChannel(), true);

        assertThat(LargePacketHooks.join(channel.pipeline().firstContext(), EnumPacketDirection.SERVERBOUND,
                part)).isSameAs(part);
        part.release();
    }

    @Test
    void largePacketDoesNotSplitBeforeCleanroomNegotiates() {
        assertThat(send(update(3 << 20), false)).hasSize(1);
    }

    @Test
    void onlyJoinedPacketsGetTheLargeNbtBudget() throws IOException {
        assertThat(LargePacketHooks.nbtBudget()).isEqualTo(2_097_152L);
        LargePacketHooks.read(true,
                () -> assertThat(LargePacketHooks.nbtBudget()).isEqualTo(LargePacketHooks.MAX_PACKET_BYTES));
        LargePacketHooks.read(false, () -> assertThat(LargePacketHooks.nbtBudget()).isEqualTo(2_097_152L));
    }

    @Test
    void aStalledJoinReleasesItsPartsAndFails() {
        ByteBuf first = firstPart();

        EmbeddedChannel channel = play(new EmbeddedChannel(new NettyPacketDecoder(EnumPacketDirection.CLIENTBOUND)));
        channel.writeInbound(first);
        assertThat(first.refCnt()).isPositive();

        channel.advanceTimeBy(31, TimeUnit.SECONDS);
        channel.runScheduledPendingTasks();
        assertThat(first.refCnt()).isZero();
        assertThat(channel.isOpen()).isFalse();
    }

    @Test
    void refusesPartDeclaringTooMuch() {
        ByteBuf part = part(Integer.MAX_VALUE);
        EmbeddedChannel channel = play(new EmbeddedChannel(), true);
        assertThatThrownBy(() -> LargePacketHooks.join(channel.pipeline().firstContext(),
                EnumPacketDirection.CLIENTBOUND, part)).hasMessageContaining("Split packet declares");
    }

    @Test
    void otherPayloadsPassThrough() {
        PacketBuffer data = new PacketBuffer(Unpooled.buffer());
        data.writeByte(7);
        List<Object> received = receive(send(new SPacketCustomPayload("mod:channel", data)));
        assertThat(received).singleElement().isInstanceOf(SPacketCustomPayload.class);
    }

    private static final class ForwardingNetworkManager extends NetworkManager {

        ForwardingNetworkManager() {
            super(EnumPacketDirection.CLIENTBOUND);
        }

        @Override
        protected void channelRead0(ChannelHandlerContext ctx, Packet<?> packet) {
            ctx.fireChannelRead(packet);
        }

    }

}
