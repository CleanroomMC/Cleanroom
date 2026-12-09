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
import com.cleanroommc.cleanroom.event.EventSubscription;
import com.cleanroommc.cleanroom.event.Events;
import com.cleanroommc.cleanroom.marshal.Marshals;
import com.cleanroommc.cleanroom.strata.Decoder;
import com.cleanroommc.cleanroom.strata.StrataRegistry;
import com.cleanroommc.cleanroom.strata.StrataSystem;
import com.cleanroommc.cleanroom.strata.Vein;
import com.cleanroommc.cleanroom.strata.event.VeinReloadedEvent;
import com.cleanroommc.cleanroom.util.BytesWriter;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import zone.rong.imaginebreaker.Index;
import zone.rong.imaginebreaker.api.ImagineBreaker;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import net.minecraft.network.NetworkManager;
import net.minecraft.util.text.ITextComponent;
import net.minecraftforge.fml.relauncher.Side;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIOException;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * What a client does with the parts a server sends.
 */
class SyncClientTest {

    private static final ImagineBreaker ACCESS = Index.get();
    private static final SyncSchema<String> SCHEMA = SyncSchema.version(1, Marshals.TEXT).whole();

    private final NetworkManager manager = mock(NetworkManager.class);
    private final List<String> order = new ArrayList<>();
    private final Vein<?, String> base = vein("base").build();
    private final Vein<?, String> dependent = vein("dependent").after(base).build();
    private final Vein<?, String> other = vein("other").build();
    private final Field registryField = ACCESS.declaredField(StrataSystem.class, "REGISTRY");

    @TempDir Path dir;

    private Object previous;

    private static void written() throws Exception {
        ((ExecutorService) ACCESS.get(null, ACCESS.declaredField(StrataSyncClient.class, "DISK")))
                .submit(() -> { })
                .get(10, TimeUnit.SECONDS);
    }

    private static StrataSyncClient.Received full(String value) {
        return new StrataSyncClient.Received(SyncMessage.Kind.FULL, SCHEMA.encode(value), null);
    }

    private static SyncMessage.Part part(int raw, byte[] compressed) {
        return SyncMessage.Part.full("test/a", raw, compressed);
    }

    /**
     * A zstd frame of one raw block, by hand because tests don't compile against zstd.
     */
    private static byte[] frame(boolean sized, byte[] body) {
        int block = body.length << 3 | 1;
        // A single segment with a one byte content size, or a 1 KiB window with none
        return new BytesWriter()
                .raw(new byte[] { 0x28, (byte) 0xB5, 0x2F, (byte) 0xFD })
                .raw(sized ? new byte[] { 0x20, (byte) body.length } : new byte[] { 0, 0 })
                .raw(new byte[] { (byte) block, (byte) (block >> 8), (byte) (block >> 16) })
                .raw(body)
                .toArray();
    }

    @BeforeEach
    void start() {
        StrataRegistry registry = new StrataRegistry().open();
        registry.register("test", dependent, other, base);
        registry.freeze();
        ACCESS.ensureInitialized(StrataSystem.class);
        previous = ACCESS.get(null, registryField);
        ACCESS.set(null, registryField, registry);
    }

    @AfterEach
    void end() throws Exception {
        ((Obj2ObjMap<?, ?>) ACCESS.get(null, ACCESS.declaredField(StrataSyncClient.class, "applied"))).clear();
        ((Obj2ObjMap<?, ?>) ACCESS.get(null, ACCESS.declaredField(StrataSyncClient.class, "appliedDigests"))).clear();
        written();
        ACCESS.set(null, registryField, previous);
    }

    @Test
    void dependenciesApplyFirstAndRebuildWhatReadsThem() {
        apply(Map.of(dependent, full("d"), base, full("1"), other, full("o")));
        assertThat(order).containsSubsequence("base 1", "dependent d").contains("other o");
        order.clear();
        apply(Map.of(base, full("2")));
        assertThat(order).containsExactly("base 2", "dependent d");
        order.clear();
        apply(Map.of(dependent, full("e")));
        assertThat(order).containsExactly("dependent e");
        verifyNoInteractions(manager);
    }

    @Test
    void anEmptyPartResetsItsCategory() {
        apply(Map.of(dependent, full("d"), base, full("1")));
        apply(Map.of(dependent, new StrataSyncClient.Received(SyncMessage.Kind.EMPTY, null, null)));
        assertThat(dependent.live(Side.CLIENT)).isEqualTo("none");
        order.clear();
        apply(Map.of(base, full("2")));
        assertThat(order).containsExactly("base 2");
    }

