package com.cleanroommc.cleanroom.compute.kernels.params;

import com.cleanroommc.cleanroom.compute.pipes.Pipe;

import org.lwjgl.opencl.CL10;

import static com.cleanroommc.cleanroom.compute.utils.ErrorUtils.handleKernelParamError;

public record PipeParameter(Pipe pipe) implements KernelParameter {

    @Override
    public void bindParameter(long kernel, int index) {
        handleKernelParamError(CL10.clSetKernelArg1p(kernel, index, pipe.handle), index, pipe);
    }

}
