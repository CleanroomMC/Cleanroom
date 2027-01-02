package com.cleanroommc.cleanroom.compute.kernels.params;

import org.joml.Vector4i;

import org.lwjgl.opencl.CL10;

import static com.cleanroommc.cleanroom.compute.utils.ErrorUtils.handleKernelParamError;

record Vector4sParameter(short x, short y, short z, short w) implements KernelParameter {

    @Override
    public void bindParameter(long kernel, int index) {
        handleKernelParamError(CL10.clSetKernelArg4s(kernel, index, x, y, z, w), index, new Vector4i(x, y, z, w));
    }

}
