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

import com.cleanroommc.cleanroom.util.BytesReader;
import com.cleanroommc.cleanroom.util.BytesWriter;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.CompositeByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.util.AttributeKey;
import io.netty.util.concurrent.Future;
import io.netty.util.concurrent.ImmediateEventExecutor;
import org.jspecify.annotations.Nullable;

import net.minecraft.nbt.NBTSizeTracker;
import net.minecraft.network.EnumConnectionState;
import net.minecraft.network.EnumPacketDirection;
import net.minecraft.network.NetworkManager;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

/**
 * Sends play packets too large for one frame as several custom payload parts, and joins them on receipt.
 * <p>
 * A frame carries at most 2 MiB, after compression and after decompression. Parts are custom payloads under
 * vanilla's payload limits, so proxies forward them unchanged. Each part holds the whole packet's length followed by
 * its slice. Parts only go to a peer that negotiated Cleanroom's protocol.
 * <p>
 * Only clientbound packets split. Serverbound packets keep vanilla's 2 MiB frame limit, so a client cannot make the
 * server buffer a large joined packet. A joined clientbound packet may be at most 64 MiB. That limit is fixed by
 * {@link CleanroomHandshake#PROTOCOL_VERSION}, so both sides always use the same one.
 * <p>
 * A packet whose next part takes longer than {@link #PART_TIMEOUT_SECONDS} to arrive fails the connection, so a stalled
 * sender can't keep a partly joined packet alive while other packets hold the connection open.
 */
public final class LargePacketHooks {

    public static final int MAX_PACKET_BYTES = 64 << 20;

    private static final int VANILLA_NBT_BUDGET = 2_097_152;
    // Vanilla's read timeout
    private static final int PART_TIMEOUT_SECONDS = 30;
    private static final String CHANNEL = "cleanroom:part";
    private static final String ATTRIBUTE = "cleanroom:joining";
    // 64 KiB under the frame limit, deflate can grow incompressible data
    private static final int SPLIT_ABOVE = (2 << 20) - (64 << 10);
    // Protocol 340 id of SPacketCustomPayload
    private static final int CLIENTBOUND_ID = 0x18;
    private static final int PART_BYTES = 1048576 - 5;
    private static final int MAX_PARTS = (MAX_PACKET_BYTES + PART_BYTES - 1) / PART_BYTES;
    private static final AttributeKey<Joining> JOINING = AttributeKey.valueOf(ATTRIBUTE);
    private static final byte[] CLIENTBOUND_PREFIX = new BytesWriter()
            .varUnsignedInt(CLIENTBOUND_ID)
            .text(CHANNEL)
            .toArray();
    // Whether the packet decoding on this thread was joined from parts
    private static final ThreadLocal<Boolean> JOINED = new ThreadLocal<>();

    private LargePacketHooks() { }

    /**
     * Called at the end of {@code NettyPacketEncoder.encode}.
     * <p>
     * Writes {@code encoded} as parts and clears it when it is too large for one frame.
     */
    public static void split(ChannelHandlerContext ctx, EnumPacketDirection direction, ByteBuf encoded)
            throws IOException {
        int length = encoded.readableBytes();
        if (direction != EnumPacketDirection.CLIENTBOUND
                || length <= SPLIT_ABOVE
                || ctx.channel().attr(NetworkManager.PROTOCOL_ATTRIBUTE_KEY).get() != EnumConnectionState.PLAY
                || !negotiated(ctx)) {
            return;
        }
        if (length > MAX_PACKET_BYTES) {
            throw new IOException("Packet of " + length + " bytes is over the " + MAX_PACKET_BYTES + " byte limit");
        }
        BytesWriter header = new BytesWriter(CLIENTBOUND_PREFIX.length + 5)
                .raw(CLIENTBOUND_PREFIX)
                .varUnsignedInt(length);
        for (int offset = 0; offset < length; offset += PART_BYTES) {
            int slice = Math.min(PART_BYTES, length - offset);
            ByteBuf part = ctx.alloc().buffer(header.size() + slice);
            part.writeBytes(header.view());
            part.writeBytes(encoded, encoded.readerIndex() + offset, slice);
            ctx.write(part);
        }
        encoded.clear();
    }

