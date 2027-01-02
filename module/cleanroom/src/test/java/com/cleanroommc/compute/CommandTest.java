package com.cleanroommc.compute;

import com.cleanroommc.compute.buffers.Buffer;
import com.cleanroommc.compute.buffers.BufferFlags;
import com.cleanroommc.compute.cmd.CommandQueue;
import com.cleanroommc.compute.errors.ComputeException;
import com.cleanroommc.compute.images.ChannelOrder;
import com.cleanroommc.compute.images.ChannelType;
import com.cleanroommc.compute.images.Image2D;
import com.cleanroommc.compute.kernels.Kernel;
import com.cleanroommc.compute.kernels.params.KernelParameterList;

import org.joml.Vector2L;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.common.registry.ForgeTestRunner;
import org.lwjgl.BufferUtils;
import org.lwjgl.system.MemoryStack;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

@ForgeTestRunner.Isolated
@ExtendWith(OpenCLTest.class)
class CommandTest {

    private static Kernel kernel() {
        ResourceLocation location = new ResourceLocation("cleanroom", "program");
        Compute.instance().registerProgram(location);
        Compute.instance().compilePrograms();
        return Compute.instance().programs.get(location).kernel("test");
    }

    @Test
    void dependencyStaysUsable() {
        CommandQueue queue = Compute.instance().queueDispatch.dispatch("dependency");
        try (Buffer buffer = new Buffer(4, BufferFlags.READ_WRITE)) {
            int[] first = new int[1];
            int[] second = new int[1];
            try (CommandQueue.Event write = queue.buffers.write(buffer, new int[] { 7 })) {
                queue.buffers.read(buffer, first, write).execute();
                queue.buffers.read(buffer, second, write).execute();
                assertFalse(write.isClosed());
            }
            assertArrayEquals(new int[] { 7, 7 }, new int[] { first[0], second[0] });
        }
        queue.close();
    }

    @Test
    void dispatchesMoreItemsThanOneWorkGroupHolds() {
        CommandQueue queue = Compute.instance().queueDispatch.dispatch("large");
        int items = 1 << 20;
        float[] result = new float[items];
        try (Buffer buffer = new Buffer((long) items * Float.BYTES, BufferFlags.READ_WRITE)) {
            KernelParameterList parameters = new KernelParameterList(kernel());
            parameters.add(buffer);
            queue.buffers
                    .write(buffer, new float[items])
                    .kernels
                    .dispatch(kernel(), parameters, null, new long[] { items })
                    .buffers
                    .read(buffer, result)
                    .execute();
        }
        assertEquals(1, result[0]);
        assertEquals(1, result[items - 1]);
        queue.close();
    }

    @Test
    void failedCommandReportsItsStatus() {
        CommandQueue queue = Compute.instance().queueDispatch.dispatch("failure");
        Kernel kernel = kernel();
        try (Buffer buffer = new Buffer(4, BufferFlags.READ_WRITE); MemoryStack stack = MemoryStack.stackPush()) {
            KernelParameterList parameters = new KernelParameterList(kernel);
            parameters.add(buffer);
            int pointer = stack.getPointer();
            Kernel broken = new Kernel(kernel.kernel(), kernel.argumentCount(), kernel.arguments(), 4, false, false,
                    false);
            ComputeException failure = assertThrows(ComputeException.class, () -> queue.kernels.dispatch(stack, broken,
                            parameters, null, new long[] { 1, 1, 1, 1 }));
            assertEquals(-53, failure.status()); // CL_INVALID_WORK_DIMENSION
            assertEquals(pointer, stack.getPointer());
        }
        queue.close();
    }

    @Test
    void rejectsHostMemoryTheDriverWouldOverrun() {
        CommandQueue queue = Compute.instance().queueDispatch.dispatch("host");
        Vector2L origin = new Vector2L(0, 0);
        Vector2L size = new Vector2L(4, 4);
        try (MemoryStack stack = MemoryStack.stackPush(); Image2D image = new Image2D(stack, BufferFlags.READ_WRITE, 4,
                4, 0, ChannelType.FLOAT, ChannelOrder.RGBA, null); Buffer buffer = new Buffer(64,
                BufferFlags.READ_WRITE)) {
            // Rows are padded to 128 bytes, so four of them need 3 * 128 + 64
            FloatBuffer exact = BufferUtils.createFloatBuffer((3 * 128 + 64) / Float.BYTES);
            queue.images.read(stack, image, origin, size, 128, 0, exact, true).execute();
            FloatBuffer small = exact.slice(0, exact.capacity() - 1);
            assertThrows(IllegalArgumentException.class, () -> queue.images.read(stack, image, origin, size, 128, 0,
                            small, true));
            assertThrows(IllegalArgumentException.class, () -> new Image2D(stack, BufferFlags.READ_WRITE, 4, 4, 0,
                            ChannelType.FLOAT, ChannelOrder.RGBA, stack.malloc(4 * 16)));
            assertThrows(IllegalArgumentException.class, () -> new Buffer(IntBuffer.allocate(4),
                            BufferFlags.READ_WRITE));
        }
        queue.close();
    }

}
