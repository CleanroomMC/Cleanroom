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

import com.cleanroommc.cleanroom.cache.Cache;
import com.cleanroommc.cleanroom.common.network.CleanroomHandshake;
import com.cleanroommc.cleanroom.strata.StrataSystem;
import com.cleanroommc.cleanroom.strata.Vein;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.set.objs.ObjOrderedSet;

import com.github.luben.zstd.Zstd;
import io.netty.util.AttributeKey;
import org.jspecify.annotations.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.network.NetworkManager;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.text.TextComponentString;
import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;
import net.minecraftforge.fml.relauncher.Side;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Applies synced Strata categories and patches on the client, keeping disk cache copies in sync across rejoins.
 */
public final class StrataSyncClient {

    private static final ExecutorService DISK = Executors.newSingleThreadExecutor(Thread.ofPlatform()
                    .daemon()
                    .name("cleanroom-strata-sync-cache-", 0)
                    .factory());
    private static final Duration KEEP = Duration.ofDays(Long.getLong("cleanroom.strata.sync.cacheDays", 14));
    private static final AtomicBoolean EVICTED = new AtomicBoolean();
    private static final long MAX_PENDING_BYTES = 128 << 20;
    private static final int MAX_PENDING_BATCHES = 32;
    private static final AtomicLong PENDING_BYTES = new AtomicLong();
    private static final AtomicInteger PENDING_BATCHES = new AtomicInteger();
    private static final Obj2ObjMap<Path, byte[]> WRITES = Obj2ObjMap.concurrent();
    private static final AttributeKey<Map<String, byte[]>> ADVERTISED = AttributeKey.valueOf("cleanroom:strata_digests");
    private static final Obj2ObjMap<String, byte[]> applied = Obj2ObjMap.create();
    private static final Obj2ObjMap<String, byte[]> appliedDigests = Obj2ObjMap.create();

    private static @Nullable NetworkManager connection;

    private StrataSyncClient() { }

    public static CleanroomHandshake handshake(NetworkManager manager, int maxBytes) {
        Map<String, CleanroomHandshake.Reads> reads = Obj2ObjMap.<String, CleanroomHandshake.Reads>linked().asMap();
        StrataSystem.registry().synced().forEach((key, vein) -> {
            SyncSchema<?> schema = vein.schema();
            reads.put(key, new CleanroomHandshake.Reads(schema.oldest(), schema.version()));
        });
        CleanroomHandshake handshake = CleanroomHandshake.local(reads, digests(manager), maxBytes);
        if (!manager.isLocalChannel() && KEEP.isPositive() && EVICTED.compareAndSet(false, true)) {
            Cache servers = servers();
            DISK.execute(() -> servers.evict(KEEP));
        }
        manager.channel().attr(ADVERTISED).set(handshake.digests());
        return handshake;
    }

    static void direct(MinecraftServer server, NetworkManager manager, Map<Vein<?, ?>, Object> baked) {
        Minecraft client = Minecraft.getMinecraft();
        client.addScheduledTask(() -> {
            if (client.getIntegratedServer() == server && bind(manager)) {
                try {
                    applyDirect(baked);
                } catch (Throwable t) {
                    refuse(manager, "Strata failed to install the server's data", t);
                }
            }
        });
    }

    static void applyDirect(Map<Vein<?, ?>, Object> baked) {
        baked.forEach(StrataSyncClient::apply);
        StrataSystem.veinsReloaded(Side.CLIENT, baked.keySet());
    }

