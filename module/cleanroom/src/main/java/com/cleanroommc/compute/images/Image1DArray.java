package com.cleanroommc.compute.images;

import com.cleanroommc.compute.buffers.BufferFlags;
import com.cleanroommc.kirino.gl.texture.GLTexture;
import com.cleanroommc.kirino.gl.texture.TextureType;
import com.google.common.base.Preconditions;
import org.joml.Vector2L;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opencl.CL12;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;


/**
 * One-dimensional OpenCL image array.
 * <p>Coordinates are represented by {@link Vector2L}.</p>
 * @see Image
 */
public final class Image1DArray extends Image<Vector2L> {
    /**
     * <p>Creates a one-dimensional OpenCL image array.</p>
     * @param stack MemoryStack used for temporary native allocations.
     * @param memoryFlags Memory access flags.
     * @param size Width of the image.
     * @param mipMaps Number of mipmap levels.
     * @param arraySize Number of images in the array.
     * @param channelType Image channel data type.
     * @param channelOrder Image channel order.
     * @param hostMemory Initial host memory, or null if no host data is supplied.
     * @see Image
     * @author EΣrie
     */
    public Image1DArray(MemoryStack stack,
                        BufferFlags memoryFlags,
                        final long size,
                        final int mipMaps,
                        final long arraySize,
                        final ChannelType channelType,
                        final ChannelOrder channelOrder,
                        @Nullable ByteBuffer hostMemory) {
        super(describe(stack, memoryFlags, CL12.CL_MEM_OBJECT_IMAGE1D_ARRAY, size, 0, 0, mipMaps, arraySize,
                channelType, channelOrder, hostMemory));
    }

    /**
     * <p>Creates an OpenCL image from an OpenGL texture.</p>
     * @param texture OpenGL texture to share with OpenCL.
     * @param memoryFlags Memory access flags.
     * @param mipLevel Mipmap level of the OpenGL texture.
     * @see Image#Image(GLTexture, BufferFlags, int)
     * @author EΣrie
     */
    public Image1DArray(GLTexture texture, BufferFlags memoryFlags, int mipLevel) {
        Preconditions.checkArgument(texture.type == TextureType.TEX_1D_ARRAY);
        super(texture, memoryFlags, mipLevel);
    }

    /**
     * <p>Creates an OpenCL image from an OpenGL texture.</p>
     * @param texture OpenGL texture to share with OpenCL.
     * @param memoryFlags Memory access flags.
     * @see Image#Image(GLTexture, BufferFlags, int)
     * @apiNote Uses mipmap level 0.
     * @author EΣrie
     */
    public Image1DArray(GLTexture texture, BufferFlags memoryFlags) {
        this(texture, memoryFlags, 0);
    }
}
