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
import com.cleanroommc.cleanroom.marshal.Marshal;
import com.cleanroommc.cleanroom.marshal.Marshals;
import com.cleanroommc.cleanroom.strata.merge.Accumulated;
import com.cleanroommc.cleanroom.strata.merge.Merged;
import com.cleanroommc.cleanroom.strata.merge.Overrides;
import com.cleanroommc.cleanroom.strata.source.Stratum;
import com.cleanroommc.cleanroom.util.BytesWriter;
import com.cleanroommc.cleanroom.util.Namespaced;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

import net.minecraft.network.play.server.SPacketCustomPayload;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.common.network.internal.FMLProxyPacket;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.entry;

/**
 * The bytes a synced category and its message take, and how a schema reads older ones.
 */
class SyncTest {

    private static final ResourceLocation A = new ResourceLocation("test", "a");
    private static final ResourceLocation B = new ResourceLocation("test", "b");
    private static final Stratum SOURCE = Stratum.code("test", false);
    private static final String MESSAGE = "0206646174612f61000a0301020306646174612f6201";
    private static final SyncSchema<Obj2ObjOrderedMap<Namespaced, String>> KEYED = SyncSchema.version(1, Marshals.TEXT)
            .keyed(map -> map, map -> map);

    private static Obj2ObjOrderedMap<Namespaced, String> map(Namespaced... ids) {
        Obj2ObjOrderedMap<Namespaced, String> map = Obj2ObjMap.linked();
        for (Namespaced id : ids) {
            map.put(id, id.path());
        }
        return map;
    }

    private static SyncMessage.Part full(String key, int raw, byte... compressed) {
        return SyncMessage.Part.full(key, raw, compressed);
    }

    private static byte[] bytes(SyncMessage message) {
        ByteBuf buffer = Unpooled.buffer();
        message.toBytes(buffer);
        return ByteBufUtil.getBytes(buffer);
    }

    private static SyncMessage read(byte[] bytes) {
        SyncMessage message = new SyncMessage();
        message.fromBytes(Unpooled.wrappedBuffer(bytes));
        return message;
    }

    private static byte[] trailed(byte[] bytes) {
        return Arrays.copyOf(bytes, bytes.length + 1);
    }

