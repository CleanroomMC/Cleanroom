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

package net.minecraftforge.fml.test;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import net.minecraftforge.fml.common.network.ByteBufUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

public class TestNetStuff
{
    @ParameterizedTest
    @CsvSource({
            "1, 01",
            "127, 7f",
            "128, 8001",
            "16383, ff7f",
            "16384, 808001",
            "2097151, ffff7f",
            "2097152, 80808001",
            "268435455, ffffff7f",
            "268435456, 8080808001",
            "2147483647, ffffffff07",
            "-2147483648, 8080808008",
            "-1, ffffffff0f"
    })
    public void testVarInt(int value, String bytes)
    {
        int length = bytes.length() / 2;
        assertThat(ByteBufUtils.varIntByteCount(value)).isEqualTo(length);

        ByteBuf buf = Unpooled.buffer();
        ByteBufUtils.writeVarInt(buf, value, length);
        assertThat(ByteBufUtil.hexDump(buf)).isEqualTo(bytes);
        assertThat(ByteBufUtils.readVarInt(buf, length)).isEqualTo(value);
    }

    @Test
    public void testByteBufUtilsStrings()
    {
        ByteBuf buf = Unpooled.buffer();
        ByteBufUtils.writeUTF8String(buf, "test");
        assertThat(ByteBufUtil.hexDump(buf)).isEqualTo("0474657374");

        buf.clear();
        ByteBufUtils.writeUTF8String(buf, "test".repeat(100));
        assertThat(ByteBufUtil.hexDump(buf)).isEqualTo("9003" + "74657374".repeat(100));
    }

    @ParameterizedTest
    @CsvSource({ "32766, 7ffe", "32768, 800001", "8388607, ffffff" })
    public void testVarShort(int value, String bytes)
    {
        ByteBuf buf = Unpooled.buffer();
        ByteBufUtils.writeVarShort(buf, value);
        assertThat(ByteBufUtil.hexDump(buf)).isEqualTo(bytes);
        assertThat(ByteBufUtils.readVarShort(buf)).isEqualTo(value);
    }
}
