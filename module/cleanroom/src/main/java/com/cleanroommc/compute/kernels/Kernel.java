package com.cleanroommc.compute.kernels;

import com.cleanroommc.compute.utils.ErrorUtils;
import com.cleanroommc.compute.Compute;
import com.cleanroommc.compute.Device;
import com.cleanroommc.compute.cmd.CommandQueue;
import com.cleanroommc.compute.cmd.Commands;
import com.cleanroommc.compute.errors.CompilationException;
import com.cleanroommc.compute.errors.ComputeException;
import com.cleanroommc.compute.kernels.params.*;
import com.cleanroommc.compute.types.OpenCLType;
import com.google.common.base.Preconditions;
import com.google.common.collect.ImmutableMap;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opencl.CL10;
import org.lwjgl.system.MemoryStack;

import java.util.stream.LongStream;

/**
 * Represents an OpenCL kernel, that is: a function that can be executed on a device such as a GPU.
 * @param kernel kernel pointer/handle
 * @param argumentCount number of arguments the compiled kernel takes
 * @param arguments Argument types the JSON file declares, by name. Empty if it declares none.
 * @param dimensionality Number of dimensions of the NDRange. 0 if it's a task.
 * @param requiresImages Is the OpenCL Image feature required?
 * @param requiresMipmaps Is the OpenCL Mipmapped Image feature required?
 * @param requiresPipes Is the OpenCL Pipe feature required?
 * @author EΣrie
 */
public record Kernel(long kernel, int argumentCount, ImmutableMap<String, OpenCLType> arguments, int dimensionality, boolean requiresImages, boolean requiresMipmaps, boolean requiresPipes) {
    /**
     * Create a kernel from metadata, calls {@link #createKernel(long, KernelMetadata)} internally.
     * @param program Handle of the OpenCL program
     * @param meta Kernel metadata
     * @author EΣrie
     */
    public Kernel(long program, KernelMetadata meta) {
        long kernel = createKernel(program, meta);
        this(kernel, argumentCount(kernel), meta.arguments == null ? ImmutableMap.of() : ImmutableMap.copyOf(meta.arguments), meta.dimensions,
            meta.parent.requirements.images, meta.parent.requirements.mipmaps, meta.parent.requirements.pipes);
    }

    /**
     * Create a kernel from metadata.
     * @param program Handle of the OpenCL program
     * @param meta Kernel metadata
     * @return Kernel handle
     * @throws CompilationException Program has not been compiled properly.
     * @throws ComputeException Kernel does not exist in the program, or the kernal has different definitions on different devices.
     * @throws NullPointerException Kernel name is null for the program.
     * @throws ComputeException Not enough resources available to create OpenCL kernel.
     * @author EΣrie
     */
    private static long createKernel(long program, KernelMetadata meta) {
        int[] err_codes = new int[1];
        long kernel = CL10.clCreateKernel(program, meta.kernelName, err_codes);
        ErrorUtils.check(err_codes[0], "clCreateKernel");
        return kernel;
    }

    /**
     * NDRange kernel invocation.
     * @param stack MemoryStack
     * @param commandQueue CommandQueue this will be queued on
     * @param device Device this will be executed on
     * @param arguments Kernel arguments
     * @param workGroupOffsets First global index in each dimension, or null to start at 0.
     * @param workGroupSizes Number of work items in each dimension. The driver picks the size of the work groups.
     * @param dependencies Events this depends on.
     * @return Event of the kernel invocation.
     * @author EΣrie
     * @throws NullPointerException If arguments or workGroupSizes is null.
     * @throws IllegalArgumentException If the kernel requires images, mipmaps, or pipes, but the device does not support them.
     * Also when the number of workGroupSizes is not equal to the number of dimensions of the NDRange.
     * @throws ComputeException If the kernel arguments, work group dimensions, work group size, or offsets are invalid.
     * @throws ComputeException Not enough resources available to invoke OpenCL kernel.
     */
    public long invoke(MemoryStack stack, CommandQueue commandQueue, long device,
                       final KernelParameterList arguments,
                       final long @Nullable [] workGroupOffsets,
                       final long [] workGroupSizes,
                       final CommandQueue.Event... dependencies) {
        Preconditions.checkNotNull(workGroupSizes);
        Preconditions.checkArgument(dimensionality > 0 && workGroupSizes.length == dimensionality, "Wrong NDRange dimensions.");
        Preconditions.checkArgument(workGroupOffsets == null || workGroupOffsets.length == dimensionality, "Wrong number of offsets.");
        checkDevice(device);
        // Arguments belong to the kernel object, so another thread must not bind its own before this is enqueued
        synchronized (this) {
            arguments.bindAllParameters(this);
            return Commands.enqueue(stack, commandQueue, "clEnqueueNDRangeKernel", glObjects(arguments), null, dependencies,
                    (frame, waitList, event) -> CL10.clEnqueueNDRangeKernel(commandQueue.commandQueue, kernel, dimensionality,
                            workGroupOffsets == null ? null : frame.pointers(workGroupOffsets), frame.pointers(workGroupSizes),
                            null, waitList, event));
        }
    }

    /**
     * Invokes the kernel as a task.
     * @param stack MemoryStack
     * @param commandQueue CommandQueue this will be queued on.
     * @param device Device this will be executed on.
     * @param arguments Kernel arguments.
     * @param dependencies Events this depends on.
     * @return Event of the kernel invocation.
     * @throws NullPointerException If arguments are null.
     * @throws IllegalStateException If the kernel is not a task.
     * @throws IllegalArgumentException If the kernel requires images, mipmaps, or pipes, but the device does not support them.
     * @throws ComputeException If the kernel arguments are invalid.
     * @throws ComputeException Not enough resources available to invoke OpenCL kernel.
     */
    public long invoke(MemoryStack stack, CommandQueue commandQueue, long device,
                       final KernelParameterList arguments,
                       final CommandQueue.Event... dependencies) {
        Preconditions.checkState(dimensionality == 0, "Not a task.");
        checkDevice(device);
        synchronized (this) {
            arguments.bindAllParameters(this);
            return Commands.enqueue(stack, commandQueue, "clEnqueueTask", glObjects(arguments), null, dependencies,
                    (frame, waitList, event) -> CL10.clEnqueueTask(commandQueue.commandQueue, kernel, waitList, event));
        }
    }

    private static int argumentCount(long kernel) {
        int[] count = new int[1];
        ErrorUtils.check(CL10.clGetKernelInfo(kernel, CL10.CL_KERNEL_NUM_ARGS, count, null), "clGetKernelInfo");
        return count[0];
    }

    private void checkDevice(long device) {
        Device dev = Compute.instance().getDevice(device);
        Preconditions.checkArgument(!requiresImages || dev.supportsImages(), "Device does not support images.");
        Preconditions.checkArgument(!requiresMipmaps || dev.supportsMipmaps(), "Device does not support mipmaps.");
        Preconditions.checkArgument(!requiresPipes || dev.supportsPipes(), "Device does not support pipes.");
    }

    private static long[] glObjects(KernelParameterList parameters) {
        LongStream.Builder handles = LongStream.builder();
        parameters.forEach(parameter -> {
            if (parameter instanceof BufferParameter buffer && buffer.buffer().isGLObject())
                handles.add(buffer.buffer().handle);
            else if (parameter instanceof ImageParameter<?> image && image.image().isGLTexture())
                handles.add(image.image().handle);
        });
        return handles.build().distinct().toArray();
    }
}
