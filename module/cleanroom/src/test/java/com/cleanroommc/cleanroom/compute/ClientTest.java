package com.cleanroommc.cleanroom.compute;

import com.cleanroommc.cleanroom.compute.buffers.Buffer;
import com.cleanroommc.cleanroom.compute.buffers.BufferFlags;
import com.cleanroommc.cleanroom.compute.cmd.CommandQueue;
import com.cleanroommc.cleanroom.compute.kernels.Kernel;
import com.cleanroommc.cleanroom.compute.kernels.params.KernelParameterList;
import com.cleanroommc.cleanroom.compute.programs.ComputeProgram;
import com.cleanroommc.kirino.gl.buffer.GLBuffer;
import com.cleanroommc.test.kirino.gl.ext.GLTestExtension;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.common.registry.ForgeTestRunner;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL46;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

@ForgeTestRunner.Isolated
@ExtendWith(GLTestExtension.class)
@ExtendWith(OpenCLClientTest.class)
public class ClientTest {

    private static CommandQueue queue;
    private static ComputeProgram program;

    @BeforeAll
    public static void setup() {
        queue = Compute.instance().queueDispatch.dispatch("queue");
        Compute.instance().registerProgram(new ResourceLocation("cleanroom", "program"));
        Compute.instance().compilePrograms();
        program = Compute.instance().programs.get(new ResourceLocation("cleanroom", "program"));
    }

    @Test
    public void testSingleExecution() {
        final float[] values = new float[] { 1.F, 2.F, 3.F, 4.F, 5.F, 6.F, 2.F, 3.F, 1.F, 6.F, 7.F };
        float[] results = new float[values.length];
        assertThatCode(() -> {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                GLBuffer glBuffer = new GLBuffer();
                GL20.glBindBuffer(GL46.GL_SHADER_STORAGE_BUFFER, glBuffer.bufferID);
                GL46.glBufferStorage(GL46.GL_SHADER_STORAGE_BUFFER, values, GL46.GL_DYNAMIC_STORAGE_BIT);
                GL11.glFinish();
                Buffer buffer = new Buffer(glBuffer, BufferFlags.READ_WRITE);
                Kernel kernel = program.kernel("test");
                KernelParameterList paramList = new KernelParameterList(kernel);
                paramList.add(buffer);
                queue.kernels
                        .dispatch(stack, kernel, paramList, null, new long[] { values.length })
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
                GLBuffer glBuffer = new GLBuffer();
                GL20.glBindBuffer(GL46.GL_SHADER_STORAGE_BUFFER, glBuffer.bufferID);
                GL46.glBufferStorage(GL46.GL_SHADER_STORAGE_BUFFER, values, GL46.GL_DYNAMIC_STORAGE_BIT);
                GL11.glFinish();
                Buffer buffer = new Buffer(glBuffer, BufferFlags.READ_WRITE);
                Kernel kernel = program.kernel("test");
                KernelParameterList paramList = new KernelParameterList(kernel);
                paramList.add(buffer);
                queue.kernels
                        .dispatch(stack, kernel, paramList, null, new long[] { values.length })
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
        GLBuffer buffer = new GLBuffer();
        GL20.glBindBuffer(GL46.GL_SHADER_STORAGE_BUFFER, buffer.bufferID);
        GL46.glBufferStorage(GL46.GL_SHADER_STORAGE_BUFFER, values, GL46.GL_DYNAMIC_STORAGE_BIT);
        GL11.glFinish();
        try (Buffer clBuffer = new Buffer(buffer, BufferFlags.READ_WRITE)) {
            Kernel kernel = program.kernel("test");
            KernelParameterList paramList = new KernelParameterList(kernel);
            paramList.add(clBuffer);
            float[] results = new float[values.length];
            queue.kernels
                    .dispatch(kernel, paramList, null, new long[] { values.length })
                    .buffers
                    .read(clBuffer, results)
                    .execute();
            for (int i = 0; i < values.length; i++) {
                assertThat(results[i]).isEqualTo(values[i] + 1.F);
            }
        }
    }

    @Test
    public void testConsequentExecutionStackless() {
        final float[] values = new float[] { 1.F, 2.F, 3.F, 4.F, 5.F, 6.F, 2.F, 3.F, 1.F, 6.F, 7.F };
        float[] results = new float[values.length];
        assertThatCode(() -> {
            GLBuffer glBuffer = new GLBuffer();
            GL20.glBindBuffer(GL46.GL_SHADER_STORAGE_BUFFER, glBuffer.bufferID);
            GL46.glBufferStorage(GL46.GL_SHADER_STORAGE_BUFFER, values, GL46.GL_DYNAMIC_STORAGE_BIT);
            GL11.glFinish();
            Buffer buffer = new Buffer(glBuffer, BufferFlags.READ_WRITE);
            Kernel kernel = program.kernel("test");
            KernelParameterList paramList = new KernelParameterList(kernel);
            paramList.add(buffer);
            queue.kernels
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
            GLBuffer glBuffer1 = new GLBuffer();
            GLBuffer glBuffer2 = new GLBuffer();
            GL20.glBindBuffer(GL46.GL_SHADER_STORAGE_BUFFER, glBuffer1.bufferID);
            GL46.glBufferStorage(GL46.GL_SHADER_STORAGE_BUFFER, vals1.length, GL46.GL_DYNAMIC_STORAGE_BIT);
            GL20.glBindBuffer(GL46.GL_SHADER_STORAGE_BUFFER, glBuffer2.bufferID);
            GL46.glBufferStorage(GL46.GL_SHADER_STORAGE_BUFFER, vals2.length, GL46.GL_DYNAMIC_STORAGE_BIT);
            GL11.glFinish();
            try (Buffer v1 = new Buffer(glBuffer1, BufferFlags.READ_WRITE); Buffer v2 = new Buffer(glBuffer2,
                    BufferFlags.READ_WRITE); Buffer output = new Buffer(results.length, BufferFlags.READ_WRITE)) {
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
                            .dispatch(stack, kernel, paramList, null, new long[] { vals1.length, vals2.length }, wv1,
                                    wv2)
                            .buffers
                            .read(output, out)
                            .execute();
                    out.rewind();
                    for (int i = 0; i < results.length; i++) {
                        results[i] = out.get(i);
                    }
                }

            }
        }).doesNotThrowAnyException();

        for (int x = 0; x < vals1.length; x++) {
            for (int y = 0; y < vals2.length; y++) {
                assertThat(results[(x * vals2.length) + y]).isEqualTo((byte) (vals1[x] + vals2[y]));
            }
        }
    }

}
