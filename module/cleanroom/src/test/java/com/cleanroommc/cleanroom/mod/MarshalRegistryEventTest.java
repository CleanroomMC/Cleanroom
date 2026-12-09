/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.mod;

import com.cleanroommc.cleanroom.event.Events;
import com.cleanroommc.cleanroom.marshal.Marshal;
import com.cleanroommc.cleanroom.marshal.MarshalRegistry;
import com.cleanroommc.cleanroom.marshal.Marshals;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

class MarshalRegistryEventTest {

    @Test
    void onlyThePostedRegistryCanBindDefaults() {
        record Id(int value) { }
        record Name(String value) { }

        var saved = new AtomicReference<MarshalRegistry>();
        var listener = Events.on(MarshalRegistryEvent.class).listen(event -> {
            saved.set(event);
            assertThatIllegalStateException().isThrownBy(() -> new MarshalRegistryEvent().register(String.class,
                    Marshals.TEXT));
            CompletableFuture.runAsync(() -> assertThatIllegalStateException().isThrownBy(() -> event.register(
                    String.class, Marshals.TEXT)))
                    .join();
            var id = event.register(Id.class, (out, value) -> out.varSignedInt(value.value()),
                    in -> new Id(in.varSignedInt()));
            assertThat(event.register(Id.class, Marshals.INT.xmap(Id::new, Id::value))).isSameAs(id);
            Marshals.TEXT.xmap(Name::new, Name::value).registerAs(event, Name.class);
        });
        try {
            MarshalRegistryEvent.post();
        } finally {
            listener.close();
        }

        assertThat(Marshal.of(Id.class).fromBytes(new byte[] { 2 })).isEqualTo(new Id(1));
        assertThat(Marshal.of(Name.class).toBytes(new Name("test"))).isEqualTo(Marshals.TEXT.toBytes("test"));
        assertThatIllegalStateException().isThrownBy(() -> Marshals.TEXT.registerAs(saved.get(), String.class));
    }

}
