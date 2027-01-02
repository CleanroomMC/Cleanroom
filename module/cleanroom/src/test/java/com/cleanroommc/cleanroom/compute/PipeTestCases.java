package com.cleanroommc.cleanroom.compute;

import com.cleanroommc.cleanroom.compute.buffers.Buffer;
import com.cleanroommc.cleanroom.compute.buffers.BufferFlags;
import com.cleanroommc.cleanroom.compute.cmd.CommandQueue;
import com.cleanroommc.cleanroom.compute.kernels.Kernel;
import com.cleanroommc.cleanroom.compute.kernels.params.KernelParameterList;
import com.cleanroommc.cleanroom.compute.pipes.Pipe;
import com.cleanroommc.cleanroom.compute.programs.ComputeProgram;
import com.cleanroommc.cleanroom.compute.types.OpenCLPrimitive;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.util.ResourceLocation;
import org.lwjgl.opencl.CL10;
import org.lwjgl.opencl.CL20;
import org.lwjgl.opencl.CL30;
import org.lwjgl.system.MemoryStack;

import java.nio.IntBuffer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

public abstract class PipeTestCases {

    protected static CommandQueue queue;
    private static ComputeProgram program;

    @BeforeAll
    public static void setup() {
        assumeTrue(Compute.isAvailable(), "OpenCL is unavailable.");
        assumeTrue(Compute.instance().supportsPipes, "Pipes are not supported.");
        queue = Compute.instance().queueDispatch.dispatch("pipe_test", false, false, true);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var handle = stack.mallocPointer(1);
            assertThat(CL10.clGetCommandQueueInfo(queue.commandQueue, CL10.CL_QUEUE_DEVICE, handle,
                    null)).isEqualTo(CL10.CL_SUCCESS);
            if (Compute.instance().getDevice(handle.get(0)).capabilities().OpenCL30) {
                int[] supported = new int[1];
                assertThat(CL10.clGetDeviceInfo(handle.get(0), CL30.CL_DEVICE_PIPE_SUPPORT, supported,
                        null)).isEqualTo(CL10.CL_SUCCESS);
                assumeTrue(supported[0] != 0, "The selected OpenCL 3.0 device does not support pipes.");
            }
        }
    }

    @AfterAll
    public static void cleanup() {
        if (queue != null) {
            queue.close();
        }
        program = null;
    }

    protected static ComputeProgram pipeProgram() {
        if (program == null) {
            ResourceLocation location = new ResourceLocation("cleanroom", "pipe_test");
            Compute.instance().registerProgram(location);
            Compute.instance().compilePrograms();
            program = Compute.instance().programs.get(location);
            assertThat(program).isNotNull();
        }
        return program;
    }

    @Test
    public void pipePropertiesTest() {
        try (Pipe pipe = new Pipe(8, OpenCLPrimitive.INT, OpenCLPrimitive.FLOAT)) {
            assertThat(pipe.handle).isNotEqualTo(0);
            assertThat(pipe.capacity).isEqualTo(8);
            assertThat(pipe.packetSize).isEqualTo(8);
            int[] value = new int[1];
            assertThat(CL20.clGetPipeInfo(pipe.handle, CL20.CL_PIPE_PACKET_SIZE, value,
                    null)).isEqualTo(CL10.CL_SUCCESS);
            assertThat(value[0]).isEqualTo(8);
            assertThat(CL20.clGetPipeInfo(pipe.handle, CL20.CL_PIPE_MAX_PACKETS, value,
                    null)).isEqualTo(CL10.CL_SUCCESS);
            assertThat(value[0]).isEqualTo(8);
        }
    }

    @Test
    public void pipeInvalidCapacityTest() {
        assertThatThrownBy(() -> new Pipe(0, 4)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Pipe(-1, 4)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Pipe(4, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Pipe(4, -1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Pipe(4, new OpenCLPrimitive[0])).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    public void pipeRoundTripTest() {
        roundTrip(8, 5, 1);
    }

    @Test
    public void pipeFullTest() {
        roundTrip(8, 8, 1);
    }

    @Test
    public void pipeReuseTest() {
        roundTrip(8, 8, 3);
    }

    @Test
    public void pipeEmptyTest() {
        Kernel kernel = pipeProgram().kernel("empty");
        try (MemoryStack stack = MemoryStack.stackPush(); Pipe pipe = new Pipe(4,
                Integer.BYTES); Buffer output = new Buffer(stack, Integer.BYTES, BufferFlags.READ_WRITE)) {
            KernelParameterList parameters = new KernelParameterList(kernel);
            parameters.add(pipe);
            parameters.add(output);
            IntBuffer result = stack.mallocInt(1);
            queue.kernels
                    .dispatch(stack, kernel, parameters, null, new long[] { 1 })
                    .buffers
                    .read(output, result)
                    .execute();
            assertThat(result.get(0)).isNotEqualTo(0);
        }
    }

    @Test
    public void pipeOverflowTest() {
        Kernel kernel = pipeProgram().kernel("overflow");
        try (MemoryStack stack = MemoryStack.stackPush(); Pipe pipe = new Pipe(4,
                Integer.BYTES); Buffer output = new Buffer(stack, 5 * Integer.BYTES, BufferFlags.READ_WRITE)) {
            KernelParameterList parameters = new KernelParameterList(kernel);
            parameters.add(pipe);
            parameters.add(output);
            IntBuffer result = stack.mallocInt(5);
            queue.kernels
                    .dispatch(stack, kernel, parameters, null, new long[] { 1 })
                    .buffers
                    .read(output, result)
                    .execute();
            for (int i = 0; i < 4; i++) {
                assertThat(result.get(i)).isEqualTo(0);
            }
            assertThat(result.get(4)).isNotEqualTo(0);
        }
    }

    private void roundTrip(int capacity, int count, int repetitions) {
        Kernel producer = pipeProgram().kernel("produce");
        Kernel consumer = pipeProgram().kernel("consume");
        try (MemoryStack stack = MemoryStack.stackPush(); Pipe pipe = new Pipe(capacity,
                OpenCLPrimitive.INT); Buffer output = new Buffer(stack, count * Integer.BYTES,
                BufferFlags.READ_WRITE); Buffer status = new Buffer(stack, count * 2 * Integer.BYTES,
                BufferFlags.READ_WRITE)) {
            KernelParameterList write = new KernelParameterList(producer);
            write.add(pipe);
            write.add(count);
            write.add(status);
            KernelParameterList read = new KernelParameterList(consumer);
            read.add(pipe);
            read.add(count);
            read.add(output);
            read.add(status);
            IntBuffer results = stack.mallocInt(count);
            IntBuffer statuses = stack.mallocInt(count * 2);
            for (int repeat = 0; repeat < repetitions; repeat++) {
                queue.kernels
                        .dispatch(stack, producer, write, null, new long[] { 1 })
                        .kernels
                        .dispatch(consumer, read, null, new long[] { 1 })
                        .buffers
                        .read(output, results)
                        .buffers
                        .read(status, statuses)
                        .execute();
                for (int i = 0; i < count * 2; i++) {
                    assertThat(statuses.get(i)).as("Pipe operation " + i).isEqualTo(0);
                }
                for (int i = 0; i < count; i++) {
                    assertThat(results.get(i)).as("Packet " + i).isEqualTo(i * 17 - 3);
                }
            }
        }
    }

}
