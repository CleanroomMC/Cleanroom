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
import com.cleanroommc.cleanroom.strata.StrataPipeline;
import com.cleanroommc.cleanroom.strata.StrataSystem;
import com.cleanroommc.cleanroom.strata.VanillaRecipes;
import com.cleanroommc.cleanroom.strata.VanillaRecipes.Recipes;
import com.cleanroommc.cleanroom.strata.Vein;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.set.objs.ObjOrderedSet;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import com.github.luben.zstd.Zstd;
import org.jspecify.annotations.Nullable;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.network.NetworkManager;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.text.TextComponentString;
import net.minecraft.util.text.TextFormatting;
import net.minecraftforge.fml.common.network.NetworkRegistry;
import net.minecraftforge.fml.common.network.simpleimpl.SimpleNetworkWrapper;
import net.minecraftforge.fml.relauncher.Side;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;

/**
 * Sends one server's synced categories to remote clients using lazy Zstd-9 login snapshots and Zstd-3 incremental
 * reload patches made by {@link BinaryPatch}.
 * <p>
 * An integrated server encodes nothing until its first remote player logs in, who then waits for the snapshot.
 */
public final class StrataSync {

    public static final String CHANNEL = "cleanroom:strata";

    private static final int FULL_LEVEL = 9;
    private static final int PATCH_LEVEL = 3;
    private static final int WARN_BYTES = 2 << 20;
    private static final ExecutorService SENDER = Executors.newSingleThreadExecutor(Thread.ofPlatform()
                    .daemon()
                    .name("cleanroom-strata-sync-", 0)
                    .factory());

    private static SimpleNetworkWrapper channel;

    private final MinecraftServer server;
    private final Obj2ObjMap<NetworkManager, String> joined = Obj2ObjMap.weakIdentity();
    private final Obj2ObjMap<NetworkManager, Set<String>> reads = Obj2ObjMap.weakIdentity();
    private final AtomicReference<@Nullable Pending> pending = new AtomicReference<>();
    private final List<EntityPlayerMP> waiting = new ArrayList<>();

    private Map<String, Held> packed = Map.of();
    private Map<String, Held> held = Map.of();
    private Set<String> unpacked = Set.of();
    private Set<String> unsynced = Set.of();
    private boolean sending;
    private int uncommitted;
    private volatile boolean stopped;

    public StrataSync(MinecraftServer server) {
        this.server = server;
        this.sending = server.isDedicatedServer();
    }

    public static void init() {
        channel = NetworkRegistry.INSTANCE.newSimpleChannel(CHANNEL);
        channel.registerMessage(SyncMessage.Handler.class, SyncMessage.class, 0, Side.CLIENT);
    }

    /**
     * @param complete false when the client could not name everything it reads
     * @return why the client can't join, or null when it can
     */
    public static @Nullable String unreadable(Map<String, CleanroomHandshake.Reads> reads, boolean complete) {
        List<String> unreadable = new ArrayList<>();
        StrataSystem.registry().synced().forEach((key, vein) -> {
            CleanroomHandshake.Reads range = reads.get(key);
            int version = vein.schema().version();
            if (range == null) {
                if (complete && vein.required()) {
                    unreadable.add("'" + key + "' at " + version + ", the client does not read it");
                }
            } else if (!range.contains(version)) {
                unreadable.add("'" + key + "' at " + version + ", the client reads " + range.oldest() + " to "
                                + range.newest());
            }
        });
        return unreadable.isEmpty()
                ? null
                : "The server syncs Strata categories at schema versions this client can't read: " + String.join("; ",
                                unreadable)
                        + ". Use matching Cleanroom and mod versions.";
    }

