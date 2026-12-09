/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.common;

import com.cleanroommc.cleanroom.strata.StrataFixture;
import zone.rong.imaginebreaker.Index;

import com.google.common.util.concurrent.ListenableFuture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import net.minecraft.server.MinecraftServer;
import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraftforge.fml.common.IFMLSidedHandler;

import java.util.ArrayDeque;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@Timeout(30)
class ServerTasksTest {

    /**
     * The server stops between the client's check and its queued task, so nothing on the server's thread runs it.
     */
    @Test
    void aTaskQueuedAsTheServerStopsRuns() {
        MinecraftServer server = mock(MinecraftServer.class);
        Index.get()
                .set(server, Index.get().declaredField(MinecraftServer.class, "futureTaskQueue"), new ArrayDeque<>());
        when(server.callFromMainThread(any())).thenCallRealMethod();
        when(server.isServerStopped()).thenReturn(false, true);

        ListenableFuture<String> result = server.callFromMainThread(() -> "left");

        assertThat(result).isDone();
        assertThat(result.resultNow()).isEqualTo("left");
    }

    @Test
    void aTaskWaitsForTheTickWhileTheServerRuns() {
        MinecraftServer server = mock(MinecraftServer.class);
        Index.get()
                .set(server, Index.get().declaredField(MinecraftServer.class, "futureTaskQueue"), new ArrayDeque<>());
        when(server.callFromMainThread(any())).thenCallRealMethod();

        assertThat(server.callFromMainThread(() -> "tick")).isNotDone();
    }

    /**
     * The server's thread exits the process right after this call, so it may not throw.
     */
    @Test
    void aModThatFailsAsTheServerStopsDoesNotKeepItRunning() {
        FMLCommonHandler handler = FMLCommonHandler.instance();
        IFMLSidedHandler before = StrataFixture.sidedHandler((_, _, _) -> {
            throw new IllegalStateException("mod");
        });
        try {
            handler.expectServerStopped();
            assertThatCode(handler::handleServerStopped).doesNotThrowAnyException();
            assertThat((Object) Index.get()
                            .get(handler, Index.get().declaredField(FMLCommonHandler.class, "exitLatch"))).isNull();
        } finally {
            StrataFixture.sidedHandler(before);
        }
    }

}
