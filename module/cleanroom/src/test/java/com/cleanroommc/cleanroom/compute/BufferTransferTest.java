package com.cleanroommc.cleanroom.compute;

import com.cleanroommc.cleanroom.compute.buffers.Buffer;
import com.cleanroommc.cleanroom.compute.buffers.BufferFlags;
import com.cleanroommc.cleanroom.compute.cmd.CommandQueue;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import net.minecraftforge.fml.common.registry.ForgeTestRunner;
import org.lwjgl.opencl.CL10;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@ForgeTestRunner.Isolated
@ExtendWith(OpenCLTest.class)
public class BufferTransferTest {

    private static CommandQueue queue;

    @BeforeAll
    public static void setup() {
        assumeTrue(Compute.isAvailable(), "OpenCL is unavailable.");
        queue = Compute.instance().queueDispatch.dispatch("buffer_transfer_test");
    }

    @AfterAll
    public static void cleanup() {
        if (queue != null) {
            queue.close();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { "byte", "short", "int", "float", "double" })
    public void bufferNioRoundTripTest(String type) {
        try (MemoryStack stack = MemoryStack.stackPush(); Buffer buffer = new Buffer(stack, 64,
                BufferFlags.READ_WRITE)) {
            ByteBuffer expected = stack.malloc(64);
            ByteBuffer result = stack.malloc(64);
            for (int i = 0; i < 64; i++) {
                expected.put(i, (byte) (i * 13 - 71));
            }
            queue.buffers
                    .write(stack, buffer, view(expected, type), 0, false)
                    .buffers
                    .read(buffer, view(result, type))
                    .execute();
            for (int i = 0; i < 64; i++) {
                assertThat(result.get(i)).as("Byte " + i).isEqualTo(expected.get(i));
            }
        }
    }

    @Test
    public void bufferArrayRoundTripTest() {
        try (MemoryStack stack = MemoryStack.stackPush(); Buffer buffer = new Buffer(stack, 32,
                BufferFlags.READ_WRITE)) {
            float[] expected = new float[] { -1.F, 0.F, .125F, 4.F, -16.F, 32.F, 128.F, 1024.F };
            float[] result = new float[expected.length];
            queue.buffers.write(stack, buffer, expected).buffers.read(buffer, result).execute();
            assertThat(result).isEqualTo(expected);
        }
    }

    @Test
    public void bufferOffsetWriteTest() {
        try (MemoryStack stack = MemoryStack.stackPush(); Buffer buffer = new Buffer(stack, 32,
                BufferFlags.READ_WRITE)) {
            ByteBuffer initial = stack.calloc(32);
            ByteBuffer patch = stack.bytes((byte) 1, (byte) 2, (byte) 3, (byte) 4);
            ByteBuffer result = stack.malloc(32);
            queue.buffers
                    .write(stack, buffer, initial, 0, false)
                    .buffers
                    .write(buffer, patch, 28, false)
                    .buffers
                    .read(buffer, result)
                    .execute();
            for (int i = 0; i < 32; i++) {
                assertThat(result.get(i)).isEqualTo((byte) (i < 28 ? 0 : i - 27));
            }
        }
    }

    @Test
    public void subbufferAliasingTest() {
        int alignment = Math.toIntExact(Buffer.alignSubBufferOffset(1));
        for (Device device : Compute.instance().devices) {
            int[] bits = new int[1];
            assertThat(CL10.clGetDeviceInfo(device.handle(), CL10.CL_DEVICE_MEM_BASE_ADDR_ALIGN, bits,
                    null)).isEqualTo(CL10.CL_SUCCESS);
            assertThat((long) alignment * Byte.SIZE % Integer.toUnsignedLong(bits[0])).isEqualTo(0L);
        }
        try (MemoryStack stack = MemoryStack.stackPush(); Buffer parent = new Buffer(stack, alignment + 16,
                BufferFlags.READ_WRITE); Buffer child = new Buffer(stack, parent, alignment, 16,
                BufferFlags.READ_WRITE)) {
            ByteBuffer initial = stack.calloc(alignment + 16);
            ByteBuffer expected = stack.malloc(16);
            ByteBuffer result = stack.malloc(alignment + 16);
            for (int i = 0; i < 16; i++) {
                expected.put(i, (byte) (i + 1));
            }
            queue.buffers
                    .write(stack, parent, initial, 0, false)
                    .buffers
                    .write(child, expected, 0, false)
                    .buffers
                    .read(parent, result)
                    .execute();
            for (int i = 0; i < result.capacity(); i++) {
                assertThat(result.get(i)).isEqualTo(i < alignment ? (byte) 0 : expected.get(i - alignment));
            }
        }
    }

    @Test
    public void subBufferAlignmentTest() {
        long alignment = Buffer.alignSubBufferOffset(1);
        assertThat(Buffer.alignSubBufferOffset(0)).isEqualTo(0);
        assertThat(Buffer.alignSubBufferOffset(alignment)).isEqualTo(alignment);
        assertThat(Buffer.alignSubBufferOffset(alignment + 1)).isEqualTo(2 * alignment);
        assertThatThrownBy(() -> Buffer.alignSubBufferOffset(-1)).isInstanceOf(IllegalArgumentException.class);
        try (MemoryStack stack = MemoryStack.stackPush(); Buffer parent = new Buffer(alignment + 3,
                BufferFlags.READ_WRITE); Buffer child = new Buffer(parent, alignment, 3, BufferFlags.READ_WRITE)) {
            assertThat(child.handle).isNotEqualTo(0L);
            assertThat(child.size).isEqualTo(3L);
            if (alignment > 1) {
                assertThatThrownBy(() -> new Buffer(parent, alignment - 1, 3,
                        BufferFlags.READ_WRITE)).isInstanceOf(IllegalArgumentException.class);
                assertThatThrownBy(() -> new Buffer(stack, parent, alignment - 1, 3,
                        BufferFlags.READ_WRITE)).isInstanceOf(IllegalArgumentException.class);
            }
            assertThatThrownBy(() -> new Buffer(parent, alignment, 4,
                    BufferFlags.READ_WRITE)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new Buffer(stack, parent, alignment, Long.MAX_VALUE,
                    BufferFlags.READ_WRITE)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    private java.nio.Buffer view(ByteBuffer bytes, String type) {
        return switch (type) {
            case "byte" -> bytes;
            case "short" -> bytes.asShortBuffer();
            case "int" -> bytes.asIntBuffer();
            case "float" -> bytes.asFloatBuffer();
            case "double" -> bytes.asDoubleBuffer();
            default -> throw new IllegalArgumentException(type);
        };
    }

}
