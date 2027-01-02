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
import com.cleanroommc.cleanroom.marshal.Marshals;
import com.cleanroommc.cleanroom.strata.Decoder;
import com.cleanroommc.cleanroom.strata.StrataPipeline;
import com.cleanroommc.cleanroom.strata.StrataRegistry;
import com.cleanroommc.cleanroom.strata.StrataSystem;
import com.cleanroommc.cleanroom.strata.VanillaRecipes;
import com.cleanroommc.cleanroom.strata.VanillaRecipes.Recipes;
import com.cleanroommc.cleanroom.strata.Vein;
import zone.rong.imaginebreaker.Index;
import zone.rong.imaginebreaker.api.ImagineBreaker;

import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.AttributeKey;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.network.NetHandlerPlayServer;
import net.minecraft.network.NetworkManager;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.management.PlayerList;
import net.minecraft.util.text.ITextComponent;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.SimpleNetworkWrapper;
import net.minecraftforge.fml.relauncher.Side;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * What a server sends, to whom and when.
 */
class SyncServerTest {

    private static final ImagineBreaker ACCESS = Index.get();
    private static final SyncSchema<String> SCHEMA = SyncSchema.version(1, Marshals.TEXT).whole();

    private final List<EntityPlayerMP> online = new ArrayList<>();
    private final SimpleNetworkWrapper channel = mock(SimpleNetworkWrapper.class);
    private final MinecraftServer server = mock(MinecraftServer.class);
    private final Field registryField = ACCESS.declaredField(StrataSystem.class, "REGISTRY");
    private final Field channelField = ACCESS.declaredField(StrataSync.class, "channel");

    private Object previousRegistry;
    private Object previousChannel;
    private StrataSync sync;
    private String a;
    private String b;
    private String c;

    private static byte[] bytes(int length) {
        return new byte[length];
    }

    private static EntityPlayerMP player(boolean local, Map<String, byte[]> digests) {
        return player(local, CleanroomHandshake.local(digests));
    }

    @SuppressWarnings("unchecked")
    private static EntityPlayerMP player(boolean local, CleanroomHandshake handshake) {
        NetworkManager manager = mock(NetworkManager.class);
        EmbeddedChannel netty = new EmbeddedChannel();
        when(manager.channel()).thenReturn(netty);
        when(manager.isLocalChannel()).thenReturn(local);
        when(manager.isChannelOpen()).thenReturn(true);
        var received = (AttributeKey<CleanroomHandshake>) ACCESS.get(null, ACCESS.declaredField(
                        CleanroomHandshake.class, "RECEIVED"));
        netty.attr(received).set(handshake);
        NetHandlerPlayServer connection = mock(NetHandlerPlayServer.class);
        ACCESS.set(connection, ACCESS.declaredField(NetHandlerPlayServer.class, "netManager"), manager);
        EntityPlayerMP player = mock(EntityPlayerMP.class);
        player.connection = connection;
        return player;
    }

    private static Map<String, SyncMessage.Kind> kinds(SyncMessage message) {
        return message.parts().stream().collect(Collectors.toMap(SyncMessage.Part::key, SyncMessage.Part::kind));
    }

    @BeforeEach
    void start() {
        StrataRegistry registry = new StrataRegistry().open();
        List<Vein<?, ?>> veins = List.of("server_a", "server_b", "server_c")
                .stream()
                .<Vein<?, ?>>map(name -> Vein
                        .server(name, Decoder.json(_ -> ""))
                        .merge(_ -> "")
                        .empty("")
                        .sync(SCHEMA)
                        .build())
                .toList();
        registry.register("test", veins.toArray(Vein<?, ?>[]::new));
        registry.freeze();
        a = veins.get(0).key();
        b = veins.get(1).key();
        c = veins.get(2).key();
        ACCESS.ensureInitialized(StrataSystem.class);
        ACCESS.ensureInitialized(CleanroomHandshake.class);
        previousRegistry = ACCESS.get(null, registryField);
        previousChannel = ACCESS.get(null, channelField);
        ACCESS.set(null, registryField, registry);
        ACCESS.set(null, channelField, channel);
        when(server.isDedicatedServer()).thenReturn(true);
        PlayerList players = mock(PlayerList.class);
        when(server.getPlayerList()).thenReturn(players);
        when(players.getPlayers()).thenReturn(online);
        sync = new StrataSync(server);
    }

