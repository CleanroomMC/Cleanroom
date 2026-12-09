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

import com.cleanroommc.cleanroom.strata.sync.StrataSync;
import com.cleanroommc.cleanroom.util.BytesReader;
import com.cleanroommc.cleanroom.util.BytesWriter;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.Digests;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;

import io.netty.buffer.ByteBuf;
import io.netty.util.AttributeKey;
import org.jspecify.annotations.Nullable;

import net.minecraft.network.NetworkManager;
import net.minecraftforge.fml.common.network.ByteBufUtils;
import net.minecraftforge.fml.common.network.internal.FMLNetworkHandler;
import net.minecraftforge.fml.relauncher.Side;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * What Cleanroom adds after a handshake {@code ModList}.
 * <p>
 * Both sides must run Cleanroom with the same protocol. Cleanroom's packet table differs from vanilla's, so a Cleanroom
 * client refuses servers without Cleanroom.
 *
 * @param protocol      the sender's {@link #PROTOCOL_VERSION}, 0 when it sent nothing
 * @param readsComplete whether {@code reads} holds every synced category the client registered
 * @param reads         the sync schema versions the client reads, by category
 * @param digests       the client's cached copies by category, 32 opaque bytes each
 */
public record CleanroomHandshake(int protocol,
        boolean readsComplete,
        Map<String, Reads> reads,
        Map<String, byte[]> digests) {

    /**
     * Raised whenever Cleanroom changes what goes over the wire, such as {@link LargePacketHooks}.
     * <p>
     * 0 means the peer does not run Cleanroom.
     */
    public static final int PROTOCOL_VERSION = 9;
    public static final int MAX_KEY = 512;
    /**
     * The member of the server status {@code modinfo} that carries the server's {@link #PROTOCOL_VERSION}.
     */
    public static final String STATUS_PROTOCOL = "cleanroomProtocol";
    public static final String CLEANROOM_REQUIRED = "This server requires Cleanroom on the client, with network "
            + "protocol " + PROTOCOL_VERSION + ". Contact your server admin for more details.";
    public static final String CLEANROOM_SERVER_REQUIRED = "This server does not run Cleanroom. Cleanroom only joins "
            + "servers running Cleanroom with network protocol " + PROTOCOL_VERSION + ".";
    public static final CleanroomHandshake ABSENT = new CleanroomHandshake(0, false, Map.of(), Map.of());

    private static final int FLAG_READS_COMPLETE = 1;
    private static final int DIGEST_BYTES = 32;
    // An empty key and two one-byte versions
    private static final int MIN_READS_BYTES = 3;
    private static final AttributeKey<CleanroomHandshake> RECEIVED = AttributeKey.valueOf("cleanroom:handshake");
    private static final AttributeKey<Boolean> NEGOTIATED = AttributeKey.valueOf("cleanroom:negotiated");

    public static CleanroomHandshake local(Map<String, byte[]> digests) {
        return new CleanroomHandshake(PROTOCOL_VERSION, false, Map.of(), digests);
    }

    /**
     * Sends the entries of {@code reads}, then the digests, that fit in {@code maxBytes}. When {@code reads} is cut
     * short, {@link #readsComplete()} is {@code false} so the server skips missing-category checks and sends every
     * synced category.
     */
    public static CleanroomHandshake local(Map<String, Reads> reads, Map<String, byte[]> digests, int maxBytes) {
        // The protocol, the flags byte, then each map's count, which takes one byte while the map is empty
        int remaining = maxBytes - ByteBufUtils.varIntByteCount(PROTOCOL_VERSION) - 1 - 2;
        Map<String, Reads> fittedReads = Obj2ObjMap.<String, Reads>create().asMap();
        for (Map.Entry<String, Reads> entry : reads.entrySet()) {
            int keyBytes = entry.getKey().getBytes(StandardCharsets.UTF_8).length;
            int size = ByteBufUtils.varIntByteCount(keyBytes) + keyBytes
                    + ByteBufUtils.varIntByteCount(entry.getValue().oldest())
                    + ByteBufUtils.varIntByteCount(entry.getValue().newest())
                    + ByteBufUtils.varIntByteCount(fittedReads.size() + 1)
                    - ByteBufUtils.varIntByteCount(fittedReads.size());
            if (remaining >= size) {
                remaining -= size;
                fittedReads.put(entry.getKey(), entry.getValue());
            }
        }
        if (fittedReads.size() < reads.size()) {
            CleanroomLog.main()
                    .warn("The mod list leaves room for {} of {} Strata schema ranges in the handshake",
                            fittedReads.size(), reads.size());
        }
        Map<String, byte[]> fitted = Obj2ObjMap.<String, byte[]>create().asMap();
        for (Map.Entry<String, byte[]> entry : digests.entrySet()) {
            int keyBytes = entry.getKey().getBytes(StandardCharsets.UTF_8).length;
            int size = ByteBufUtils.varIntByteCount(keyBytes) + keyBytes + DIGEST_BYTES
                    + ByteBufUtils.varIntByteCount(fitted.size() + 1) - ByteBufUtils.varIntByteCount(fitted.size());
            if (remaining >= size) {
                remaining -= size;
                fitted.put(entry.getKey(), entry.getValue());
            }
        }
        return new CleanroomHandshake(PROTOCOL_VERSION, fittedReads.size() == reads.size(), fittedReads, fitted);
    }

    /**
     * The SHA-256 a handshake carries for a category's cached body.
     */
    public static byte[] digest(byte[] encoded) {
        return Digests.sha256().digest(encoded);
    }

    public static CleanroomHandshake read(ByteBuf buffer) {
        if (!buffer.isReadable()) {
            return ABSENT;
        }
        byte[] bytes = new byte[buffer.readableBytes()];
        buffer.readBytes(bytes);
        BytesReader in = new BytesReader(bytes);
        int protocol = in.varUnsignedInt();
        // Another protocol may lay out the rest differently, and its peer must still reach the rejection
        if (protocol != PROTOCOL_VERSION) {
            return new CleanroomHandshake(protocol, false, Map.of(), Map.of());
        }
        int flags = in.unsignedInt8();
        if ((flags & ~FLAG_READS_COMPLETE) != 0) {
            throw new IllegalArgumentException("Cleanroom handshake declares unknown flags: " + flags);
        }
        boolean readsComplete = (flags & FLAG_READS_COMPLETE) != 0;
        int versions = in.varUnsignedInt();
        if (versions < 0 || versions > in.remaining() / MIN_READS_BYTES) {
            throw new IllegalArgumentException("Cleanroom handshake declares " + versions + " schema ranges with "
                            + in.remaining() + " bytes left");
        }
        Obj2ObjMap<String, Reads> reads = Obj2ObjMap.create(versions);
        for (int i = 0; i < versions; i++) {
            reads.put(key(in), new Reads(in.varUnsignedInt(), in.varUnsignedInt()));
        }
        int count = in.varUnsignedInt();
        if (count < 0 || count > in.remaining() / DIGEST_BYTES) {
            throw new IllegalArgumentException("Cleanroom handshake declares " + count + " digests with "
                            + in.remaining() + " bytes left");
        }
        Obj2ObjMap<String, byte[]> digests = Obj2ObjMap.create(count);
        for (int i = 0; i < count; i++) {
            digests.put(key(in), in.raw(DIGEST_BYTES));
        }
        return new CleanroomHandshake(protocol, readsComplete, reads.asMap(), digests.asMap());
    }

    /**
     * Removes the record {@link #accept} kept on the connection, for the server's login.
     */
    public static CleanroomHandshake take(NetworkManager manager) {
        return manager.channel().attr(RECEIVED).getAndSet(null);
    }

    /**
     * Whether both sides of this connection agreed to {@link #PROTOCOL_VERSION}.
     */
    public static boolean negotiated(NetworkManager manager) {
        return manager.channel() != null && Boolean.TRUE.equals(manager.channel().attr(NEGOTIATED).get());
    }

    private static String key(BytesReader in) {
        String key = in.text();
        if (key.length() > MAX_KEY) {
            throw new IllegalArgumentException("Cleanroom handshake declares a key over " + MAX_KEY + " chars");
        }
        return key;
    }

    public void write(ByteBuf buffer) {
        int flags = readsComplete ? FLAG_READS_COMPLETE : 0;
        buffer.writeBytes(new BytesWriter()
                        .varUnsignedInt(protocol)
                        .int8(flags)
                        .map(reads, BytesWriter::text, Reads::write)
                        .map(digests, BytesWriter::text, BytesWriter::raw)
                        .view());
    }

    /**
     * On the server, keeps this record on the connection for {@link #take}.
     *
     * @param modList the mods the client sent, by id
     * @return why the connection is refused, or {@code null} to accept it
     */
    public @Nullable String accept(NetworkManager manager, Map<String, String> modList) {
        String rejection = rejection(modList, Side.CLIENT);
        if (rejection == null) {
            rejection = StrataSync.unreadable(reads, readsComplete);
        }
        if (rejection == null) {
            manager.channel().attr(RECEIVED).set(this);
            manager.channel().attr(NEGOTIATED).set(true);
        }
        return rejection;
    }

    /**
     * On the client, records on the connection whether the server agreed to {@link #PROTOCOL_VERSION}.
     *
     * @param modList the mods the server sent, by id
     * @return why the connection is refused, or {@code null} to accept it
     */
    public @Nullable String join(NetworkManager manager, Map<String, String> modList) {
        String rejection = rejection(modList, Side.SERVER);
        manager.channel().attr(NEGOTIATED).set(rejection == null);
        return rejection;
    }

    /**
     * @param modList    the mods the peer sent, by id
     * @param remoteSide the peer's side
     * @return why the connection is refused, or {@code null} to accept it
     */
    public @Nullable String rejection(Map<String, String> modList, Side remoteSide) {
        String rejection = protocolRejection(remoteSide);
        if (rejection != null) {
            CleanroomLog.main().info("Rejecting connection {}: {}", remoteSide, rejection);
            return rejection;
        }
        return FMLNetworkHandler.checkModList(modList, remoteSide);
    }

    @Nullable
    String protocolRejection(Side remoteSide) {
        if (protocol == PROTOCOL_VERSION) {
            return null;
        }
        if (protocol == 0) {
            return remoteSide == Side.CLIENT ? CLEANROOM_REQUIRED : CLEANROOM_SERVER_REQUIRED;
        }
        String peer = remoteSide == Side.CLIENT ? "client" : "server";
        return "Cleanroom network protocol mismatch: this side uses " + PROTOCOL_VERSION + ", the " + peer + " uses "
                + protocol + ". Use a Cleanroom version with the same protocol.";
    }

    /**
     * The oldest and newest sync schema version a client reads for one category.
     */
    public record Reads(int oldest, int newest) {

        private static void write(BytesWriter out, Reads reads) {
            out.varUnsignedInt(reads.oldest).varUnsignedInt(reads.newest);
        }

        public boolean contains(int version) {
            return version >= oldest && version <= newest;
        }

    }

}
