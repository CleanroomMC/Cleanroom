package com.cleanroommc.cleanroom.compute.kernels.params;

import org.joml.Vector2i;

import org.lwjgl.opencl.CL10;

import static com.cleanroommc.cleanroom.compute.utils.ErrorUtils.handleKernelParamError;

record Vector2sParameter(short x, short y) implements KernelParameter {

    @Override
    public void bindParameter(long kernel, int index) {
        handleKernelParamError(CL10.clSetKernelArg2s(kernel, index, x, y), index, new Vector2i(x, y));
    }

}
