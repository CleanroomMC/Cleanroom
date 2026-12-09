/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata.sync;

import com.cleanroommc.cleanroom.common.network.CleanroomHandshake;
import com.cleanroommc.cleanroom.util.BytesReader;
import com.cleanroommc.cleanroom.util.BytesWriter;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.jspecify.annotations.Nullable;

import net.minecraft.network.NetworkManager;
import net.minecraft.network.PacketBuffer;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.IMessageHandler;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Every category a login or a reload sends, applied by the client in one task.
 */
public final class SyncMessage implements IMessage {

    static final int DIGEST_LENGTH = 32;
    static final int MAX_RAW = 64 << 20;
    static final int MAX_COMPRESSED = 8 << 20;
    private static final int MAX_BYTES = MAX_COMPRESSED + (64 << 10);
    private static final byte[] EMPTY_BYTES = new byte[0];

    private List<Part> parts = List.of();
    private volatile @Nullable Frame frame;

    public SyncMessage() { }

    SyncMessage(List<Part> parts) {
        this.parts = List.copyOf(parts);
    }

    public static void checkClientFrame(NetworkManager manager, int bytes) throws IOException {
        if (!CleanroomHandshake.negotiated(manager)) {
            throw new IOException("The server sent a Strata sync without agreeing to Cleanroom's network protocol");
        }
        if (bytes > MAX_BYTES + 1) {
            throw new IOException("The server's Strata sync is over " + MAX_BYTES + " bytes");
        }
    }

    @Override
    public void toBytes(ByteBuf buf) {
        BytesWriter header = new BytesWriter().varUnsignedInt(parts.size());
        for (Part part : parts) {
            header.text(part.key()).constant(part.kind());
            if (part.kind() == Kind.FULL) {
                header.varUnsignedInt(part.raw()).varUnsignedInt(part.compressed().length);
                buf.writeBytes(header.view()).writeBytes(part.compressed());
                header.reset();
            } else if (part.kind() == Kind.PATCH) {
                byte[] base = part.baseDigest();
                if (base == null || base.length != DIGEST_LENGTH) {
                    throw new IllegalStateException("Patch part for '" + part.key() + "' missing base digest");
                }
                header.raw(base, 0, DIGEST_LENGTH).varUnsignedInt(part.raw()).varUnsignedInt(part.compressed().length);
                buf.writeBytes(header.view()).writeBytes(part.compressed());
                header.reset();
            }
        }
        if (header.size() != 0) {
            buf.writeBytes(header.view());
        }
    }

