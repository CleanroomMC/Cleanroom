package com.cleanroommc.cleanroom.compute.kernels.params;

import com.google.common.base.Preconditions;

import org.lwjgl.opencl.CL10;
import org.lwjgl.system.MemoryStack;

import java.nio.FloatBuffer;

import static com.cleanroommc.cleanroom.compute.utils.ErrorUtils.handleKernelParamError;

/**
 * Represents a parameter that is a float buffer.
 *
 * @param value The float buffer to pass to the kernel.
 * @apiNote The only types supported by this OpenCL function are: float, float2, float3, float4, float8, and float16.
 * @author EΣrie
 */
record BufferFloatParameter(FloatBuffer value) implements KernelParameter {

    public BufferFloatParameter {
        Preconditions.checkArgument((value.remaining() > 0 && value.remaining() < 5)
                        || value.remaining() == 8
                        || value.remaining() == 16,
                "The only types supported this by OpenCL function are: float, float2, float3, float4, float8, and "
                        + "float16.");
    }

    @Override
    public void bindParameter(long kernel, int index) {
        // OpenCL takes three-component vectors as four
        try (MemoryStack stack = MemoryStack.stackPush()) {
            FloatBuffer copy = stack.mallocFloat(value.remaining() == 3 ? 4 : value.remaining());
            copy.put(0, value, value.position(), value.remaining());
            handleKernelParamError(CL10.clSetKernelArg(kernel, index, copy), index, value);
        }
    }

}