    @AfterEach
    void end() {
        ACCESS.set(null, registryField, previousRegistry);
        ACCESS.set(null, channelField, previousChannel);
    }

    @Test
    void onlyCategoriesWhoseBytesChangedAreSent() {
        StrataSync.Packed first = pack(null, Map.of(a, bytes(1), b, bytes(2)));
        assertThat(kinds(first.message())).containsOnlyKeys(a, b);
        StrataSync.Packed second = pack(first, Map.of(a, bytes(1), b, bytes(3)));
        assertThat(kinds(second.message())).containsOnlyKeys(b);
        assertThat(second.states().get(a)).isSameAs(first.states().get(a));
    }

    @Test
    void aCategoryThatCannotBeSentStaysBrokenUntilAReloadSendsIt() {
        StrataSync.Packed good = pack(null, Map.of(a, bytes(1), b, bytes(1)));
        StrataSync.Packed failed = pack(good, Map.of(), a);
        assertThat(failed.broken()).containsExactly(a);
        assertThat(failed.states()).containsOnlyKeys(b);
        assertThat(pack(failed, Map.of(b, bytes(2))).broken()).containsExactly(a);
        assertThat(pack(failed, Map.of(a, bytes(1))).broken()).isEmpty();
    }

    /**
     * A login downloads everything at once, so what the others hold counts too.
     */
    @Test
    void aLoginThatWouldNotFitOneMessageBreaksTheCategoryThatGrew() {
        int most = SyncMessage.MAX_COMPRESSED - 1024;
        StrataSync.Packed first = pack(null, Map.of(a, bytes(most), b, bytes(1)));
        assertThat(first.broken()).isEmpty();
        StrataSync.Packed grown = pack(first, Map.of(b, bytes(2048)));
        assertThat(grown.broken()).containsExactly(b);
        // Both change at once, and the total still fits
        assertThat(pack(first, Map.of(a, bytes(1), b, bytes(most))).broken()).isEmpty();
    }

    @Test
    void aSmallPatchMustStillFitAsAFullLogin() {
        int limit = SyncMessage.MAX_COMPRESSED;
        StrataSync.Packed first = pack(null, Map.of(a, bytes(limit - 128)));
        assertThat(pack(first, Map.of(a, bytes(limit + 1))).broken()).containsExactly(a);
        assertThat(pack(first, Map.of(a, bytes(limit))).broken()).containsExactly(a);
    }

    @Test
    void waitingReloadsMergeWithTheLaterOneWinning() {
        Recipes recipes = Recipes.EMPTY;
        String key = VanillaRecipes.RECIPES.key();
        var first = new StrataSync.Pending(Map.of(a, bytes(1), b, bytes(1)), Set.of(c, key), null, 1);
        var merged = first.then(new StrataSync.Pending(Map.of(c, bytes(3), a, bytes(2)), Set.of(b), recipes, 1));
        assertThat(merged.serialized()).containsOnlyKeys(a, c);
        assertThat(merged.serialized().get(a)).hasSize(2);
        assertThat(merged.failed()).containsExactly(b);
        assertThat(merged.recipes()).isSameAs(recipes);
        assertThat(merged.reloads()).isEqualTo(2);
        assertThat(merged.then(first).recipes()).isSameAs(recipes);
    }

    @Test
    void aLoginGetsWhatItsCacheLacksAndTheStatusSaysSo() {
        StrataSync.Packed packed = pack(null, Map.of(a, bytes(5), b, bytes(1)));
        commit(packed);
        EntityPlayerMP player = player(false, Map.of(a, packed.states().get(b).digest, b,
                        packed.states().get(b).digest));
        when(player.getName()).thenReturn("Ann");
        online.add(player);
        sync.login(player);
        assertThat(sent(player)).containsExactly(Map.of(a, SyncMessage.Kind.FULL, b, SyncMessage.Kind.CACHED, c,
                SyncMessage.Kind.EMPTY));
        assertThat(sync.status()).containsExactly("Strata syncs 3 categories, 1 KiB for a client with nothing cached",
                "  Ann joined with 1 cached, 1 sent (1 KiB), 1 empty");
    }

