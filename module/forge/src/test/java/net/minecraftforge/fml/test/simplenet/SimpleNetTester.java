/*
 * Minecraft Forge
 * Copyright (c) 2016-2020.
 *
 * This library is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Lesser General Public
 * License as published by the Free Software Foundation version 2.1
 * of the License.
 *
 * This library is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 * Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public
 * License along with this library; if not, write to the Free Software
 * Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston, MA  02110-1301  USA
 */

package net.minecraftforge.fml.test.simplenet;

import io.netty.buffer.ByteBuf;
import net.minecraftforge.fml.common.network.NetworkRegistry;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.SimpleNetworkWrapper;
import net.minecraftforge.fml.relauncher.Side;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

public class SimpleNetTester
{
    @Test
    public void messagesReachTheHandlerOfTheirTypeAndSide()
    {
        List<String> received = new ArrayList<>();
        SimpleNetworkWrapper simpleChannel = NetworkRegistry.INSTANCE.newSimpleChannel("TEST");
        simpleChannel.registerMessage((message, context) -> {
            received.add("first " + message.value + " on " + context.side);
            return null;
        }, First.class, 1, Side.SERVER);
        simpleChannel.registerMessage((message, context) -> {
            received.add("second " + message.value + " on " + context.side);
            return null;
        }, Second.class, 2, Side.CLIENT);

        First first = new First();
        first.value = 7;
        Second second = new Second();
        second.value = 8;
        NetworkRegistry.INSTANCE.getChannel("TEST", Side.SERVER).writeInbound(simpleChannel.getPacketFrom(first));
        NetworkRegistry.INSTANCE.getChannel("TEST", Side.CLIENT).writeInbound(simpleChannel.getPacketFrom(second));

        assertThat(received).containsExactly("first 7 on SERVER", "second 8 on CLIENT");
    }

    public static class First implements IMessage
    {
        int value;

        @Override
        public void fromBytes(ByteBuf buf)
        {
            value = buf.readInt();
        }

        @Override
        public void toBytes(ByteBuf buf)
        {
            buf.writeInt(value);
        }
    }

    public static class Second extends First
    {
    }
}
