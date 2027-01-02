package com.cleanroommc.cleanroom.compute.kernels.params;

import org.joml.Vector2i;

import org.lwjgl.opencl.CL10;

import static com.cleanroommc.cleanroom.compute.utils.ErrorUtils.handleKernelParamError;

record Vector2bParameter(byte x, byte y) implements KernelParameter {

    @Override
    public void bindParameter(long kernel, int index) {
        handleKernelParamError(CL10.clSetKernelArg2b(kernel, index, x, y), index, new Vector2i(x, y));
    }

}