    /**
     * Called at the start of {@code NettyPacketDecoder.decode}.
     *
     * @return {@code frame} when it is not a part, the joined packet when it is the last part, or {@code null}
     */
    public static @Nullable ByteBuf join(ChannelHandlerContext ctx, EnumPacketDirection direction, ByteBuf frame)
            throws IOException {
        if (direction != EnumPacketDirection.CLIENTBOUND
                || ctx.channel().attr(NetworkManager.PROTOCOL_ATTRIBUTE_KEY).get() != EnumConnectionState.PLAY
                || !negotiated(ctx)) {
            return frame;
        }
        int readable = frame.readableBytes();
        if (readable < CLIENTBOUND_PREFIX.length) {
            return frame;
        }
        int readerIndex = frame.readerIndex();
        for (int i = 0; i < CLIENTBOUND_PREFIX.length; i++) {
            if (frame.getByte(readerIndex + i) != CLIENTBOUND_PREFIX[i]) {
                return frame;
            }
        }
        int headLen = Math.min(readable - CLIENTBOUND_PREFIX.length, 5);
        byte[] lengthBytes = new byte[headLen];
        frame.getBytes(readerIndex + CLIENTBOUND_PREFIX.length, lengthBytes);
        BytesReader in = new BytesReader(lengthBytes);
        int length = in.varUnsignedInt();
        frame.skipBytes(CLIENTBOUND_PREFIX.length + in.position());
        Joining joining = ctx.channel().attr(JOINING).get();
        if (joining == null) {
            if (length <= SPLIT_ABOVE || length > MAX_PACKET_BYTES) {
                throw new IOException("Split packet declares " + length + " bytes, outside " + SPLIT_ABOVE + " to "
                                + MAX_PACKET_BYTES);
            }
            joining = new Joining(length);
            ctx.channel().attr(JOINING).set(joining);
            ctx.channel().closeFuture().addListener(joining);
            joining.expire(ctx);
        } else if (joining.length != length) {
            throw fail(ctx, "Split packet part declares " + length + " bytes, the packet has " + joining.length);
        }
        int slice = frame.readableBytes();
        int remaining = joining.length - joining.received;
        if (slice == 0 || slice > remaining || slice != Math.min(PART_BYTES, remaining)) {
            throw fail(ctx, "Split packet part of " + slice + " bytes does not fit the packet");
        }
        joining.bytes.addComponent(true, frame.readRetainedSlice(slice));
        joining.received += slice;
        if (joining.received < joining.length) {
            joining.expire(ctx);
            return null;
        }
        ctx.channel().attr(JOINING).set(null);
        ctx.channel().closeFuture().removeListener(joining);
        joining.expiry.cancel(false);
        return joining.bytes;
    }

    /**
     * Releases a joined packet after it decodes. Ordinary frames belong to the caller.
     */
    public static void release(ByteBuf frame, ByteBuf decoded) {
        if (decoded != frame) {
            decoded.release();
        }
    }

    /**
     * The NBT budget for the packet currently decoding. A packet joined from parts may fill its whole size. Every other
     * read, ordinary clientbound packets included, keeps vanilla's budget.
     */
    public static long nbtBudget() {
        return JOINED.get() == Boolean.TRUE ? MAX_PACKET_BYTES : VANILLA_NBT_BUDGET;
    }

    /**
     * The NBT size tracker for the packet currently decoding. Keeps a tracker replaced with
     * {@link NBTSizeTracker#INFINITE} by another mod, and raises the limit while reading a packet joined from parts.
     */
    public static NBTSizeTracker nbtTracker(NBTSizeTracker tracker) {
        return tracker != NBTSizeTracker.INFINITE && JOINED.get() == Boolean.TRUE
                ? new NBTSizeTracker(MAX_PACKET_BYTES)
                : tracker;
    }

    /**
     * Marks one packet decode for {@link #nbtBudget}.
     *
     * @param joined whether the packet was joined from parts, as {@link #join} returned something other than its frame
     */
    public static void read(boolean joined, PacketRead read) throws IOException {
        Boolean previous = JOINED.get();
        JOINED.set(joined);
        try {
            read.read();
        } finally {
            if (previous == null) {
                JOINED.remove();
            } else {
                JOINED.set(previous);
            }
        }
    }

    private static IOException fail(ChannelHandlerContext ctx, String message) {
        Joining joining = ctx.channel().attr(JOINING).get();
        if (joining != null) {
            ctx.channel().attr(JOINING).set(null);
            ctx.channel().closeFuture().removeListener(joining);
            joining.expiry.cancel(false);
            joining.bytes.release();
        }
        return new IOException(message);
    }

    private static boolean negotiated(ChannelHandlerContext ctx) {
        return ctx.pipeline().get("packet_handler") instanceof NetworkManager manager
                && CleanroomHandshake.negotiated(manager);
    }

    @FunctionalInterface
    public interface PacketRead {

        void read() throws IOException;

    }

    /**
     * Releases its parts when the connection closes or the next part is late.
     */
    private static final class Joining implements ChannelFutureListener {

        private final int length;
        private final CompositeByteBuf bytes = Unpooled.compositeBuffer(MAX_PARTS);

        private int received;
        private Future<?> expiry = ImmediateEventExecutor.INSTANCE.newSucceededFuture(null);

        private Joining(int length) {
            this.length = length;
        }

        @Override
        public void operationComplete(ChannelFuture future) {
            if (future.channel().attr(JOINING).compareAndSet(this, null)) {
                expiry.cancel(false);
                bytes.release();
            }
        }

        /**
         * Restarts the wait for the next part, on the channel's event loop.
         */
        void expire(ChannelHandlerContext ctx) {
            expiry.cancel(false);
            expiry = ctx.channel().eventLoop().schedule(() -> {
                        if (ctx.channel().attr(JOINING).compareAndSet(this, null)) {
                            ctx.channel().closeFuture().removeListener(this);
                            bytes.release();
                            ctx.pipeline()
                                    .fireExceptionCaught(new IOException("Split packet stalled at " + received + " of "
                                                    + length + " bytes for " + PART_TIMEOUT_SECONDS + " seconds"));
                        }
                    },
                    PART_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        }

    }

}
