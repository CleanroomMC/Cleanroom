package com.cleanroommc.cleanroom.compute.kernels.params;

import com.google.common.base.Preconditions;

import org.lwjgl.opencl.CL10;

import java.util.Arrays;

import static com.cleanroommc.cleanroom.compute.utils.ErrorUtils.handleKernelParamError;

/**
 * Represents a parameter that is an array of doubles.
 *
 * @param values The values to pass to the kernel.
 * @apiNote The only types supported by this OpenCL function are: double, double2, double3, double4, double8, and double16.
 * @author EΣrie
 */
record ArrayDoubleParameter(double... values) implements KernelParameter {

    public ArrayDoubleParameter {
        Preconditions.checkArgument((values.length > 0 && values.length < 5)
                        || values.length == 8
                        || values.length == 16,
                "The only types supported by this OpenCL function are: double, double2, double3, double4, double8 "
                        + "and double16.");
        if (values.length == 3) {
            values = Arrays.copyOf(values, 4);
        }
    }

    @Override
    public void bindParameter(long kernel, int index) {
        handleKernelParamError(CL10.clSetKernelArg(kernel, index, values), index, values);
    }

}