    static Packed pack(Map<String, Held> previous, Set<String> previouslyBroken, Map<String, byte[]> serialized,
            Set<String> failed, Set<String> keys, UnaryOperator<byte[]> compressFull,
            UnaryOperator<byte[]> compressPatch) {
        Map<String, Held> next = Obj2ObjMap.<String, Held>create(previous.size()).asMap();
        next.putAll(previous);
        next.keySet().removeAll(failed);
        ObjOrderedSet<String> broken = ObjSet.linked();
        broken.asSet().addAll(previouslyBroken);
        broken.asSet().addAll(failed);
        Batch reload = new Batch();
        long loginRaw = 0;
        long loginCompressed = 0;
        long changedBound = 0;
        Obj2ObjMap<String, byte[]> digests = Obj2ObjMap.create();
        for (String key : keys) {
            loginCompressed += SyncMessage.Part.marker(key, SyncMessage.Kind.EMPTY).wire();
            byte[] body = serialized.get(key);
            Held existing = next.get(key);
            if (body == null) {
                if (existing != null) {
                    loginRaw += existing.raw;
                    loginCompressed += existing.compressed().length;
                }
                continue;
            }
            byte[] digest = CleanroomHandshake.digest(body);
            digests.put(key, digest);
            Held before = previous.get(key);
            if (before != null && Arrays.equals(before.digest, digest)) {
                loginRaw += before.raw;
                loginCompressed += before.compressed().length;
            } else {
                changedBound += Zstd.compressBound(body.length);
            }
        }

        // Defer full compression only when even the largest possible login fits
        boolean deferFull = loginCompressed + changedBound <= SyncMessage.MAX_COMPRESSED;
        for (String key : keys) {
            byte[] body = serialized.get(key);
            if (body == null) {
                continue;
            }
            byte[] digest = digests.get(key);
            Held before = previous.get(key);
            if (before != null && Arrays.equals(before.digest, digest)) {
                broken.remove(key);
                continue;
            }
            if (body.length > SyncMessage.MAX_RAW || loginRaw + body.length > SyncMessage.MAX_RAW) {
                CleanroomLog.strata()
                        .error("[{}] Can't sync it, because {} bytes would take login sync over {}", key, body.length,
                                SyncMessage.MAX_RAW);
                broken.add(key);
                next.remove(key);
                continue;
            }
            SyncMessage.Part part = null;
            if (before != null) {
                byte[] patch = BinaryPatch.diff(before.body(), body);
                if (patch.length < body.length / 2) {
                    part = SyncMessage.Part.patch(key, patch.length, compressPatch.apply(patch), before.digest);
                }
            }
            Held updated = new Held(body, digest, compressFull);
            if (part == null || !reload.fits(part)) {
                part = SyncMessage.Part.full(key, body.length, updated.compressed());
            }
            int addedCompressed = deferFull ? 0 : updated.compressed().length;
            if (loginCompressed + addedCompressed > SyncMessage.MAX_COMPRESSED || !reload.fits(part)) {
                CleanroomLog.strata()
                        .error("[{}] Login or reload sync would exceed {} bytes", key, SyncMessage.MAX_COMPRESSED);
                broken.add(key);
                next.remove(key);
                continue;
            }
            loginRaw += body.length;
            loginCompressed += addedCompressed;
            next.put(key, updated);
            broken.remove(key);
            reload.add(part);
        }
        return new Packed(next, Set.copyOf(broken.asSet()), new SyncMessage(reload.parts));
    }

    private static void serialize(Vein<?, ?> vein, Object value, Map<String, byte[]> serialized, Set<String> failed) {
        try {
            serialized.put(vein.key(), vein.schema().encode(value));
        } catch (Throwable t) {
            CleanroomLog.strata().error("[{}] Failed to serialize for sync", vein.key(), t);
            failed.add(vein.key());
        }
    }

    private static String unsyncedReason(Set<String> keys) {
        return "The server can't sync Strata categories " + keys
                + " since its last reload. Rejoin once a reload fixes them";
    }

    private static Set<String> readable(Set<String> keys, @Nullable Set<String> reads) {
        if (reads == null) {
            return keys;
        }
        ObjOrderedSet<String> out = ObjSet.linked();
        out.asSet().addAll(keys);
        out.asSet().retainAll(reads);
        return out.asSet();
    }