    @Test
    void aLoginDuringAReloadWaitsForItsCommit() {
        EntityPlayerMP remote = player(false, Map.of());
        EntityPlayerMP local = player(true, Map.of());
        EntityPlayerMP late = player(false, Map.of());
        online.addAll(List.of(remote, local, late));
        uncommitted(1);
        sync.login(late);
        assertThat(sent(late)).isEmpty();
        assertThat(sync.status()).satisfiesExactly(_ -> { },
                line -> assertThat(line).contains("1 reload(s) not sent yet"),
                line -> assertThat(line).contains("has no login snapshot yet"),
                line -> assertThat(line).contains("shares the integrated server's objects"),
                line -> assertThat(line).contains("waits for a reload to be sent"));

        commit(pack(null, Map.of(a, bytes(1))));
        assertThat(sent(remote)).containsExactly(Map.of(a, SyncMessage.Kind.FULL));
        assertThat(sent(local)).isEmpty();
        // The login snapshot lists every category, in place of the broadcast
        assertThat(sent(late)).containsExactly(Map.of(a, SyncMessage.Kind.FULL, b, SyncMessage.Kind.EMPTY, c,
                SyncMessage.Kind.EMPTY));
    }

    @Test
    void anIntegratedServerEncodesNothingUntilARemotePlayerJoins() throws Exception {
        BlockingQueue<Runnable> tasks = new LinkedBlockingQueue<>();
        when(server.isDedicatedServer()).thenReturn(false);
        when(server.addScheduledTask(any())).thenAnswer(call -> {
            tasks.add(call.getArgument(0));
            return null;
        });
        sync = new StrataSync(server);
        @SuppressWarnings("unchecked") Vein<?, String> vein = (Vein<?, String>) StrataSystem.registry().get(a);
        vein.apply(Side.SERVER, "value");
        sync.applied(new StrataPipeline.Generation(Set.of(vein.basin()), Set.of(vein), Set.of(), 1, 0));
        assertThat(sync.status()).hasSize(2).last().asString().contains("until a remote player joins");

        EntityPlayerMP guest = player(false, Map.of());
        sync.login(guest);
        assertThat(sent(guest)).isEmpty();
        tasks.poll(10, TimeUnit.SECONDS).run();
        assertThat(sent(guest)).containsExactly(Map.of(a, SyncMessage.Kind.FULL, b, SyncMessage.Kind.EMPTY, c,
                SyncMessage.Kind.EMPTY));
    }

    @Test
    void aBrokenCategoryDisconnectsRemotePlayersOnceAndRefusesLogins() {
        EntityPlayerMP remote = player(false, Map.of());
        EntityPlayerMP local = player(true, Map.of());
        online.addAll(List.of(remote, local));
        StrataSync.Packed broken = pack(null, Map.of(b, bytes(1)), a);
        commit(broken);
        verify(remote.connection).disconnect(any(ITextComponent.class));
        verify(local.connection, never()).disconnect(any(ITextComponent.class));
        assertThat(sync.status()).anyMatch(line -> line.endsWith("remote clients can't join: " + a));

        EntityPlayerMP joining = player(false, Map.of());
        sync.login(joining);
        verify(joining.connection).disconnect(any(ITextComponent.class));
        assertThat(sent(joining)).isEmpty();
        commit(pack(broken, Map.of(b, bytes(2))));
        verify(remote.connection, times(1)).disconnect(any(ITextComponent.class));
    }

    @Test
    void aClientThatCannotReadTheServersVersionIsNamedTheCategory() {
        assertThat(StrataSync.unreadable(Map.of(a, new CleanroomHandshake.Reads(1, 2), "data/other",
                        new CleanroomHandshake.Reads(5, 6)),
                false)).isNull();
        assertThat(StrataSync.unreadable(Map.of(a, new CleanroomHandshake.Reads(2, 3)), false)).contains("'" + a
                        + "' at 1, the client reads 2 to 3");
        assertThat(StrataSync.unreadable(Map.of(a, new CleanroomHandshake.Reads(1, 1)), true))
                .contains("'" + b + "' at 1, the client does not read it")
                .contains("'" + c + "' at 1, the client does not read it");
    }

