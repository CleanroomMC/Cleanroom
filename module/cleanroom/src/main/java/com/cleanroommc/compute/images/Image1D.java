package com.cleanroommc.compute.images;

import com.cleanroommc.compute.buffers.BufferFlags;
import com.cleanroommc.kirino.gl.texture.GLTexture;
import com.cleanroommc.kirino.gl.texture.TextureType;
import com.google.common.base.Preconditions;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opencl.CL12;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;


/**
 * One-dimensional OpenCL image.
 * <p>Coordinates are represented by {@link Long}.</p>
 * @see Image
 */
public sealed class Image1D extends Image<Long> permits Image1DBuffer{

    /**
     * <p>Creates a one-dimensional OpenCL image.</p>
     * @param stack MemoryStack used for temporary native allocations.
     * @param memoryFlags Memory access flags.
     * @param size Width of the image.
     * @param mipMaps Number of mipmap levels.
     * @param channelType Image channel data type.
     * @param channelOrder Image channel order.
     * @param hostMemory Initial host memory, or null if no host data is supplied.
     * @see Image
     * @author EΣrie
     */
    public Image1D(MemoryStack stack,
                   BufferFlags memoryFlags,
                   final long size,
                   final int mipMaps,
                   final ChannelType channelType,
                   final ChannelOrder channelOrder,
                   @Nullable ByteBuffer hostMemory) {
        super(describe(stack, memoryFlags, CL12.CL_MEM_OBJECT_IMAGE1D, size, 0, 0, mipMaps, 0,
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
    public Image1D(GLTexture texture, BufferFlags memoryFlags, int mipLevel) {
        Preconditions.checkArgument(texture.type == TextureType.TEX_1D);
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
    public Image1D(GLTexture texture, BufferFlags memoryFlags) {
        this(texture, memoryFlags, 0);
    }


    /**
     * <p><i>Internal constructor</i></p>
     * @param workaround Arguments passed to the internal image constructor.
     * @see Image
     * @author EΣrie
     */
    protected Image1D(Workaround workaround) {
        super(workaround);
    }
}