    private static SyncMessage messageFor(SyncMessage full, @Nullable Set<String> reads,
            Map<Set<String>, SyncMessage> cache) {
        if (reads == null || full.parts().stream().allMatch(part -> reads.contains(part.key()))) {
            return full;
        }
        return cache.computeIfAbsent(reads,
                keys -> new SyncMessage(full.parts().stream().filter(part -> keys.contains(part.key())).toList()));
    }

    private static String kibibytes(long bytes) {
        return Math.ceilDiv(bytes, 1024) + " KiB";
    }

    private static Map<Vein<?, ?>, Object> baked() {
        Map<Vein<?, ?>, Object> baked = Obj2ObjMap.<Vein<?, ?>, Object>linked().asMap();
        for (Vein<?, ?> vein : StrataSystem.registry().synced().values()) {
            Object value = vein.applied();
            if (value != null) {
                baked.put(vein, value);
            }
        }
        return baked;
    }

    public void applied(StrataPipeline.Generation generation) {
        Map<Vein<?, ?>, Object> baked = baked();
        baked.keySet().removeIf(vein -> !generation.applied(vein));
        if (baked.isEmpty()) {
            return;
        }
        server.getPlayerList()
                .getPlayers()
                .stream()
                .map(player -> player.connection.netManager)
                .filter(NetworkManager::isLocalChannel)
                .findAny()
                .ifPresent(manager -> StrataSyncClient.direct(server, manager, baked));
        if (sending) {
            queue(baked);
        }
    }

    public void stop() {
        stopped = true;
        pending.set(null);
    }

    public void login(EntityPlayerMP player) {
        if (player.connection == null || player.connection.netManager == null) {
            return;
        }
        NetworkManager manager = player.connection.netManager;
        if (manager.isLocalChannel()) {
            StrataSyncClient.direct(server, manager, baked());
            return;
        }
        if (!sending) {
            sending = true;
            queue(baked());
        }
        if (uncommitted > 0) {
            waiting.add(player);
            return;
        }
        CleanroomHandshake handshake = CleanroomHandshake.take(manager);
        Set<String> peer = handshake.readsComplete() ? Set.copyOf(handshake.reads().keySet()) : null;
        Set<String> peerUnsynced = readable(unsynced, peer);
        if (!peerUnsynced.isEmpty()) {
            player.connection.disconnect(new TextComponentString(unsyncedReason(peerUnsynced)));
            return;
        }
        Map<String, byte[]> digests = handshake.digests();
        Batch batch = new Batch();
        int cached = 0;
        int sent = 0;
        long bytes = 0;
        for (String key : readable(StrataSystem.registry().synced().keySet(), peer)) {
            Held state = held.get(key);
            if (state == null) {
                batch.add(SyncMessage.Part.marker(key, SyncMessage.Kind.EMPTY));
            } else if (Arrays.equals(digests.get(key), state.digest)) {
                batch.add(SyncMessage.Part.marker(key, SyncMessage.Kind.CACHED));
                cached++;
            } else {
                SyncMessage.Part part = state.part(key);
                if (!batch.fits(part)) {
                    player.connection.disconnect(
                            new TextComponentString("The server's Strata login sync exceeds the message limit for '"
                                            + key + "'"));
                    return;
                }
                batch.add(part);
                sent++;
                bytes += part.compressed().length;
            }
        }
        if (!batch.parts.isEmpty()) {
            channel.sendTo(new SyncMessage(batch.parts), player);
        }
        if (peer != null) {
            reads.put(manager, peer);
        }
        joined.put(manager,
                "joined with " + cached + " cached, " + sent + " sent (" + kibibytes(bytes) + "), "
                        + (batch.parts.size() - cached - sent) + " empty");
    }