    @Test
    void optionalMissingCategoriesAreSkippedWhileLoginAndCommitFilterByReads() {
        StrataRegistry registry = new StrataRegistry().open();
        Vein<String, String> required = Vein.server("req", Decoder.json(_ -> ""))
                .merge(_ -> "")
                .empty("")
                .sync(SCHEMA)
                .build();
        Vein<String, String> optional = Vein.server("opt", Decoder.json(_ -> ""))
                .merge(_ -> "")
                .empty("")
                .sync(SCHEMA)
                .optional()
                .build();
        registry.register("test", required, optional);
        registry.freeze();
        ACCESS.set(null, registryField, registry);
        String reqKey = required.key();
        String optKey = optional.key();
        assertThat(required.required()).isTrue();
        assertThat(optional.required()).isFalse();
        assertThat(StrataSync.unreadable(Map.of(reqKey, new CleanroomHandshake.Reads(1, 1)), true)).isNull();
        assertThat(StrataSync.unreadable(Map.of(optKey, new CleanroomHandshake.Reads(1, 1)), true)).contains("'"
                        + reqKey + "'");

        StrataSync.Packed first = StrataSync.pack(Map.of(), Set.of(), Map.of(reqKey, bytes(2)), Set.of(optKey),
                new LinkedHashSet<>(List.of(reqKey, optKey)), UnaryOperator.identity(), UnaryOperator.identity());
        commit(first);
        CleanroomHandshake readsOnlyReq = CleanroomHandshake.local(Map.of(reqKey, new CleanroomHandshake.Reads(1, 1)),
                Map.of(), Integer.MAX_VALUE);
        EntityPlayerMP selective = player(false, readsOnlyReq);
        online.add(selective);
        sync.login(selective);
        verify(selective.connection, never()).disconnect(any(ITextComponent.class));
        assertThat(sent(selective)).containsExactly(Map.of(reqKey, SyncMessage.Kind.FULL));

        StrataSync.Packed optReload = StrataSync.pack(first.states(), first.broken(), Map.of(optKey, bytes(3)),
                Set.of(), new LinkedHashSet<>(List.of(reqKey, optKey)), UnaryOperator.identity(),
                UnaryOperator.identity());
        commit(optReload);
        assertThat(sent(selective)).hasSize(1);
    }

    @Test
    void aFakePlayerWithoutAConnectionLogsInWithoutBytes() {
        EntityPlayerMP unconnected = mock(EntityPlayerMP.class);
        EntityPlayerMP unmanaged = mock(EntityPlayerMP.class);
        unmanaged.connection = mock(NetHandlerPlayServer.class);
        sync.login(unconnected);
        sync.login(unmanaged);
        verifyNoInteractions(channel);
    }

    private StrataSync.Packed pack(StrataSync.@Nullable Packed previous, Map<String, byte[]> serialized,
            String... failed) {
        return StrataSync.pack(previous == null ? Map.of() : previous.states(),
                previous == null ? Set.of() : previous.broken(), serialized, Set.of(failed),
                new LinkedHashSet<>(List.of(a, b, c)), UnaryOperator.identity(), UnaryOperator.identity());
    }

    private void uncommitted(int reloads) {
        ACCESS.set(sync, ACCESS.declaredField(StrataSync.class, "uncommitted"), reloads);
    }

    private void commit(StrataSync.Packed packed) {
        uncommitted(1);
        ACCESS.invoke(sync, ACCESS.declaredMethod(StrataSync.class, "commit", StrataSync.Packed.class, int.class),
                packed, 1);
    }

    private List<Map<String, SyncMessage.Kind>> sent(EntityPlayerMP player) {
        ArgumentCaptor<IMessage> messages = ArgumentCaptor.forClass(IMessage.class);
        verify(channel, atLeast(0)).sendTo(messages.capture(), eq(player));
        return messages.getAllValues().stream().map(message -> kinds((SyncMessage) message)).toList();
    }

}
