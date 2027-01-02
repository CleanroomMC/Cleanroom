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
 * Two-dimensional OpenCL image.
 * <p>Coordinates are represented by {@link Vector2L}.</p>
 * @see Image
 */
public final class Image2D extends Image<Vector2L> {

    /**
     * <p>Creates a two-dimensional OpenCL image.</p>
     * @param stack MemoryStack used for temporary native allocations.
     * @param memoryFlags Memory access flags.
     * @param width Width of the image.
     * @param height Height of the image.
     * @param mipmaps Number of mipmap levels.
     * @param channelType Image channel data type.
     * @param channelOrder Image channel order.
     * @param hostMemory Initial host memory, or null if no host data is supplied.
     * @see Image
     * @author EΣrie
     */
    public Image2D(MemoryStack stack,
                   BufferFlags memoryFlags,
                   final long width,
                   final long height,
                   final int mipmaps,
                   final ChannelType channelType,
                   final ChannelOrder channelOrder,
                   @Nullable ByteBuffer hostMemory) {
        super(describe(stack, memoryFlags, CL12.CL_MEM_OBJECT_IMAGE2D, width, height, 0, mipmaps, 0,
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
    public Image2D(GLTexture texture, BufferFlags memoryFlags, int mipLevel) {
        Preconditions.checkArgument(texture.type == TextureType.TEX_2D);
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
    public Image2D(GLTexture texture, BufferFlags memoryFlags) {
        this(texture, memoryFlags, 0);
    }
}
