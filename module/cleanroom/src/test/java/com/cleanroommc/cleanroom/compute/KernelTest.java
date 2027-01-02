package com.cleanroommc.cleanroom.compute;

import com.cleanroommc.cleanroom.compute.buffers.Buffer;
import com.cleanroommc.cleanroom.compute.buffers.BufferFlags;
import com.cleanroommc.cleanroom.compute.cmd.CommandQueue;
import com.cleanroommc.cleanroom.compute.kernels.Kernel;
import com.cleanroommc.cleanroom.compute.kernels.params.KernelParameterList;
import com.cleanroommc.cleanroom.compute.programs.ComputeProgram;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.common.registry.ForgeTestRunner;
import org.lwjgl.system.MemoryStack;

import java.io.IOException;
import java.nio.ByteBuffer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

@ForgeTestRunner.Isolated
@ExtendWith(OpenCLTest.class)
public class KernelTest {

    private static CommandQueue queue;
    private static ComputeProgram program;

    @BeforeAll
    public static void setup() throws Exception {
        queue = Compute.instance().queueDispatch.dispatch("queue");
        Compute.instance().registerProgram(new ResourceLocation("cleanroom", "program"));
        Compute.instance().compilePrograms();
        program = Compute.instance().programs.get(new ResourceLocation("cleanroom", "program"));
    }

    @AfterAll
    public static void cleanup() throws IOException {
        queue.close();
    }