    @Test
    void olderBodiesUpgradeThroughEveryVersion() {
        var one = SyncSchema.version(1, Marshals.TEXT);
        SyncSchema<List<String>> three = one.then(2, Marshals.TEXT, text -> text + "2")
                .then(3, Marshal.of(new Marshal.Type<List<String>>() { }), text -> List.of(text, "3"))
                .whole();
        assertThat(three.decode(one.whole().encode("a"))).containsExactly("a2", "3");
        assertThat(List.of(three.oldest(), three.version())).containsExactly(1, 3);

        var keyed = one.then(2, Marshals.TEXT, text -> text + "2");
        assertThat(keyed.<Obj2ObjOrderedMap<Namespaced, String>>keyed(map -> map, map -> map)
                        .decode(KEYED.encode(map(A)))
                        .asMap()).containsExactly(entry(A, "a2"));

        for (SyncSchema<String> other : List.of(SyncSchema.version(2, Marshals.TEXT).whole(), SyncSchema.version(4,
                        Marshals.TEXT)
                        .whole())) {
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> other.decode(three.encode(List.of())))
                    .withMessageContaining("schema version 3");
        }
        assertThatIllegalArgumentException().isThrownBy(() -> one.then(3, Marshals.TEXT, text -> text));
    }

    @Test
    void trailingBytesAreRefused() {
        SyncSchema<String> whole = SyncSchema.version(1, Marshals.TEXT).whole();
        for (Runnable read : List.<Runnable>of(() -> whole.decode(trailed(whole.encode("a"))),
                () -> KEYED.decode(trailed(KEYED.encode(map(A)))),
                () -> read(trailed(HexFormat.of().parseHex(MESSAGE))),
                // An entry longer than its value
                () -> KEYED.decode(HexFormat.of().parseHex("02010104746573740001610303016100")))) {
            assertThatIllegalArgumentException().isThrownBy(read::run).withMessageContaining("left over");
        }
    }

    @Test
    void mergedResultsArriveWithASyncedSource() {
        SyncSchema<Overrides<String>> overrides = SyncSchema.overrides(1, Marshals.TEXT);
        var values = new LinkedHashMap<Namespaced, Merged<String>>();
        values.put(B, new Merged<>("b", SOURCE, List.of(SOURCE)));
        values.put(A, new Merged<>("a", SOURCE, List.of()));
        Overrides<String> received = overrides.decode(overrides.encode(new Overrides<>(values)));
        assertThat(received.byId().keySet()).containsExactly(B, A);
        assertThat(received.get(B)).isEqualTo(new Merged<>("b", Stratum.SYNCED, List.of()));

        SyncSchema<Overrides<Accumulated<String>>> accumulation = SyncSchema.accumulation(1, Marshals.TEXT);
        var value = new Accumulated<>(List.of("b", "c"), List.of("removed"));
        assertThat(accumulation.decode(accumulation.encode(new Overrides<>(Map.of(A, new Merged<>(value, SOURCE,
                                List.of())))))
                        .get(A)).isEqualTo(new Merged<>(value, Stratum.SYNCED, List.of()));
    }

    @Test
    void messagesReadFromTheMiddleOfAnyBuffer() {
        byte[] bytes = HexFormat.of().parseHex(MESSAGE);
        for (ByteBuf source : List.of(Unpooled.buffer(), Unpooled.directBuffer())) {
            source.writeInt(0).writeBytes(bytes).writeInt(0);
            ByteBuf slice = source.slice(2, 2 + bytes.length).skipBytes(2);
            SyncMessage decoded = new SyncMessage();
            decoded.fromBytes(slice);
            assertThat(slice.isReadable()).isFalse();
            source.setZero(0, source.writerIndex());
            source.release();
            assertThat(bytes(decoded)).isEqualTo(bytes);
        }
    }

    @Test
    void messagesThatDeclareTooMuchAreRefusedBeforeTheyAllocate() {
        List<BytesWriter> messages = List.of(new BytesWriter().varUnsignedInt(Integer.MAX_VALUE),
                new BytesWriter()
                        .varUnsignedInt(2)
                        .text("a")
                        .constant(SyncMessage.Kind.EMPTY)
                        .text("a")
                        .constant(SyncMessage.Kind.EMPTY),
                new BytesWriter()
                        .varUnsignedInt(1)
                        .text("k".repeat(CleanroomHandshake.MAX_KEY + 1))
                        .constant(SyncMessage.Kind.EMPTY),
                new BytesWriter()
                        .varUnsignedInt(1)
                        .text("a")
                        .constant(SyncMessage.Kind.FULL)
                        .varUnsignedInt(SyncMessage.MAX_RAW + 1)
                        .bytes(new byte[1]),
                new BytesWriter()
                        .varUnsignedInt(1)
                        .text("a")
                        .constant(SyncMessage.Kind.FULL)
                        .varUnsignedInt(1)
                        .varUnsignedInt(Integer.MAX_VALUE));
        for (BytesWriter message : messages) {
            assertThatThrownBy(() -> read(message.toArray())).isInstanceOfAny(IllegalArgumentException.class,
                    IndexOutOfBoundsException.class);
        }
        byte[] half = new byte[SyncMessage.MAX_COMPRESSED / 2 + 1];
        assertThatIllegalArgumentException().isThrownBy(() -> read(bytes(new SyncMessage(List.of(full("a", 1, half),
                full("b", 1, half))))));
    }

    /**
     * One broadcast splits on each connection's own event loop, from buffers with their own cursors.
     */
    @Test
    void everyRecipientReassemblesTheSameFrame() throws Exception {
        byte[] body = new byte[2 << 20];
        new Random(42).nextBytes(body);
        SyncMessage message = new SyncMessage(List.of(full("data/a", body.length, body)));
        byte[] expected = bytes(message);
        try (ExecutorService workers = Executors.newFixedThreadPool(4)) {
            List<Future<byte[]>> sends = new ArrayList<>();
            for (int i = 0; i < 16; i++) {
                var payload = message.payload((byte) 0);
                sends.add(workers.submit(() -> {
                    var parts = new FMLProxyPacket(payload, StrataSync.CHANNEL).toS3FPackets();
                    ByteBuf joined = Unpooled.buffer();
                    for (int index = 1; index < parts.size(); index++) {
                        ByteBuf data = ((SPacketCustomPayload) parts.get(index)).getBufferData();
                        assertThat(data.readUnsignedByte()).isEqualTo((short) (index - 1));
                        joined.writeBytes(data);
                    }
                    // The discriminator
                    return ByteBufUtil.getBytes(joined.skipBytes(1));
                }));
            }
            for (Future<byte[]> send : sends) {
                assertThat(send.get()).isEqualTo(expected);
            }
        }
    }

}
