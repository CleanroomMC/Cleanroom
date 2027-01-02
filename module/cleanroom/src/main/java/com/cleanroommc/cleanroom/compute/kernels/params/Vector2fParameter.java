package com.cleanroommc.cleanroom.compute.kernels.params;

import org.joml.Vector2f;

import org.lwjgl.opencl.CL10;

import static com.cleanroommc.cleanroom.compute.utils.ErrorUtils.handleKernelParamError;

record Vector2fParameter(float x, float y) implements KernelParameter {

    @Override
    public void bindParameter(long kernel, int index) {
        handleKernelParamError(CL10.clSetKernelArg2f(kernel, index, x, y), index, new Vector2f(x, y));
    }

}