    static void receive(SyncMessage message, MessageContext context) {
        NetworkManager manager = context.getClientHandler().getNetworkManager();
        Map<String, byte[]> advertised = manager.channel().attr(ADVERTISED).get();
        long charge = 0;
        for (SyncMessage.Part part : message.parts()) {
            charge += part.raw() + part.compressed().length;
        }
        if (!reserve(charge)) {
            refuse(manager,
                    "The server sent Strata syncs faster than this client applies them, over " + MAX_PENDING_BATCHES
                            + " batches or " + MAX_PENDING_BYTES + " bytes",
                    null);
            return;
        }
        long reserved = charge;
        boolean scheduled = false;
        try {
            Obj2ObjMap<String, Received> parts = Obj2ObjMap.create();
            for (SyncMessage.Part part : message.parts()) {
                String key = part.key();
                if (!StrataSystem.registry().synced().containsKey(key)) {
                    CleanroomLog.strata().warn("[{}] Received a sync for a category this client doesn't sync", key);
                    continue;
                }
                CleanroomLog.strata()
                        .debug("[{}] Received {} sync, {} bytes compressed, {} bytes", key, part.kind(),
                                part.compressed().length, part.raw());
                try {
                    byte[] inflated = part.kind() == SyncMessage.Kind.FULL || part.kind() == SyncMessage.Kind.PATCH
                            ? inflate(part)
                            : null;
                    parts.put(key, new Received(part.kind(), inflated, part.baseDigest()));
                } catch (Exception e) {
                    refuse(manager, "Strata category '" + key + "' arrived unreadable", e);
                    return;
                }
            }
            Minecraft.getMinecraft().addScheduledTask(() -> {
                try {
                    if (FMLCommonHandler.instance().getClientToServerNetworkManager() == manager && bind(manager)) {
                        apply(parts.asMap(), cache(manager), advertised == null ? Map.of() : advertised, manager);
                    }
                } finally {
                    unreserve(reserved);
                }
            });
            scheduled = true;
        } finally {
            if (!scheduled) {
                unreserve(reserved);
            }
        }
    }

    static byte[] inflate(SyncMessage.Part part) throws IOException {
        long size = Zstd.getFrameContentSize(part.compressed());
        if (size != part.raw()) {
            throw new IOException("Its body inflates to " + size + " bytes, not the " + part.raw() + " it declared");
        }
        return Zstd.decompress(part.compressed(), part.raw());
    }

    static void apply(Map<String, Received> parts, Cache server, Map<String, byte[]> advertised,
            NetworkManager manager) {
        ObjOrderedSet<Vein<?, ?>> updated = ObjOrderedSet.identity();
        for (Map.Entry<String, Vein<?, ?>> category : StrataSystem.registry().synced().entrySet()) {
            String key = category.getKey();
            Vein<?, ?> vein = category.getValue();
            List<Vein<?, ?>> dependencies = StrataSystem.registry().dependencies(vein);
            Received part = parts.get(key);
            if (part != null && part.kind() == SyncMessage.Kind.EMPTY) {
                applied.remove(key);
                appliedDigests.remove(key);
                vein.reset(Side.CLIENT);
                updated.add(vein);
                continue;
            }
            if (part == null && (!applied.containsKey(key) || dependencies.stream().noneMatch(updated::contains))) {
                continue;
            }
            byte[] body;
            try {
                if (part == null) {
                    body = applied.get(key);
                } else if (part.kind() == SyncMessage.Kind.CACHED) {
                    body = cached(server, key, advertised.get(key));
                } else if (part.kind() == SyncMessage.Kind.FULL) {
                    body = part.body();
                } else {
                    byte[] base = applied.get(key);
                    byte[] baseDigest = appliedDigests.get(key);
                    if (base == null || baseDigest == null || !Arrays.equals(baseDigest, part.baseDigest())) {
                        throw new IOException("Base state digest mismatch for '" + key + "' patch");
                    }
                    body = BinaryPatch.apply(base, part.body(), SyncMessage.MAX_RAW);
                }
                apply(vein, vein.schema().decode(body));
            } catch (Throwable t) {
                refuse(manager, "Strata category '" + key + "' failed to apply the server's data", t);
                return;
            }
            updated.add(vein);
            applied.put(key, body);
            if (part != null) {
                appliedDigests.put(key, CleanroomHandshake.digest(body));
                if (part.kind() == SyncMessage.Kind.FULL || part.kind() == SyncMessage.Kind.PATCH) {
                    store(server, key, body);
                }
            }
        }
        StrataSystem.veinsReloaded(Side.CLIENT, updated.asSet());
    }