    public PacketBuffer payload(byte discriminator) {
        Frame current = frame;
        if (current == null || current.data.get(0) != discriminator) {
            synchronized (this) {
                current = frame;
                if (current == null || current.data.get(0) != discriminator) {
                    int capacity = 6;
                    for (Part part : parts) {
                        capacity += part.wire();
                    }
                    ByteBuf buffer = Unpooled.wrappedBuffer(new byte[capacity]).clear();
                    try {
                        toBytes(buffer.writeByte(discriminator));
                        current = new Frame(buffer.nioBuffer().asReadOnlyBuffer(), new ArrayList<>());
                        frame = current;
                    } finally {
                        buffer.release();
                    }
                }
            }
        }
        return new Payload(current);
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        if (buf.readableBytes() > MAX_BYTES) {
            throw new IllegalArgumentException("Strata sync is " + buf.readableBytes() + " bytes, over " + MAX_BYTES);
        }
        int length = buf.readableBytes();
        BytesReader in;
        if (buf.hasArray() && buf.arrayOffset() + buf.readerIndex() == 0) {
            in = new BytesReader(buf.array(), 0, length);
            buf.skipBytes(length);
        } else {
            byte[] bytes = new byte[length];
            buf.readBytes(bytes);
            in = new BytesReader(bytes);
        }
        int count = in.varUnsignedInt();
        if (count < 0 || count > in.remaining()) {
            throw new IllegalArgumentException("Strata sync declares " + count + " categories with " + in.remaining()
                            + " bytes left");
        }
        List<Part> read = new ArrayList<>(count);
        ObjSet<String> keys = ObjSet.create(count);
        long raws = 0;
        long compressed = 0;
        for (int i = 0; i < count; i++) {
            String key = in.text();
            if (key.length() > CleanroomHandshake.MAX_KEY) {
                throw new IllegalArgumentException("Strata sync declares a key over " + CleanroomHandshake.MAX_KEY
                                + " chars");
            }
            if (!keys.add(key)) {
                throw new IllegalArgumentException("Strata sync declares '" + key + "' twice");
            }
            Kind kind = in.constant(Kind.class);
            if (kind == Kind.CACHED || kind == Kind.EMPTY) {
                read.add(Part.marker(key, kind));
                continue;
            }
            byte[] baseDigest = null;
            if (kind == Kind.PATCH) {
                if (in.remaining() < DIGEST_LENGTH) {
                    throw new IllegalArgumentException("Strata sync patch for '" + key + "' truncated base digest");
                }
                baseDigest = new byte[DIGEST_LENGTH];
                in.read(baseDigest, 0, DIGEST_LENGTH);
            }
            int raw = in.varUnsignedInt();
            raws += raw;
            if (raw < 0 || raws > MAX_RAW) {
                throw new IllegalArgumentException("Strata sync declares " + raw + " uncompressed bytes for '" + key
                                + "', taking it over " + MAX_RAW);
            }
            byte[] body = in.bytes();
            compressed += body.length;
            if (compressed > MAX_COMPRESSED) {
                throw new IllegalArgumentException("Strata sync carries " + body.length + " compressed bytes for '"
                                + key + "', taking it over " + MAX_COMPRESSED);
            }
            read.add(new Part(key, kind, raw, body, baseDigest));
        }
        in.expectEnd();
        parts = read;
        frame = null;
    }

    List<Part> parts() {
        return parts;
    }

    enum Kind {

        FULL,
        CACHED,
        EMPTY,
        PATCH

    }

    private record Frame(ByteBuffer data, List<byte[]> fragments) { }

    public static final class Payload extends PacketBuffer {

        private final Frame frame;

        private Payload(Frame frame) {
            super(Unpooled.wrappedBuffer(frame.data.duplicate()));
            this.frame = frame;
        }

        public PacketBuffer fragment(int index, int offset, int length) {
            byte[] bytes;
            List<byte[]> fragments = frame.fragments;
            synchronized (fragments) {
                if (index == fragments.size()) {
                    bytes = new byte[length];
                    bytes[0] = (byte) index;
                    frame.data.get(offset, bytes, 1, length - 1);
                    fragments.add(bytes);
                } else {
                    bytes = fragments.get(index);
                }
            }
            return new PacketBuffer(Unpooled.wrappedBuffer(bytes).asReadOnly());
        }

    }

    record Part(String key, Kind kind, int raw, byte[] compressed, byte @Nullable [] baseDigest) {

        static Part marker(String key, Kind kind) {
            return new Part(key, kind, 0, EMPTY_BYTES, null);
        }

        static Part full(String key, int raw, byte[] compressed) {
            return new Part(key, Kind.FULL, raw, compressed, null);
        }

        static Part patch(String key, int raw, byte[] compressed, byte[] baseDigest) {
            return new Part(key, Kind.PATCH, raw, compressed, baseDigest);
        }

        int wire() {
            return compressed.length + (baseDigest == null ? 0 : DIGEST_LENGTH)
                    + key.getBytes(StandardCharsets.UTF_8).length + 16;
        }

    }

    public static final class Handler implements IMessageHandler<SyncMessage, IMessage> {

        @Override
        public IMessage onMessage(SyncMessage message, MessageContext context) {
            StrataSyncClient.receive(message, context);
            return null;
        }

    }

}
