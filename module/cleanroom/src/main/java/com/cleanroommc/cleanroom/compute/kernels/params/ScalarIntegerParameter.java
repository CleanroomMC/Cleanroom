package com.cleanroommc.cleanroom.compute.kernels.params;

import org.lwjgl.opencl.CL10;

import static com.cleanroommc.cleanroom.compute.utils.ErrorUtils.handleKernelParamError;

record ScalarIntegerParameter(int value) implements KernelParameter {

    @Override
    public void bindParameter(long kernel, int index) {
        handleKernelParamError(CL10.clSetKernelArg1i(kernel, index, value), index, value);
    }

}
