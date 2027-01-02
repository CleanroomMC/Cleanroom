package com.cleanroommc.cleanroom.compute.kernels.params;

import com.google.common.base.Preconditions;

import org.lwjgl.opencl.CL10;

import java.util.Arrays;

import static com.cleanroommc.cleanroom.compute.utils.ErrorUtils.handleKernelParamError;

/**
 * Represents a parameter that is an array of ints.
 *
 * @param values The values to pass to the kernel.
 * @apiNote The only types supported by this OpenCL function are: int, int2, int3, int4, int8, int16, and their unsigned variants.
 * @author EΣrie
 */
record ArrayIntParameter(int... values) implements KernelParameter {

    public ArrayIntParameter {
        Preconditions.checkArgument((values.length > 0 && values.length < 5)
                        || values.length == 8
                        || values.length == 16,
                "The only types supported by this OpenCL function are: int, int2, int3, int4, int8, int16, and their "
                        + "unsigned variants.");
        if (values.length == 3) {
            values = Arrays.copyOf(values, 4);
        }
    }

    @Override
    public void bindParameter(long kernel, int index) {
        handleKernelParamError(CL10.clSetKernelArg(kernel, index, values), index, values);
    }

}
