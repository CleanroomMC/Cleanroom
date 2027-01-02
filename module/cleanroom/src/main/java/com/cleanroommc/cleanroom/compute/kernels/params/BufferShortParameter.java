package com.cleanroommc.cleanroom.compute.kernels.params;

import com.google.common.base.Preconditions;

import org.lwjgl.opencl.CL10;
import org.lwjgl.system.MemoryStack;

import java.nio.ShortBuffer;

import static com.cleanroommc.cleanroom.compute.utils.ErrorUtils.handleKernelParamError;

/**
 * Represents a parameter that is a buffer of shorts.
 *
 * @param value The buffer of shorts to pass to the kernel.
 * @apiNote The only types supported by this OpenCL function are: short, short2, short3, short4, short8, short16, and their unsigned variants.
 * @author EΣrie
 */
record BufferShortParameter(ShortBuffer value) implements KernelParameter {

    public BufferShortParameter {
        Preconditions.checkArgument((value.remaining() > 0 && value.remaining() < 5)
                        || value.remaining() == 8
                        || value.remaining() == 16,
                "The only types supported this by OpenCL function are: short, short2, short3, short4, short8, "
                        + "short16, and their unsigned variants.");
    }

    @Override
    public void bindParameter(long kernel, int index) {
        // OpenCL takes three-component vectors as four
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ShortBuffer copy = stack.mallocShort(value.remaining() == 3 ? 4 : value.remaining());
            copy.put(0, value, value.position(), value.remaining());
            handleKernelParamError(CL10.clSetKernelArg(kernel, index, copy), index, value);
        }
    }

}
