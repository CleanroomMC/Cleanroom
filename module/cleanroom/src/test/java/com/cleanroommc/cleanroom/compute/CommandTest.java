package com.cleanroommc.cleanroom.compute;

import com.cleanroommc.cleanroom.compute.buffers.Buffer;
import com.cleanroommc.cleanroom.compute.buffers.BufferFlags;
import com.cleanroommc.cleanroom.compute.cmd.CommandQueue;
import com.cleanroommc.cleanroom.compute.errors.ComputeException;
import com.cleanroommc.cleanroom.compute.images.ChannelOrder;
import com.cleanroommc.cleanroom.compute.images.ChannelType;
import com.cleanroommc.cleanroom.compute.images.Image2D;
import com.cleanroommc.cleanroom.compute.kernels.Kernel;
import com.cleanroommc.cleanroom.compute.kernels.params.KernelParameterList;

import org.joml.Vector2L;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.common.registry.ForgeTestRunner;
import org.lwjgl.BufferUtils;
import org.lwjgl.system.MemoryStack;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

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
                assertThat(write.isClosed()).isFalse();
            }
            assertThat(new int[] { first[0], second[0] }).isEqualTo(new int[] { 7, 7 });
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
        assertThat(result[0]).isEqualTo(1);
        assertThat(result[items - 1]).isEqualTo(1);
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
            ComputeException failure = catchThrowableOfType(ComputeException.class, () -> queue.kernels.dispatch(stack,
                            broken, parameters, null, new long[] { 1, 1, 1, 1 }));
            assertThat(failure.status()).isEqualTo(-53); // CL_INVALID_WORK_DIMENSION
            assertThat(stack.getPointer()).isEqualTo(pointer);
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
            assertThatThrownBy(() -> queue.images.read(stack, image, origin, size, 128, 0, small,
                    true)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new Image2D(stack, BufferFlags.READ_WRITE, 4, 4, 0, ChannelType.FLOAT,
                    ChannelOrder.RGBA, stack.malloc(4 * 16))).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new Buffer(IntBuffer.allocate(4),
                    BufferFlags.READ_WRITE)).isInstanceOf(IllegalArgumentException.class);
        }
        queue.close();
    }

}