    /**
     * What {@code /strata sync status} prints.
     */
    public List<String> status() {
        List<String> lines = new ArrayList<>();
        lines.add("Strata syncs " + StrataSystem.registry().synced().size() + " categories, "
                        + kibibytes(held.values().stream().mapToLong(state -> state.compressed().length).sum())
                        + " for a client with nothing cached");
        if (!sending) {
            lines.add("  Nothing is encoded until a remote player joins");
        }
        if (uncommitted > 0) {
            lines.add(TextFormatting.YELLOW + "  " + uncommitted + " reload(s) not sent yet");
        }
        if (!unsynced.isEmpty()) {
            lines.add(TextFormatting.RED + "  Unsynced, so remote clients can't join: " + String.join(", ",
                                    new TreeSet<>(unsynced)));
        }
        for (EntityPlayerMP player : server.getPlayerList().getPlayers()) {
            NetworkManager manager = player.connection.netManager;
            String state = manager.isLocalChannel()
                    ? "shares the integrated server's objects"
                    : waiting.contains(player)
                            ? TextFormatting.YELLOW + "waits for a reload to be sent"
                            : joined.getOrDefault(manager, TextFormatting.YELLOW + "has no login snapshot yet");
            lines.add("  " + player.getName() + " " + state);
        }
        return lines;
    }

    private void queue(Map<Vein<?, ?>, Object> baked) {
        if (baked.isEmpty()) {
            return;
        }
        Map<String, byte[]> serialized = Obj2ObjMap.<String, byte[]>create().asMap();
        ObjOrderedSet<String> failed = ObjSet.linked();
        baked.forEach((vein, value) -> {
            if (vein != VanillaRecipes.RECIPES) {
                serialize(vein, value, serialized, failed.asSet());
            }
        });
        uncommitted++;
        Pending reload = new Pending(serialized, failed.asSet(), (Recipes) baked.get(VanillaRecipes.RECIPES), 1);
        if (pending.getAndAccumulate(reload, (merged, next) -> merged == null ? next : merged.then(next)) == null) {
            SENDER.execute(this::publish);
        }
    }

    private void publish() {
        Pending reload = pending.getAndSet(null);
        if (reload == null || stopped) {
            return;
        }
        Map<String, byte[]> serialized = Obj2ObjMap.<String, byte[]>create(reload.serialized().size()).asMap();
        serialized.putAll(reload.serialized());
        ObjOrderedSet<String> failed = ObjSet.linked();
        failed.asSet().addAll(reload.failed());
        Set<String> keys = StrataSystem.registry().synced().keySet();
        Packed snapshot;
        try {
            if (reload.recipes() != null) {
                serialize(VanillaRecipes.RECIPES, reload.recipes(), serialized, failed.asSet());
            }
            snapshot = pack(packed, unpacked, serialized, failed.asSet(), keys, bytes -> Zstd.compress(bytes,
                            FULL_LEVEL),
                    bytes -> Zstd.compress(bytes, PATCH_LEVEL));
        } catch (Throwable t) {
            CleanroomLog.strata().error("Failed to pack the Strata sync of {}", serialized.keySet(), t);
            ObjOrderedSet<String> broken = ObjSet.linked();
            broken.asSet().addAll(unpacked);
            broken.asSet().addAll(serialized.keySet());
            broken.addAll(failed);
            Map<String, Held> states = Obj2ObjMap.<String, Held>create(packed.size()).asMap();
            states.putAll(packed);
            states.keySet().removeAll(broken.asSet());
            snapshot = new Packed(states, Set.copyOf(broken.asSet()), new SyncMessage(List.of()));
        }
        packed = snapshot.states();
        unpacked = snapshot.broken();
        Packed sent = snapshot;
        server.addScheduledTask(() -> commit(sent, reload.reloads()));
        for (Held state : sent.states().values()) {
            if (stopped) {
                return;
            }
            state.pack();
        }
    }