    @SuppressWarnings("unchecked")
    private static <R> void apply(Vein<?, R> vein, Object baked) {
        vein.apply(Side.CLIENT, (R) baked);
    }

    static String entry(String key) {
        return key + ".bin";
    }

    private static void refuse(NetworkManager manager, String reason, @Nullable Throwable cause) {
        CleanroomLog.strata().error(reason, cause);
        manager.closeChannel(new TextComponentString(cause == null ? reason : reason + ", see the log"));
    }

    private static boolean bind(NetworkManager manager) {
        if (!manager.isChannelOpen()) {
            return false;
        }
        if (manager != connection) {
            clear();
            connection = manager;
            manager.channel()
                    .closeFuture()
                    .addListener(_ -> DISK.execute(() -> Minecraft.getMinecraft().addScheduledTask(() -> {
                        if (connection == manager) {
                            clear();
                        }
                    })));
        }
        return manager.isChannelOpen();
    }

    private static void clear() {
        connection = null;
        applied.clear();
        appliedDigests.clear();
        StrataSystem.registry().synced().values().forEach(vein -> vein.reset(Side.CLIENT));
    }

    private static boolean reserve(long bytes) {
        long total = PENDING_BYTES.addAndGet(bytes);
        int batches = PENDING_BATCHES.incrementAndGet();
        if (total <= MAX_PENDING_BYTES && batches <= MAX_PENDING_BATCHES) {
            return true;
        }
        unreserve(bytes);
        return false;
    }

    private static void unreserve(long bytes) {
        PENDING_BYTES.addAndGet(-bytes);
        PENDING_BATCHES.decrementAndGet();
    }

    private static Map<String, byte[]> digests(NetworkManager manager) {
        if (manager.isLocalChannel()) {
            return Map.of();
        }
        Cache server = cache(manager);
        Map<String, byte[]> digests = Obj2ObjMap.<String, byte[]>linked().asMap();
        for (String key : StrataSystem.registry().synced().keySet()) {
            try {
                String sha256 = server.sha256(entry(key));
                if (sha256 != null) {
                    digests.put(key, HexFormat.of().parseHex(sha256));
                }
            } catch (IOException e) {
                CleanroomLog.strata().warn("[{}] Can't read its sync cache: {}", key, e.toString());
            } catch (IllegalArgumentException e) {
                CleanroomLog.strata().error("[{}] Can't name its sync cache entry: {}", key, e.toString());
            }
        }
        return digests;
    }

    private static byte[] cached(Cache server, String key, byte @Nullable [] advertised) throws IOException {
        Path file = server.existing(entry(key));
        if (file == null) {
            throw new NoSuchFileException("The sync cache holds no " + key + " in " + server.root());
        }
        if (Files.size(file) > SyncMessage.MAX_RAW) {
            throw new IOException("The sync cache's " + key + " is over " + SyncMessage.MAX_RAW + " bytes");
        }
        byte[] body = Files.readAllBytes(file);
        if (!Arrays.equals(CleanroomHandshake.digest(body), advertised)) {
            throw new IOException("The sync cache's " + key + " changed since the handshake advertised it");
        }
        return body;
    }

    private static void store(Cache server, String key, byte[] body) {
        Path file = server.root().resolve(entry(key));
        if (WRITES.put(file, body) != null) {
            return;
        }
        DISK.execute(() -> {
            try {
                server.fromBytes(WRITES.remove(file)).put(entry(key));
            } catch (IOException e) {
                CleanroomLog.strata().warn("[{}] Can't write its sync cache: {}", key, e.toString());
            }
        });
    }

    private static Cache servers() {
        return Cache.instance(Minecraft.getMinecraft().gameDir.toPath()).namespace("strata").namespace("sync");
    }

    private static Cache cache(NetworkManager manager) {
        return servers().namespace(name(manager.getRemoteAddress()));
    }

    private static String name(SocketAddress address) {
        String name = address instanceof InetSocketAddress inet
                ? inet.getHostString() + '_' + inet.getPort()
                : address.toString();
        return name.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    record Received(SyncMessage.Kind kind, byte @Nullable [] body, byte @Nullable [] baseDigest) { }

}
