package com.cleanroommc.cleanroom.compute;

import com.cleanroommc.cleanroom.compute.buffers.Buffer;
import com.cleanroommc.cleanroom.compute.buffers.BufferFlags;
import com.cleanroommc.cleanroom.compute.kernels.Kernel;
import com.cleanroommc.cleanroom.compute.kernels.params.KernelParameterList;
import com.cleanroommc.cleanroom.compute.pipes.Pipe;
import com.cleanroommc.kirino.gl.buffer.GLBuffer;
import com.cleanroommc.test.kirino.gl.ext.GLTestExtension;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import net.minecraftforge.fml.common.registry.ForgeTestRunner;
import org.lwjgl.opengl.GL46;
import org.lwjgl.system.MemoryStack;

import java.nio.IntBuffer;

import static org.assertj.core.api.Assertions.assertThat;

@ForgeTestRunner.Isolated
@ExtendWith(GLTestExtension.class)
@ExtendWith(OpenCLClientTest.class)
public class PipeClientTest extends PipeTestCases {

    @Test
    public void pipeOpenGLReadbackTest() {
        Kernel producer = pipeProgram().kernel("produce");
        Kernel consumer = pipeProgram().kernel("consume");
        GLBuffer storage = new GLBuffer();
        try {
            GL46.glBindBuffer(GL46.GL_SHADER_STORAGE_BUFFER, storage.bufferID);
            GL46.glBufferStorage(GL46.GL_SHADER_STORAGE_BUFFER, 8L * Integer.BYTES, GL46.GL_DYNAMIC_STORAGE_BIT);
            GL46.glBindBuffer(GL46.GL_SHADER_STORAGE_BUFFER, 0);
            assertThat(GL46.glGetError()).isEqualTo(GL46.GL_NO_ERROR);
            GL46.glFinish();
            try (MemoryStack stack = MemoryStack.stackPush(); Pipe pipe = new Pipe(8,
                    Integer.BYTES); Buffer output = new Buffer(storage,
                    BufferFlags.READ_WRITE); Buffer status = new Buffer(stack, 16 * Integer.BYTES,
                    BufferFlags.READ_WRITE)) {
                KernelParameterList write = new KernelParameterList(producer);
                write.add(pipe);
                write.add(8);
                write.add(status);
                KernelParameterList read = new KernelParameterList(consumer);
                read.add(pipe);
                read.add(8);
                read.add(output);
                read.add(status);
                IntBuffer statuses = stack.mallocInt(16);
                IntBuffer result = stack.mallocInt(8);
                queue.kernels
                        .dispatch(stack, producer, write, null, new long[] { 1 })
                        .kernels
                        .dispatch(consumer, read, null, new long[] { 1 })
                        .buffers
                        .read(status, statuses)
                        .execute();
                GL46.glGetNamedBufferSubData(storage.bufferID, 0, result);
                assertThat(GL46.glGetError()).isEqualTo(GL46.GL_NO_ERROR);
                for (int i = 0; i < 16; i++) {
                    assertThat(statuses.get(i)).isEqualTo(0);
                }
                for (int i = 0; i < 8; i++) {
                    assertThat(result.get(i)).isEqualTo(i * 17 - 3);
                }
            }
        } finally {
            storage.disposeManually();
        }
    }

}