    @Test
    void remoteAndDirectBatchesNotifyEachCategoryOnceEverythingApplied() {
        List<VeinReloadedEvent> events = new ArrayList<>();
        EventSubscription listener = Events.on(VeinReloadedEvent.class).listen(event -> {
            events.add(event);
            order.add("event " + event.vein().category() + " " + base.live(Side.CLIENT) + " "
                            + dependent.live(Side.CLIENT));
        });
        try {
            Map<Vein<?, ?>, Object> baked = new LinkedHashMap<>();
            baked.put(base, "direct");
            baked.put(dependent, "direct");
            StrataSyncClient.applyDirect(baked);
            apply(Map.of(base, full("remote"), dependent, full("remote")));
            apply(Map.of());
        } finally {
            listener.close();
        }
        assertThat(order).containsExactly("base direct", "dependent direct",
                "event " + base.category() + " direct direct", "event " + dependent.category() + " direct direct",
                "base remote", "dependent remote", "event " + base.category() + " remote remote",
                "event " + dependent.category() + " remote remote");
        assertThat(events).extracting(VeinReloadedEvent::side).containsOnly(Side.CLIENT);
    }

    @Test
    void aFullBodyIsCachedAndServesTheNextLogin() throws Exception {
        apply(Map.of(other, full("kept")));
        written();
        String key = other.key();
        assertThat(cache().existing(StrataSyncClient.entry(key))).isNotNull().hasBinaryContent(SCHEMA.encode("kept"));
        other.reset(Side.CLIENT);
        apply(Map.of(other, new StrataSyncClient.Received(SyncMessage.Kind.CACHED, null, null)), Map.of(key,
                        CleanroomHandshake.digest(SCHEMA.encode("kept"))));
        assertThat(other.live(Side.CLIENT)).isEqualTo("kept");
    }

    /**
     * The cache entry can go missing or change between the handshake and the login snapshot.
     */
    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    void aCachedCopyThatCannotBeUsedDisconnects(boolean present) throws IOException {
        String key = other.key();
        if (present) {
            cache().fromBytes(SCHEMA.encode("changed")).put(StrataSyncClient.entry(key));
        }
        apply(Map.of(other, new StrataSyncClient.Received(SyncMessage.Kind.CACHED, null, null)), Map.of(key,
                        CleanroomHandshake.digest(SCHEMA.encode("kept"))));
        assertThat(refusal()).contains(key);
        assertThat(other.live(Side.CLIENT)).isEqualTo("none");
    }

    @Test
    void aBodyThatCannotApplyDisconnectsAndStopsTheBatch() throws Exception {
        List<VeinReloadedEvent> events = new ArrayList<>();
        EventSubscription listener = Events.on(VeinReloadedEvent.class).listen(events::add);
        try {
            apply(Map.of(base, full("refused"), dependent, full("d")));
        } finally {
            listener.close();
        }
        assertThat(refusal()).contains(base.key());
        assertThat(order).doesNotContain("dependent d");
        assertThat(events).isEmpty();
        written();
        assertThat(cache().existing(StrataSyncClient.entry(base.key()))).isNull();
    }

    @Test
    void aBodyInflatesOnlyToTheSizeItDeclared() throws IOException {
        byte[] body = SCHEMA.encode("value");
        assertThat(StrataSyncClient.inflate(part(body.length, frame(true, body)))).isEqualTo(body);
        // Zstd itself inflates into a larger buffer, so only the check refuses it
        for (int raw : new int[] { 0, body.length - 1, body.length + 1, SyncMessage.MAX_RAW }) {
            assertThatIOException().isThrownBy(() -> StrataSyncClient.inflate(part(raw, frame(true, body))));
        }
        for (byte[] unsized : List.of(frame(false, body), new byte[] { 1, 2, 3 })) {
            assertThatIOException().isThrownBy(() -> StrataSyncClient.inflate(part(body.length, unsized)));
        }
    }

    private Vein.Builder<String, String, String> vein(String name) {
        return Vein.server(name, Decoder.json(_ -> ""))
                .merge(_ -> "")
                .empty("none")
                .sync(SCHEMA)
                .onApply(Side.CLIENT, value -> {
                    order.add(name + " " + value);
                    if (value.equals("refused")) {
                        throw new IllegalStateException(value);
                    }
                });
    }

    private Cache cache() {
        return Cache.instance(dir).namespace("strata").namespace("sync").namespace("test");
    }

    private void apply(Map<Vein<?, ?>, StrataSyncClient.Received> parts, Map<String, byte[]> advertised) {
        Map<String, StrataSyncClient.Received> keyed = new HashMap<>();
        parts.forEach((vein, part) -> keyed.put(vein.key(), part));
        StrataSyncClient.apply(keyed, cache(), advertised, manager);
    }

    private void apply(Map<Vein<?, ?>, StrataSyncClient.Received> parts) {
        apply(parts, Map.of());
    }

    private String refusal() {
        ArgumentCaptor<ITextComponent> reason = ArgumentCaptor.forClass(ITextComponent.class);
        verify(manager).closeChannel(reason.capture());
        return reason.getValue().getUnformattedText();
    }

}
