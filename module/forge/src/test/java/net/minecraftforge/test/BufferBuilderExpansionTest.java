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

package net.minecraftforge.test;

import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.client.renderer.vertex.VertexFormat;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.argumentSet;

public class BufferBuilderExpansionTest
{
    private static final VertexFormat FORMAT = DefaultVertexFormats.POSITION;
    private static final int QUADS = 4;

    private static Stream<Arguments> writers()
    {
        int[] ints = new int[3 * 4]; // 3 floats for each of the 4 vertices
        Arrays.fill(ints, Float.floatToIntBits(1.233F));
        Consumer<BufferBuilder> vertexData = buffer -> buffer.addVertexData(ints);
        Consumer<BufferBuilder> bulkData = buffer -> buffer.putBulkData(ByteBuffer.allocate(FORMAT.getSize() * 4));
        Consumer<BufferBuilder> vertices = buffer -> {
            for (int i = 0; i < 4; i++)
            {
                buffer.pos(1.233, 1.233, 1.233).endVertex();
            }
        };
        return Stream.of(
                argumentSet("addVertexData", vertexData, vertexData),
                argumentSet("putBulkData", bulkData, bulkData),
                argumentSet("endVertex", vertices, vertices),
                argumentSet("endVertex after addVertexData filled it", vertexData, vertices),
                argumentSet("endVertex after putBulkData filled it", bulkData, vertices));
    }

    @ParameterizedTest
    @MethodSource("writers")
    public void testExpansion(Consumer<BufferBuilder> fill, Consumer<BufferBuilder> overflow)
    {
        BufferBuilder buffer = new BufferBuilder(FORMAT.getSize() * QUADS);
        int capacity = buffer.getByteBuffer().capacity();

        buffer.begin(0x07, FORMAT);
        for (int i = 0; i < QUADS; i++)
        {
            fill.accept(buffer);
        }
        for (int i = 0; i < QUADS + 2; i++)
        {
            overflow.accept(buffer);
        }
        buffer.finishDrawing();

        assertThat(buffer.getByteBuffer().capacity()).isGreaterThan(capacity);
        assertThat(buffer.getVertexCount()).isEqualTo((QUADS * 2 + 2) * 4);
    }
}