    private void commit(Packed snapshot, int reloads) {
        if (stopped) {
            return;
        }
        uncommitted -= reloads;
        held = snapshot.states();
        ObjOrderedSet<String> addedBroken = ObjSet.linked();
        addedBroken.asSet().addAll(snapshot.broken());
        addedBroken.asSet().removeAll(unsynced);
        unsynced = snapshot.broken();
        if (!snapshot.message().parts().isEmpty() || !addedBroken.isEmpty()) {
            Map<Set<String>, SyncMessage> filtered = Obj2ObjMap.<Set<String>, SyncMessage>create().asMap();
            for (EntityPlayerMP player : List.copyOf(server.getPlayerList().getPlayers())) {
                NetworkManager manager = player.connection.netManager;
                if (manager.isLocalChannel() || waiting.contains(player)) {
                    continue;
                }
                Set<String> peer = reads.get(manager);
                if (!addedBroken.isEmpty() && !readable(addedBroken.asSet(), peer).isEmpty()) {
                    player.connection.disconnect(new TextComponentString(unsyncedReason(readable(unsynced, peer))));
                    continue;
                }
                if (snapshot.message().parts().isEmpty()) {
                    continue;
                }
                SyncMessage message = messageFor(snapshot.message(), peer, filtered);
                if (!message.parts().isEmpty()) {
                    channel.sendTo(message, player);
                }
            }
        }
        if (uncommitted == 0 && !waiting.isEmpty()) {
            List<EntityPlayerMP> ready = List.copyOf(waiting);
            waiting.clear();
            for (EntityPlayerMP player : ready) {
                if (player.connection.netManager.isChannelOpen()) {
                    login(player);
                }
            }
        }
    }

    /**
     * What the last reload left of a category. {@link #pack} keeps the compressed bytes alone.
     */
    static final class Held {

        final int raw;
        final byte[] digest;
        private final UnaryOperator<byte[]> compressor;

        private byte @Nullable [] body;
        private byte @Nullable [] compressed;

        Held(byte[] body, byte[] digest, UnaryOperator<byte[]> compressor) {
            this.raw = body.length;
            this.body = body;
            this.digest = digest;
            this.compressor = compressor;
        }

        synchronized byte[] body() {
            return body != null ? body : Zstd.decompress(compressed, raw);
        }

        synchronized byte[] compressed() {
            if (compressed == null) {
                compressed = compressor.apply(body);
            }
            return compressed;
        }

        synchronized void pack() {
            compressed();
            body = null;
        }

        SyncMessage.Part part(String key) {
            return SyncMessage.Part.full(key, raw, compressed());
        }

    }

    record Packed(Map<String, Held> states, Set<String> broken, SyncMessage message) { }

    record Pending(Map<String, byte[]> serialized, Set<String> failed, @Nullable Recipes recipes, int reloads) {

        Pending then(Pending later) {
            Map<String, byte[]> serialized = Obj2ObjMap.<String, byte[]>create(this.serialized.size()).asMap();
            serialized.putAll(this.serialized);
            ObjOrderedSet<String> failed = ObjSet.linked();
            failed.asSet().addAll(this.failed);
            failed.asSet().removeAll(later.serialized.keySet());
            serialized.keySet().removeAll(later.failed);
            serialized.putAll(later.serialized);
            failed.asSet().addAll(later.failed);
            Recipes recipes = this.recipes;
            if (later.recipes != null) {
                recipes = later.recipes;
                failed.remove(VanillaRecipes.RECIPES.key());
            }
            return new Pending(serialized, failed.asSet(), recipes, reloads + later.reloads);
        }

    }

    private static final class Batch {

        private final List<SyncMessage.Part> parts = new ArrayList<>();

        private long raw;
        private long compressed;

        boolean fits(SyncMessage.Part part) {
            return raw + part.raw() <= SyncMessage.MAX_RAW && compressed + part.wire() <= SyncMessage.MAX_COMPRESSED;
        }

        void count(SyncMessage.Part part) {
            raw += part.raw();
            compressed += part.wire();
        }

        void add(SyncMessage.Part part) {
            if (part.compressed().length > WARN_BYTES) {
                CleanroomLog.strata()
                        .warn("[{}] Its sync is {} compressed bytes", part.key(), part.compressed().length);
            }
            count(part);
            parts.add(part);
        }

    }

}