    @Test
    public void testSingleExecution() {
        final float[] values = new float[] { 1.F, 2.F, 3.F, 4.F, 5.F, 6.F, 2.F, 3.F, 1.F, 6.F, 7.F };
        float[] results = new float[values.length];
        assertThatCode(() -> {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                Buffer buffer = new Buffer(stack, values.length * 4, BufferFlags.READ_WRITE);
                Kernel kernel = program.kernel("test");
                KernelParameterList paramList = new KernelParameterList(kernel);
                paramList.add(buffer);
                queue.buffers
                        .write(stack, buffer, values)
                        .kernels
                        .dispatch(kernel, paramList, null, new long[] { values.length })
                        .buffers
                        .read(buffer, results)
                        .execute();
                buffer.close();
            }
        }).doesNotThrowAnyException();
        for (int i = 0; i < values.length; i++) {
            assertThat(results[i]).isEqualTo(values[i] + 1.F);
        }
    }

    @Test
    public void testConsequentExecution() {
        final float[] values = new float[] { 1.F, 2.F, 3.F, 4.F, 5.F, 6.F, 2.F, 3.F, 1.F, 6.F, 7.F };
        float[] results = new float[values.length];
        assertThatCode(() -> {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                Buffer buffer = new Buffer(stack, values.length * 4, BufferFlags.READ_WRITE);
                Kernel kernel = program.kernel("test");
                KernelParameterList paramList = new KernelParameterList(kernel);
                paramList.add(buffer);
                queue.buffers
                        .write(stack, buffer, values)
                        .kernels
                        .dispatch(kernel, paramList, null, new long[] { values.length })
                        .kernels
                        .dispatch(kernel, paramList, null, new long[] { values.length })
                        .kernels
                        .dispatch(kernel, paramList, null, new long[] { values.length })
                        .buffers
                        .read(buffer, results)
                        .execute();
                buffer.close();
            }
        }).doesNotThrowAnyException();
        for (int i = 0; i < values.length; i++) {
            assertThat(results[i]).isEqualTo(values[i] + 3.F);
        }
    }

    @Test
    public void testSingleExecutionStackless() {
        final float[] values = new float[] { 1.F, 2.F, 3.F, 4.F, 5.F, 6.F, 2.F, 3.F, 1.F, 6.F, 7.F };
        float[] results = new float[values.length];
        assertThatCode(() -> {
            Buffer buffer = new Buffer(values.length * 4, BufferFlags.READ_WRITE);
            Kernel kernel = program.kernel("test");
            KernelParameterList paramList = new KernelParameterList(kernel);
            paramList.add(buffer);
            queue.buffers
                    .write(buffer, values)
                    .kernels
                    .dispatch(kernel, paramList, null, new long[] { values.length })
                    .buffers
                    .read(buffer, results)
                    .execute();
            buffer.close();
        }).doesNotThrowAnyException();
        for (int i = 0; i < values.length; i++) {
            assertThat(results[i]).isEqualTo(values[i] + 1.F);
        }
    }

    @Test
    public void testConsequentExecutionStackless() {
        final float[] values = new float[] { 1.F, 2.F, 3.F, 4.F, 5.F, 6.F, 2.F, 3.F, 1.F, 6.F, 7.F };
        float[] results = new float[values.length];
        assertThatCode(() -> {
            Buffer buffer = new Buffer(values.length * 4, BufferFlags.READ_WRITE);
            Kernel kernel = program.kernel("test");
            KernelParameterList paramList = new KernelParameterList(kernel);
            paramList.add(buffer);
            queue.buffers
                    .write(buffer, values)
                    .kernels
                    .dispatch(kernel, paramList, null, new long[] { values.length })
                    .kernels
                    .dispatch(kernel, paramList, null, new long[] { values.length })
                    .kernels
                    .dispatch(kernel, paramList, null, new long[] { values.length })
                    .buffers
                    .read(buffer, results)
                    .execute();
            buffer.close();
        }).doesNotThrowAnyException();
        for (int i = 0; i < values.length; i++) {
            assertThat(results[i]).isEqualTo(values[i] + 3.F);
        }
    }

    @Test
    public void testByteArguments2D() {
        final byte[] vals1 = new byte[] { 1, 2, 3, 2, 4, 5, 1, 3, 2, 6, 7, 1, 8, 9, 10 };
        final byte[] vals2 = new byte[] { 3, 2, 1, 4, 5, 0, 1, 4, 3, 2, 1, 0 };
        byte[] results = new byte[vals1.length * vals2.length];
        assertThatCode(() -> {
            long secondOffset = Buffer.alignSubBufferOffset(vals1.length);
            Buffer parent = new Buffer(Math.addExact(secondOffset, vals2.length), BufferFlags.READ_WRITE);
            Buffer v1 = new Buffer(parent, 0, vals1.length, BufferFlags.READ_WRITE);
            Buffer v2 = new Buffer(parent, secondOffset, vals2.length, BufferFlags.READ_WRITE);
            Buffer output = new Buffer(results.length, BufferFlags.READ_WRITE);
            Kernel kernel = program.kernel("byteTest");
            KernelParameterList paramList = new KernelParameterList(kernel);
            paramList.add((long) vals1.length);
            paramList.add((long) vals2.length);
            paramList.add(v1);
            paramList.add(v2);
            paramList.add(output);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                ByteBuffer bv1 = stack.bytes(vals1);
                ByteBuffer bv2 = stack.bytes(vals2);
                ByteBuffer out = stack.malloc(results.length);
                CommandQueue.Event wv1 = queue.buffers.write(v1, 0, bv1);
                CommandQueue.Event wv2 = queue.buffers.write(v2, 0, bv2);
                queue.kernels
                        .dispatch(kernel, paramList, null, new long[] { vals1.length, vals2.length }, wv1, wv2)
                        .buffers
                        .read(output, out)
                        .execute();
                out.rewind();
                for (int i = 0; i < results.length; i++) {
                    results[i] = out.get(i);
                }
            }

            parent.close();
            output.close();
        }).doesNotThrowAnyException();

        for (int x = 0; x < vals1.length; x++) {
            for (int y = 0; y < vals2.length; y++) {
                assertThat(results[(x * vals2.length) + y]).isEqualTo((byte) (vals1[x] + vals2[y]));
            }
        }
    }

    @Test
    public void testShortArgumentTaskVectors() {
        final short arg1x = 5;
        final short arg1y = 6;
        final short[] arg2 = new short[] { 1, 2, 3, 4 };
        short[] results = new short[6];

        assertThatCode(() -> {
            Buffer out = new Buffer(results.length * 2, BufferFlags.READ_WRITE);
            Kernel kernel = program.kernel("shortTest");
            KernelParameterList parameters = new KernelParameterList(kernel);
            parameters.add(arg1x, arg1y);
            parameters.add(arg2);
            parameters.add(out);
            queue.kernels.dispatch(kernel, parameters).buffers.read(out, results).execute();
            out.close();
        }).doesNotThrowAnyException();

        for (int i = 1; i <= 6; i++) {
            assertThat(results[i - 1]).isEqualTo((short) i);
        }
    }

}
