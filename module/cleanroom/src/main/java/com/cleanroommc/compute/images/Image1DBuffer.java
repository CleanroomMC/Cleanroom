package com.cleanroommc.compute.images;

import com.cleanroommc.compute.buffers.Buffer;
import com.cleanroommc.compute.buffers.BufferFlags;
import com.google.common.base.Preconditions;
import org.lwjgl.opencl.CL12;
import org.lwjgl.system.MemoryStack;


/**
 * One-dimensional OpenCL image which may be backed by an OpenCL buffer.
 * <p>Coordinates are represented by {@link Long}.</p>
 * @see Image
 */
public final class Image1DBuffer extends Image1D {

    /**
     * Buffer backing this image.
     */
    public final Buffer parent;

    /**
     * <p>Creates a one-dimensional OpenCL image backed by an OpenCL buffer.</p>
     * @param stack MemoryStack used for temporary native allocations.
     * @param memoryFlags Memory access flags.
     * @param size Width of the image.
     * @param buffer OpenCL buffer backing the image.
     * @param channelType Image channel data type.
     * @param channelOrder Image channel order.
     * @see Image
     * @author EΣrie
     */
    public Image1DBuffer(MemoryStack stack,
                         BufferFlags memoryFlags,
                         final long size,
                         final Buffer buffer,
                         final ChannelType channelType,
                         final ChannelOrder channelOrder) {
        super(describe(stack, memoryFlags, size, buffer, channelType, channelOrder));
        this.parent = buffer;
    }

    private static Workaround describe(MemoryStack stack, BufferFlags memoryFlags, long size, Buffer buffer,
                                       ChannelType channelType, ChannelOrder channelOrder) {
        Preconditions.checkArgument(!buffer.isGLObject(), "An image cannot be backed by a shared GL buffer.");
        Workaround workaround = describe(stack, memoryFlags, CL12.CL_MEM_OBJECT_IMAGE1D_BUFFER, size, 0, 0, 0, 0,
                channelType, channelOrder, null);
        workaround.descriptor().mem_object(buffer.handle);
        return workaround;
    }
}
