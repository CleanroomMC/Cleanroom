/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.profiler;

import com.cleanroommc.cleanroom.profiler.client.ProfilerClient;
import com.cleanroommc.cleanroom.util.BytesReader;
import com.cleanroommc.cleanroom.util.BytesWriter;

import io.netty.buffer.ByteBuf;
import org.jspecify.annotations.Nullable;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraftforge.fml.common.network.NetworkRegistry;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.IMessageHandler;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;
import net.minecraftforge.fml.common.network.simpleimpl.SimpleNetworkWrapper;
import net.minecraftforge.fml.relauncher.Side;

/**
 * A finished profile sent to the player who asked for it.
 */
public final class ReportMessage implements IMessage {

    public static final String CHANNEL = "cleanroom:profile";

    // Under the 1 MiB a server's custom payload may carry
    private static final int MAX_BYTES = (1 << 20) - 1024;

    private static @Nullable SimpleNetworkWrapper channel;

    private @Nullable ProfileReport report;
    private boolean open;

    public ReportMessage() { }

    private ReportMessage(ProfileReport report, boolean open) {
        this.report = report;
        this.open = open;
    }

    /**
     * Registers the channel on both sides, so the handshake lists it.
     */
    public static void init() {
        channel = NetworkRegistry.INSTANCE.newSimpleChannel(CHANNEL);
        channel.registerMessage(Handler.class, ReportMessage.class, 0, Side.CLIENT);
    }

    static void send(EntityPlayerMP player, ProfileReport report, boolean open) {
        channel.sendTo(new ReportMessage(report, open), player);
    }

    @Override
    public void toBytes(ByteBuf buf) {
        BytesWriter out = new BytesWriter().booleanValue(open);
        report.write(out);
        buf.writeBytes(out.view());
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        if (buf.readableBytes() > MAX_BYTES) {
            throw new IllegalArgumentException("Profile report is " + buf.readableBytes() + " bytes, over "
                            + MAX_BYTES);
        }
        byte[] bytes = new byte[buf.readableBytes()];
        buf.readBytes(bytes);
        BytesReader in = new BytesReader(bytes);
        open = in.booleanValue();
        report = ProfileReport.read(in);
    }

    public static final class Handler implements IMessageHandler<ReportMessage, IMessage> {

        @Override
        public @Nullable IMessage onMessage(ReportMessage message, MessageContext context) {
            ProfilerClient.received(message.report, message.open);
            return null;
        }

    }

}
