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

import com.cleanroommc.cleanroom.util.BytesWriter;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import net.minecraftforge.fml.relauncher.Side;

import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.argumentSet;

public class CleanroomHandshakeTest {

    private static ByteBuf buffer(BytesWriter out) {
        return Unpooled.wrappedBuffer(out.toArray());
    }

    private static Stream<Arguments> peers() {
        CleanroomHandshake local = CleanroomHandshake.local(Map.of());
        return Stream.of(argumentSet("a client without Cleanroom", CleanroomHandshake.ABSENT, Side.CLIENT,
                        CleanroomHandshake.CLEANROOM_REQUIRED),
                argumentSet("a server without Cleanroom", CleanroomHandshake.ABSENT, Side.SERVER,
                        CleanroomHandshake.CLEANROOM_SERVER_REQUIRED),
                argumentSet("a client on the same protocol", local, Side.CLIENT, null), argumentSet(
                        "a server on the same protocol", local, Side.SERVER, null));
    }

    @ParameterizedTest
    @MethodSource("peers")
    void onlyAPeerOnTheSameProtocolIsAccepted(CleanroomHandshake peer, Side side, @Nullable String rejection) {
        assertThat(peer.protocolRejection(side)).isEqualTo(rejection);
    }

    @Test
    void digestsRoundTripInAFixedForm() {
        byte[] digest = new byte[32];
        digest[0] = 7;
        ByteBuf buf = Unpooled.buffer();
        CleanroomHandshake.local(Map.of("data/a", digest)).write(buf);
        assertThat(ByteBufUtil.hexDump(buf)).isEqualTo("0900000106646174612f6107" + "00".repeat(31));
        CleanroomHandshake read = CleanroomHandshake.read(buf);
        assertThat(read.protocol()).isEqualTo(CleanroomHandshake.PROTOCOL_VERSION);
        assertThat(read.readsComplete()).isFalse();
        assertThat(read.digests())
                .containsOnlyKeys("data/a")
                .hasEntrySatisfying("data/a", value -> assertThat(value).isEqualTo(digest));
        assertThat(buf.isReadable()).isFalse();
    }

    @Test
    void anotherProtocolReachesTheRejectionWhateverFollows() {
        int other = CleanroomHandshake.PROTOCOL_VERSION + 1;
        CleanroomHandshake bare = CleanroomHandshake.read(buffer(new BytesWriter().varUnsignedInt(other)));
        assertThat(bare.digests()).isEmpty();
        assertThat(bare.protocolRejection(Side.CLIENT)).contains("the client uses " + other);
        CleanroomHandshake unreadable = CleanroomHandshake.read(buffer(new BytesWriter()
                        .varUnsignedInt(other)
                        .varUnsignedInt(Integer.MAX_VALUE)));
        assertThat(unreadable.digests()).isEmpty();
        assertThat(unreadable.protocolRejection(Side.SERVER)).contains("the server uses " + other);
    }

    @Test
    void inflatedDigestCountIsRefused() {
        assertThatThrownBy(() -> CleanroomHandshake.read(buffer(new BytesWriter()
                        .varUnsignedInt(CleanroomHandshake.PROTOCOL_VERSION)
                        .int8(0)
                        .varUnsignedInt(5)))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CleanroomHandshake.read(buffer(new BytesWriter()
                        .varUnsignedInt(CleanroomHandshake.PROTOCOL_VERSION)
                        .int8(0)
                        .varUnsignedInt(0)
                        .varUnsignedInt(1)
                        .text("k".repeat(CleanroomHandshake.MAX_KEY + 1))
                        .raw(new byte[32])))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CleanroomHandshake.read(buffer(new BytesWriter()
                        .varUnsignedInt(CleanroomHandshake.PROTOCOL_VERSION)
                        .int8(2)
                        .varUnsignedInt(0)
                        .varUnsignedInt(0)))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void readsRoundTripAheadOfDigests() {
        Map<String, CleanroomHandshake.Reads> reads = Map.of("data/a", new CleanroomHandshake.Reads(1, 3));
        // The protocol, flags, both counts and the one range
        CleanroomHandshake local = CleanroomHandshake.local(reads, Map.of("data/a", new byte[32]), 13);
        assertThat(local.readsComplete()).isTrue();
        assertThat(local.digests()).isEmpty();
        ByteBuf buf = Unpooled.buffer();
        local.write(buf);
        CleanroomHandshake read = CleanroomHandshake.read(buf);
        assertThat(read.readsComplete()).isTrue();
        assertThat(read.reads()).isEqualTo(reads);
        assertThat(read.reads().get("data/a").contains(3)).isTrue();
        assertThat(read.reads().get("data/a").contains(4)).isFalse();

        CleanroomHandshake cut = CleanroomHandshake.local(reads, Map.of(), 12);
        assertThat(cut.readsComplete()).isFalse();
        assertThat(cut.reads()).isEmpty();
    }

}
