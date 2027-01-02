package com.cleanroommc.cleanroom.compute.images;

import com.cleanroommc.cleanroom.compute.Compute;
import com.cleanroommc.cleanroom.compute.buffers.BufferFlags;
import com.cleanroommc.cleanroom.compute.cmd.CommandQueue;
import com.cleanroommc.cleanroom.compute.cmd.Commands;
import com.cleanroommc.cleanroom.compute.smrtptr.GarbageCollector;
import com.cleanroommc.cleanroom.compute.smrtptr.SmartPointer;
import com.cleanroommc.cleanroom.compute.utils.ErrorUtils;
import com.cleanroommc.kirino.gl.texture.GLTexture;

import com.google.common.base.Preconditions;
import org.joml.Vector2L;
import org.joml.Vector3L;
import org.jspecify.annotations.Nullable;

import org.lwjgl.PointerBuffer;
import org.lwjgl.opencl.CL10;
import org.lwjgl.opencl.CL12;
import org.lwjgl.opencl.CL12GL;
import org.lwjgl.opencl.CLImageDesc;
import org.lwjgl.opencl.CLImageFormat;
import org.lwjgl.system.MemoryStack;

import java.lang.ref.Cleaner;
import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import java.util.Arrays;
import java.util.stream.LongStream;

/**
 * Superclass for all Images.
 *
 * @param <C> Coordinate type. Defines how many dimensions an image has.
 */
public abstract sealed class Image<C> extends SmartPointer permits Image1D, Image1DArray, Image2D, Image2DArray,
        Image3D {

    /**
     * OpenCL Pointer
     */
    public final long handle;
    /**
     * How many images in an array. 0 if not an array.
     */
    public final long length;
    public final int mipmaps;
    /**
     * GL Texture this is shared with if any. Otherwise, null.
     */
    public final @Nullable GLTexture texture;
    /**
     * Image size, filled with ones to match.
     */
    protected final Vector3L size;

    private final Cleaner.Cleanable cleanable;
    private final long elementSize;

    /**
     * <p><i>Internal constructor</i></p>
     * <p>Creates a new OpenCL image.</p>
     *
     * @param stack MemoryStack used for temporary native allocations.
     * @param memoryFlags memory access flags
     * @param format image format
     * @param descriptor image descriptor
     * @param hostMemory host memory buffer (nullable)
     * @author EΣrie
     */
    private Image(MemoryStack stack, BufferFlags memoryFlags, CLImageFormat format, CLImageDesc descriptor,
            @Nullable ByteBuffer hostMemory) {
        super();
        Preconditions.checkState(Compute.instance().supportsImages, "Images are not supported.");
        Preconditions.checkState(!(descriptor.num_mip_levels() > 0) || Compute.instance().supportsMipmaps,
                "Mipmaps are not supported.");
        Preconditions.checkNotNull(stack);
        Preconditions.checkNotNull(memoryFlags);
        Preconditions.checkNotNull(format);
        Preconditions.checkNotNull(descriptor);

        this.mipmaps = descriptor.num_mip_levels();
        IntBuffer err = stack.mallocInt(1);
        this.handle = CL12.clCreateImage(Compute.instance().context,
                memoryFlags.flags | (hostMemory != null ? CL10.CL_MEM_COPY_HOST_PTR : 0), format, descriptor,
                hostMemory, err);
        ErrorUtils.check(err.get(0), "clCreateImage");
        this.texture = null;

        final long tmp = handle;

        this.cleanable = GarbageCollector.INSTANCE.cleaner.register(this, () -> CL12.clReleaseMemObject(tmp));
        this.size = new Vector3L().set(Math.max(1, query(CL10.CL_IMAGE_WIDTH)), Math.max(1,
                        query(CL10.CL_IMAGE_HEIGHT)),
                Math.max(1, query(CL10.CL_IMAGE_DEPTH)));
        this.length = query(CL12.CL_IMAGE_ARRAY_SIZE);
        this.elementSize = query(CL10.CL_IMAGE_ELEMENT_SIZE);
    }

    /**
     * <p><i>Internal constructor</i></p>
     *
     * @param workaround all arguments to {@link Image#Image(MemoryStack, BufferFlags, CLImageFormat, CLImageDesc, ByteBuffer)}.
     * @apiNote workaround for a problem with Java
     * @author EΣrie
     */
    protected Image(Workaround workaround) {
        this(workaround.stack(), workaround.memoryFlags(), workaround.format(), workaround.descriptor(),
                workaround.hostMemory());
    }

    /**
     * Create an image from an OpenGL Image
     *
     * @param texture the OpenGL image.
     * @param memoryFlags memory access flags.
     * @param mipLevel number of mipmaps if any, otherwise 0.
     * @author EΣrie
     */
    public Image(GLTexture texture, BufferFlags memoryFlags, int mipLevel) {
        super();
        Preconditions.checkState(Compute.instance().supportsImages, "Images are not supported.");
        Preconditions.checkState(!(mipLevel > 0) || Compute.instance().supportsMipmaps, "Mipmaps are not supported.");
        Preconditions.checkNotNull(texture);
        Preconditions.checkState(Compute.instance().glSharing, "OpenCL does not share the OpenGL context.");
        Preconditions.checkNotNull(memoryFlags);
        Preconditions.checkArgument(memoryFlags.ordinal() < 3, "Flag %s is not allowed for GL buffers.", memoryFlags);

        this.texture = texture;
        this.mipmaps = 0; // The selected GL level is exposed as a single OpenCL image.

        int[] err = new int[1];

        this.handle = CL12GL.clCreateFromGLTexture(Compute.instance().context, memoryFlags.flags, texture.type.glValue,
                mipLevel, texture.textureID, err);

        ErrorUtils.check(err[0], "clCreateFromGLTexture");

        final long tmp = handle;

        this.cleanable = GarbageCollector.INSTANCE.cleaner.register(this, () -> CL12.clReleaseMemObject(tmp));
        this.size = new Vector3L().set(Math.max(1, query(CL10.CL_IMAGE_WIDTH)), Math.max(1,
                        query(CL10.CL_IMAGE_HEIGHT)),
                Math.max(1, query(CL10.CL_IMAGE_DEPTH)));
        this.length = query(CL12.CL_IMAGE_ARRAY_SIZE);
        this.elementSize = query(CL10.CL_IMAGE_ELEMENT_SIZE);
    }

    static Workaround describe(MemoryStack stack, BufferFlags memoryFlags, int type, long width, long height,
            long depth, int mipmaps, long arraySize, ChannelType channelType, ChannelOrder channelOrder,
            @Nullable ByteBuffer hostMemory) {
        if (hostMemory != null) {
            ErrorUtils.requireDirect(hostMemory);
            long required = Math.multiplyExact(Math.multiplyExact(width * channelType.sizeof(channelOrder), Math.max(1,
                                    height)),
                    Math.multiplyExact(Math.max(1, depth), Math.max(1, arraySize)));
            Preconditions.checkArgument(hostMemory.remaining() >= required,
                    "The image needs %s bytes of host memory, got %s.", required, hostMemory.remaining());
        }
        CLImageFormat format = CLImageFormat.calloc(stack)
                .image_channel_data_type(channelType.type)
                .image_channel_order(channelOrder.order);
        CLImageDesc descriptor = CLImageDesc.calloc(stack)
                .image_type(type)
                .image_width(width)
                .image_height(height)
                .image_depth(depth)
                .image_array_size(arraySize)
                .num_mip_levels(mipmaps);
        return new Workaround(stack, memoryFlags, format, descriptor, hostMemory);
    }

    private static PointerBuffer origin(MemoryStack stack, Object from, int mipmap) {
        long[] origin = Arrays.copyOf(components(from, 0), 4);
        origin[switch (from) {
            case Long ignored -> 1;
            case Vector2L ignored -> 2;
            default -> 3;
        }] = mipmap;
        return stack.pointers(origin);
    }

    private static long[] components(Object vector, long filler) {
        return switch (vector) {
            case Long x -> new long[] { x, filler, filler };
            case Vector2L xy -> new long[] { xy.x, xy.y, filler };
            case Vector3L xyz -> new long[] { xyz.x, xyz.y, xyz.z };
            default -> throw new IllegalArgumentException("Not an image coordinate: " + vector);
        };
    }

    /**
     * @return width
     * @author EΣrie
     */
    public final long width() {
        return this.size.x;
    }

    /**
     * @return height
     * @apiNote only in {@link Image1DArray}, {@link Image2D}, {@link Image2DArray} and {@link Image3D}.
     * @author EΣrie
     */
    public final long height() {
        return this.size.y;
    }

    /**
     * @return depth
     * @apiNote only in {@link Image2DArray} and {@link Image3D}.
     * @author EΣrie
     */
    public final long depth() {
        return this.size.z;
    }

    /**
     * <p>Fill a region of an OpenCL image with a colour.</p>
     *
     * @param stack MemoryStack used for temporary native allocations.
     * @param commandQueue The fill operation will be enqueued on this {@link CommandQueue}.
     * @param color Colour used to fill the image region.
     * @param from Origin of the image region.
     * @param size Size of the image region.
     * @param mipmap Mipmap level of the image.
     * @param dependencies Additional events this operation depends on.
     * @param <B> Type of NIO buffer.
     * @return Event of the operation.
     * @see com.cleanroommc.cleanroom.compute.cmd.ImageCommands#fill(MemoryStack, Image, Buffer, Object, Object, int, CommandQueue.Event...)
     * @author EΣrie
     */
    public final <B extends java.nio.Buffer> long fill(MemoryStack stack, CommandQueue commandQueue, B color, C from,
            C size, int mipmap, CommandQueue.Event... dependencies) {
        return fillRegion(stack, commandQueue, color, from, size, mipmap, dependencies);
    }

    /**
     * <p>Fill a region of an OpenCL image with a colour.</p>
     *
     * @param stack MemoryStack used for temporary native allocations.
     * @param commandQueue The fill operation will be enqueued on this {@link CommandQueue}.
     * @param color Colour used to fill the image region.
     * @param from Origin of the image region.
     * @param size Size of the image region.
     * @param mipmap Mipmap level of the image.
     * @param dependencies Additional events this operation depends on.
     * @return Event of the operation.
     * @see com.cleanroommc.cleanroom.compute.cmd.ImageCommands#fill(MemoryStack, Image, int[], Object, Object, int, CommandQueue.Event...)
     * @author EΣrie
     */
    public final long fill(MemoryStack stack, CommandQueue commandQueue, int[] color, C from, C size, int mipmap,
            CommandQueue.Event... dependencies) {
        return fillRegion(stack, commandQueue, color, from, size, mipmap, dependencies);
    }

    /**
     * <p>Fill a region of an OpenCL image with a colour.</p>
     *
     * @param stack MemoryStack used for temporary native allocations.
     * @param commandQueue The fill operation will be enqueued on this {@link CommandQueue}.
     * @param color Colour used to fill the image region.
     * @param from Origin of the image region.
     * @param size Size of the image region.
     * @param mipmap Mipmap level of the image.
     * @param dependencies Additional events this operation depends on.
     * @return Event of the operation.
     * @see com.cleanroommc.cleanroom.compute.cmd.ImageCommands#fill(MemoryStack, Image, float[], Object, Object, int, CommandQueue.Event...)
     * @author EΣrie
     */
    public final long fill(MemoryStack stack, CommandQueue commandQueue, float[] color, C from, C size, int mipmap,
            CommandQueue.Event... dependencies) {
        return fillRegion(stack, commandQueue, color, from, size, mipmap, dependencies);
    }

    /**
     * <p>Fill a region of an OpenCL image with a colour.</p>
     *
     * @param stack MemoryStack used for temporary native allocations.
     * @param commandQueue The fill operation will be enqueued on this {@link CommandQueue}.
     * @param color Colour used to fill the image region.
     * @param from Origin of the image region.
     * @param size Size of the image region.
     * @param dependencies Additional events this operation depends on.
     * @param <B> Type of NIO buffer.
     * @return Event of the operation.
     * @see com.cleanroommc.cleanroom.compute.cmd.ImageCommands#fill(MemoryStack, Image, Buffer, Object, Object, CommandQueue.Event...)
     * @apiNote Mipmap is always zero as this is a function for non-mipmapped images.
     * @author EΣrie
     */
    public final <B extends java.nio.Buffer> long fill(MemoryStack stack, CommandQueue commandQueue, B color, C from,
            C size, CommandQueue.Event... dependencies) {
        return this.fill(stack, commandQueue, color, from, size, 0, dependencies);
    }

    /**
     * <p>Fill a region of an OpenCL image with a colour.</p>
     *
     * @param stack MemoryStack used for temporary native allocations.
     * @param commandQueue The fill operation will be enqueued on this {@link CommandQueue}.
     * @param color Colour used to fill the image region.
     * @param from Origin of the image region.
     * @param size Size of the image region.
     * @param dependencies Additional events this operation depends on.
     * @return Event of the operation.
     * @see com.cleanroommc.cleanroom.compute.cmd.ImageCommands#fill(MemoryStack, Image, int[], Object, Object, CommandQueue.Event...)
     * @apiNote Mipmap is always zero as this is a function for non-mipmapped images.
     * @author EΣrie
     */
    public final long fill(MemoryStack stack, CommandQueue commandQueue, int[] color, C from, C size,
            CommandQueue.Event... dependencies) {
        return this.fill(stack, commandQueue, color, from, size, 0, dependencies);
    }

    /**
     * <p>Fill a region of an OpenCL image with a colour.</p>
     *
     * @param stack MemoryStack used for temporary native allocations.
     * @param commandQueue The fill operation will be enqueued on this {@link CommandQueue}.
     * @param color Colour used to fill the image region.
     * @param from Origin of the image region.
     * @param size Size of the image region.
     * @param dependencies Additional events this operation depends on.
     * @return Event of the operation.
     * @see com.cleanroommc.cleanroom.compute.cmd.ImageCommands#fill(MemoryStack, Image, float[], Object, Object, CommandQueue.Event...)
     * @apiNote Mipmap is always zero as this is a function for non-mipmapped images.
     * @author EΣrie
     */
    public final long fill(MemoryStack stack, CommandQueue commandQueue, float[] color, C from, C size,
            CommandQueue.Event... dependencies) {
        return this.fill(stack, commandQueue, color, from, size, 0, dependencies);
    }

    /**
     * <p>Copy a region from one OpenCL image to another.</p>
     *
     * @param stack MemoryStack used for temporary native allocations.
     * @param commandQueue The copy operation will be enqueued on this {@link CommandQueue}.
     * @param destination Destination image.
     * @param from Origin of the image region.
     * @param fromMipmap Mipmap level of the source image.
     * @param to Origin in the destination image.
     * @param toMipmap Mipmap level of the destination image.
     * @param size Size of the image region.
     * @param dependencies Additional events this operation depends on.
     * @param <C2> Destination image coordinate type.
     * @return Event of the operation.
     * @see com.cleanroommc.cleanroom.compute.cmd.ImageCommands#copy(MemoryStack, Image, Image, Object, int, Object, int, Object, CommandQueue.Event...)
     * @author EΣrie
     */
    public final <C2> long copy(MemoryStack stack, CommandQueue commandQueue, Image<C2> destination, C from,
            int fromMipmap, C2 to, int toMipmap, C2 size, CommandQueue.Event... dependencies) {
        return copyRegion(stack, commandQueue, destination, from, fromMipmap, to, toMipmap, size, dependencies);
    }

    /**
     * <p>Copy a region from one OpenCL image to another.</p>
     *
     * @param stack MemoryStack used for temporary native allocations.
     * @param commandQueue The copy operation will be enqueued on this {@link CommandQueue}.
     * @param destination Destination image.
     * @param from Origin of the image region.
     * @param to Origin in the destination image.
     * @param toMipmap Mipmap level of the destination image.
     * @param size Size of the image region.
     * @param dependencies Additional events this operation depends on.
     * @param <C2> Destination image coordinate type.
     * @return Event of the operation.
     * @see com.cleanroommc.cleanroom.compute.cmd.ImageCommands#copy(MemoryStack, Image, Image, Object, int, Object, int, Object, CommandQueue.Event...)
     * @author EΣrie
     * @apiNote Treated as copying from mipmap 0.
     */
    public final <C2> long copy(MemoryStack stack, CommandQueue commandQueue, Image<C2> destination, C from, C2 to,
            int toMipmap, C2 size, CommandQueue.Event... dependencies) {
        return this.copy(stack, commandQueue, destination, from, 0, to, toMipmap, size, dependencies);
    }

    /**
     * <p>Copy a region from one OpenCL image to another.</p>
     *
     * @param stack MemoryStack used for temporary native allocations.
     * @param commandQueue The copy operation will be enqueued on this {@link CommandQueue}.
     * @param destination Destination image.
     * @param from Origin of the image region.
     * @param fromMipmap Mipmap level of the source image.
     * @param to Origin in the destination image.
     * @param size Size of the image region.
     * @param dependencies Additional events this operation depends on.
     * @param <C2> Destination image coordinate type.
     * @return Event of the operation.
     * @see com.cleanroommc.cleanroom.compute.cmd.ImageCommands#copy(MemoryStack, Image, Image, Object, int, Object, int, Object, CommandQueue.Event...)
     * @author EΣrie
     * @apiNote Treated as copying to mipmap 0.
     */
    public final <C2> long copy(MemoryStack stack, CommandQueue commandQueue, Image<C2> destination, C from,
            int fromMipmap, C2 to, C2 size, CommandQueue.Event... dependencies) {
        return this.copy(stack, commandQueue, destination, from, fromMipmap, to, 0, size, dependencies);
    }

    /**
     * <p>Copy a region from one OpenCL image to another.</p>
     *
     * @param stack MemoryStack used for temporary native allocations.
     * @param commandQueue The copy operation will be enqueued on this {@link CommandQueue}.
     * @param destination Destination image.
     * @param from Origin of the image region.
     * @param to Origin in the destination image.
     * @param size Size of the image region.
     * @param dependencies Additional events this operation depends on.
     * @param <C2> Destination image coordinate type.
     * @return Event of the operation.
     * @see com.cleanroommc.cleanroom.compute.cmd.ImageCommands#copy(MemoryStack, Image, Image, Object, int, Object, int, Object, CommandQueue.Event...)
     * @author EΣrie
     * @apiNote Treated as copying from mipmap 0 to mipmap 0.
     */
    public final <C2> long copy(MemoryStack stack, CommandQueue commandQueue, Image<C2> destination, C from, C2 to,
            C2 size, CommandQueue.Event... dependencies) {
        return this.copy(stack, commandQueue, destination, from, 0, to, 0, size, dependencies);
    }

    /**
     * <p>Read a region of an OpenCL image into a NIO buffer.</p>
     *
     * @param stack MemoryStack used for temporary native allocations.
     * @param commandQueue The read operation will be enqueued on this {@link CommandQueue}.
     * @param from Origin of the image region.
     * @param mipmap Mipmap level of the image.
     * @param size Size of the image region.
     * @param rowPitch Row pitch in bytes. A value of 0 lets OpenCL derive it.
     * @param slicePitch Slice pitch in bytes. A value of 0 lets OpenCL derive it.
     * @param buffer Destination NIO buffer for the image data.
     * @param blocking Whether the operation blocks until the transfer is complete.
     * @param dependencies Additional events this operation depends on.
     * @param <B> Type of NIO buffer.
     * @return Event of the operation.
     * @see com.cleanroommc.cleanroom.compute.cmd.ImageCommands#read(MemoryStack, Image, Object, int, Object, long, long, java.nio.Buffer, boolean, CommandQueue.Event...)
     * @author EΣrie
     */
    public final <B extends java.nio.Buffer> long read(MemoryStack stack, CommandQueue commandQueue, C from, int mipmap,
            C size, long rowPitch, long slicePitch, B buffer, boolean blocking, CommandQueue.Event... dependencies) {
        return transfer(stack, commandQueue, false, from, mipmap, size, rowPitch, slicePitch, buffer, blocking,
                dependencies);
    }

    /**
     * <p>Read a region of an OpenCL image into a short array.</p>
     *
     * @param stack MemoryStack used for temporary native allocations.
     * @param commandQueue The read operation will be enqueued on this {@link CommandQueue}.
     * @param from Origin of the image region.
     * @param mipmap Mipmap level of the image.
     * @param size Size of the image region.
     * @param rowPitch Row pitch in bytes. A value of 0 lets OpenCL derive it.
     * @param slicePitch Slice pitch in bytes. A value of 0 lets OpenCL derive it.
     * @param array Destination array for the image data.
     * @param dependencies Additional events this operation depends on.
     * @return Event of the operation.
     * @see com.cleanroommc.cleanroom.compute.cmd.ImageCommands#read(MemoryStack, Image, Object, int, Object, long, long, java.nio.Buffer, boolean, CommandQueue.Event...)
     * @author EΣrie
     */
    public final long read(MemoryStack stack, CommandQueue commandQueue, C from, int mipmap, C size, long rowPitch,
            long slicePitch, short[] array, CommandQueue.Event... dependencies) {
        return transfer(stack, commandQueue, false, from, mipmap, size, rowPitch, slicePitch, array, true,
                dependencies);
    }

    /**
     * <p>Read a region of an OpenCL image into an int array.</p>
     *
     * @param stack MemoryStack used for temporary native allocations.
     * @param commandQueue The read operation will be enqueued on this {@link CommandQueue}.
     * @param from Origin of the image region.
     * @param mipmap Mipmap level of the image.
     * @param size Size of the image region.
     * @param rowPitch Row pitch in bytes. A value of 0 lets OpenCL derive it.
     * @param slicePitch Slice pitch in bytes. A value of 0 lets OpenCL derive it.
     * @param array Destination array for the image data.
     * @param dependencies Additional events this operation depends on.
     * @return Event of the operation.
     * @see com.cleanroommc.cleanroom.compute.cmd.ImageCommands#read(MemoryStack, Image, Object, int, Object, long, long, java.nio.Buffer, boolean, CommandQueue.Event...)
     * @author EΣrie
     */
    public final long read(MemoryStack stack, CommandQueue commandQueue, C from, int mipmap, C size, long rowPitch,
            long slicePitch, int[] array, CommandQueue.Event... dependencies) {
        return transfer(stack, commandQueue, false, from, mipmap, size, rowPitch, slicePitch, array, true,
                dependencies);
    }

    /**
     * <p>Read a region of an OpenCL image into a float array.</p>
     *
     * @param stack MemoryStack used for temporary native allocations.
     * @param commandQueue The read operation will be enqueued on this {@link CommandQueue}.
     * @param from Origin of the image region.
     * @param mipmap Mipmap level of the image.
     * @param size Size of the image region.
     * @param rowPitch Row pitch in bytes. A value of 0 lets OpenCL derive it.
     * @param slicePitch Slice pitch in bytes. A value of 0 lets OpenCL derive it.
     * @param array Destination array for the image data.
     * @param dependencies Additional events this operation depends on.
     * @return Event of the operation.
     * @see com.cleanroommc.cleanroom.compute.cmd.ImageCommands#read(MemoryStack, Image, Object, int, Object, long, long, java.nio.Buffer, boolean, CommandQueue.Event...)
     * @author EΣrie
     */
    public final long read(MemoryStack stack, CommandQueue commandQueue, C from, int mipmap, C size, long rowPitch,
            long slicePitch, float[] array, CommandQueue.Event... dependencies) {
        return transfer(stack, commandQueue, false, from, mipmap, size, rowPitch, slicePitch, array, true,
                dependencies);
    }

    /**
     * <p>Read a region of an OpenCL image into a double array.</p>
     *
     * @param stack MemoryStack used for temporary native allocations.
     * @param commandQueue The read operation will be enqueued on this {@link CommandQueue}.
     * @param from Origin of the image region.
     * @param mipmap Mipmap level of the image.
     * @param size Size of the image region.
     * @param rowPitch Row pitch in bytes. A value of 0 lets OpenCL derive it.
     * @param slicePitch Slice pitch in bytes. A value of 0 lets OpenCL derive it.
     * @param array Destination array for the image data.
     * @param dependencies Additional events this operation depends on.
     * @return Event of the operation.
     * @see com.cleanroommc.cleanroom.compute.cmd.ImageCommands#read(MemoryStack, Image, Object, int, Object, long, long, java.nio.Buffer, boolean, CommandQueue.Event...)
     * @author EΣrie
     */
    public final long read(MemoryStack stack, CommandQueue commandQueue, C from, int mipmap, C size, long rowPitch,
            long slicePitch, double[] array, CommandQueue.Event... dependencies) {
        return transfer(stack, commandQueue, false, from, mipmap, size, rowPitch, slicePitch, array, true,
                dependencies);
    }

    /**
     * <p>Read a region of an OpenCL image into a NIO buffer.</p>
     *
     * @param stack MemoryStack used for temporary native allocations.
     * @param commandQueue The read operation will be enqueued on this {@link CommandQueue}.
     * @param from Origin of the image region.
     * @param size Size of the image region.
     * @param rowPitch Row pitch in bytes. A value of 0 lets OpenCL derive it.
     * @param slicePitch Slice pitch in bytes. A value of 0 lets OpenCL derive it.
     * @param buffer Destination NIO buffer for the image data.
     * @param blocking Whether the operation blocks until the transfer is complete.
     * @param dependencies Additional events this operation depends on.
     * @param <B> Type of NIO buffer.
     * @return Event of the operation.
     * @see com.cleanroommc.cleanroom.compute.cmd.ImageCommands#read(MemoryStack, Image, Object, Object, long, long, java.nio.Buffer, boolean, CommandQueue.Event...)
     * @author EΣrie
     * @apiNote Treated as reading from mipmap 0.
     */
    public final <B extends java.nio.Buffer> long read(MemoryStack stack, CommandQueue commandQueue, C from, C size,
            long rowPitch, long slicePitch, B buffer, boolean blocking, CommandQueue.Event... dependencies) {
        return this.read(stack, commandQueue, from, 0, size, rowPitch, slicePitch, buffer, blocking, dependencies);
    }

    /**
     * <p>Read a region of an OpenCL image into a short array.</p>
     *
     * @param stack MemoryStack used for temporary native allocations.
     * @param commandQueue The read operation will be enqueued on this {@link CommandQueue}.
     * @param from Origin of the image region.
     * @param size Size of the image region.
     * @param rowPitch Row pitch in bytes. A value of 0 lets OpenCL derive it.
     * @param slicePitch Slice pitch in bytes. A value of 0 lets OpenCL derive it.
     * @param array Destination array for the image data.
     * @param dependencies Additional events this operation depends on.
     * @return Event of the operation.
     * @see com.cleanroommc.cleanroom.compute.cmd.ImageCommands#read(MemoryStack, Image, Object, Object, long, long, java.nio.Buffer, boolean, CommandQueue.Event...)
     * @author EΣrie
     * @apiNote Treated as reading from mipmap 0.
     */
    public final long read(MemoryStack stack, CommandQueue commandQueue, C from, C size, long rowPitch, long slicePitch,
            short[] array, CommandQueue.Event... dependencies) {
        return this.read(stack, commandQueue, from, 0, size, rowPitch, slicePitch, array, dependencies);
    }

    /**
     * <p>Read a region of an OpenCL image into an int array.</p>
     *
     * @param stack MemoryStack used for temporary native allocations.
     * @param commandQueue The read operation will be enqueued on this {@link CommandQueue}.
     * @param from Origin of the image region.
     * @param size Size of the image region.
     * @param rowPitch Row pitch in bytes. A value of 0 lets OpenCL derive it.
     * @param slicePitch Slice pitch in bytes. A value of 0 lets OpenCL derive it.
     * @param array Destination array for the image data.
     * @param dependencies Additional events this operation depends on.
     * @return Event of the operation.
     * @see com.cleanroommc.cleanroom.compute.cmd.ImageCommands#read(MemoryStack, Image, Object, Object, long, long, java.nio.Buffer, boolean, CommandQueue.Event...)
     * @author EΣrie
     * @apiNote Treated as reading from mipmap 0.
     */
    public final long read(MemoryStack stack, CommandQueue commandQueue, C from, C size, long rowPitch, long slicePitch,
            int[] array, CommandQueue.Event... dependencies) {
        return this.read(stack, commandQueue, from, 0, size, rowPitch, slicePitch, array, dependencies);
    }

    /**
     * <p>Read a region of an OpenCL image into a float array.</p>
     *
     * @param stack MemoryStack used for temporary native allocations.
     * @param commandQueue The read operation will be enqueued on this {@link CommandQueue}.
     * @param from Origin of the image region.
     * @param size Size of the image region.
     * @param rowPitch Row pitch in bytes. A value of 0 lets OpenCL derive it.
     * @param slicePitch Slice pitch in bytes. A value of 0 lets OpenCL derive it.
     * @param array Destination array for the image data.
     * @param dependencies Additional events this operation depends on.
     * @return Event of the operation.
     * @see com.cleanroommc.cleanroom.compute.cmd.ImageCommands#read(MemoryStack, Image, Object, Object, long, long, java.nio.Buffer, boolean, CommandQueue.Event...)
     * @author EΣrie
     * @apiNote Treated as reading from mipmap 0.
     */
    public final long read(MemoryStack stack, CommandQueue commandQueue, C from, C size, long rowPitch, long slicePitch,
            float[] array, CommandQueue.Event... dependencies) {
        return this.read(stack, commandQueue, from, 0, size, rowPitch, slicePitch, array, dependencies);
    }

    /**
     * <p>Read a region of an OpenCL image into a double array.</p>
     *
     * @param stack MemoryStack used for temporary native allocations.
     * @param commandQueue The read operation will be enqueued on this {@link CommandQueue}.
     * @param from Origin of the image region.
     * @param size Size of the image region.
     * @param rowPitch Row pitch in bytes. A value of 0 lets OpenCL derive it.
     * @param slicePitch Slice pitch in bytes. A value of 0 lets OpenCL derive it.
     * @param array Destination array for the image data.
     * @param dependencies Additional events this operation depends on.
     * @return Event of the operation.
     * @see com.cleanroommc.cleanroom.compute.cmd.ImageCommands#read(MemoryStack, Image, Object, Object, long, long, java.nio.Buffer, boolean, CommandQueue.Event...)
     * @author EΣrie
     * @apiNote Treated as reading from mipmap 0.
     */
    public final long read(MemoryStack stack, CommandQueue commandQueue, C from, C size, long rowPitch, long slicePitch,
            double[] array, CommandQueue.Event... dependencies) {
        return this.read(stack, commandQueue, from, 0, size, rowPitch, slicePitch, array, dependencies);
    }

    /**
     * <p>Write data from a NIO buffer to a region of an OpenCL image.</p>
     *
     * @param stack MemoryStack used for temporary native allocations.
     * @param commandQueue The write operation will be enqueued on this {@link CommandQueue}.
     * @param from Origin of the image region.
     * @param mipmap Mipmap level of the image.
     * @param size Size of the image region.
     * @param rowPitch Row pitch in bytes. A value of 0 lets OpenCL derive it.
     * @param slicePitch Slice pitch in bytes. A value of 0 lets OpenCL derive it.
     * @param buffer Source NIO buffer containing the image data.
     * @param blocking Whether the operation blocks until the transfer is complete.
     * @param dependencies Additional events this operation depends on.
     * @param <B> Type of NIO buffer.
     * @return Event of the operation.
     * @see com.cleanroommc.cleanroom.compute.cmd.ImageCommands#write(MemoryStack, Image, Object, int, Object, long, long, java.nio.Buffer, boolean, CommandQueue.Event...)
     * @author EΣrie
     */
    public final <B extends java.nio.Buffer> long write(MemoryStack stack, CommandQueue commandQueue, C from,
            int mipmap, C size, long rowPitch, long slicePitch, B buffer, boolean blocking,
            CommandQueue.Event... dependencies) {
        return transfer(stack, commandQueue, true, from, mipmap, size, rowPitch, slicePitch, buffer, blocking,
                dependencies);
    }

    /**
     * <p>Write data from a short array to a region of an OpenCL image.</p>
     *
     * @param stack MemoryStack used for temporary native allocations.
     * @param commandQueue The write operation will be enqueued on this {@link CommandQueue}.
     * @param from Origin of the image region.
     * @param mipmap Mipmap level of the image.
     * @param size Size of the image region.
     * @param rowPitch Row pitch in bytes. A value of 0 lets OpenCL derive it.
     * @param slicePitch Slice pitch in bytes. A value of 0 lets OpenCL derive it.
     * @param array Source array containing the image data.
     * @param dependencies Additional events this operation depends on.
     * @return Event of the operation.
     * @see com.cleanroommc.cleanroom.compute.cmd.ImageCommands#write(MemoryStack, Image, Object, int, Object, long, long, short[], CommandQueue.Event...)
     * @author EΣrie
     */
    public final long write(MemoryStack stack, CommandQueue commandQueue, C from, int mipmap, C size, long rowPitch,
            long slicePitch, short[] array, CommandQueue.Event... dependencies) {
        return transfer(stack, commandQueue, true, from, mipmap, size, rowPitch, slicePitch, array, true, dependencies);
    }

    /**
     * <p>Write data from an int array to a region of an OpenCL image.</p>
     *
     * @param stack MemoryStack used for temporary native allocations.
     * @param commandQueue The write operation will be enqueued on this {@link CommandQueue}.
     * @param from Origin of the image region.
     * @param mipmap Mipmap level of the image.
     * @param size Size of the image region.
     * @param rowPitch Row pitch in bytes. A value of 0 lets OpenCL derive it.
     * @param slicePitch Slice pitch in bytes. A value of 0 lets OpenCL derive it.
     * @param array Source array containing the image data.
     * @param dependencies Additional events this operation depends on.
     * @return Event of the operation.
     * @see com.cleanroommc.cleanroom.compute.cmd.ImageCommands#write(MemoryStack, Image, Object, int, Object, long, long, int[], CommandQueue.Event...)
     * @author EΣrie
     */
    public final long write(MemoryStack stack, CommandQueue commandQueue, C from, int mipmap, C size, long rowPitch,
            long slicePitch, int[] array, CommandQueue.Event... dependencies) {
        return transfer(stack, commandQueue, true, from, mipmap, size, rowPitch, slicePitch, array, true, dependencies);
    }

    /**
     * <p>Write data from a float array to a region of an OpenCL image.</p>
     *
     * @param stack MemoryStack used for temporary native allocations.
     * @param commandQueue The write operation will be enqueued on this {@link CommandQueue}.
     * @param from Origin of the image region.
     * @param mipmap Mipmap level of the image.
     * @param size Size of the image region.
     * @param rowPitch Row pitch in bytes. A value of 0 lets OpenCL derive it.
     * @param slicePitch Slice pitch in bytes. A value of 0 lets OpenCL derive it.
     * @param array Source array containing the image data.
     * @param dependencies Additional events this operation depends on.
     * @return Event of the operation.
     * @see com.cleanroommc.cleanroom.compute.cmd.ImageCommands#write(MemoryStack, Image, Object, int, Object, long, long, float[], CommandQueue.Event...)
     * @author EΣrie
     */
    public final long write(MemoryStack stack, CommandQueue commandQueue, C from, int mipmap, C size, long rowPitch,
            long slicePitch, float[] array, CommandQueue.Event... dependencies) {
        return transfer(stack, commandQueue, true, from, mipmap, size, rowPitch, slicePitch, array, true, dependencies);
    }

    /**
     * <p>Write data from a double array to a region of an OpenCL image.</p>
     *
     * @param stack MemoryStack used for temporary native allocations.
     * @param commandQueue The write operation will be enqueued on this {@link CommandQueue}.
     * @param from Origin of the image region.
     * @param mipmap Mipmap level of the image.
     * @param size Size of the image region.
     * @param rowPitch Row pitch in bytes. A value of 0 lets OpenCL derive it.
     * @param slicePitch Slice pitch in bytes. A value of 0 lets OpenCL derive it.
     * @param array Source array containing the image data.
     * @param dependencies Additional events this operation depends on.
     * @return Event of the operation.
     * @see com.cleanroommc.cleanroom.compute.cmd.ImageCommands#write(MemoryStack, Image, Object, int, Object, long, long, double[], CommandQueue.Event...)
     * @author EΣrie
     */
    public final long write(MemoryStack stack, CommandQueue commandQueue, C from, int mipmap, C size, long rowPitch,
            long slicePitch, double[] array, CommandQueue.Event... dependencies) {
        return transfer(stack, commandQueue, true, from, mipmap, size, rowPitch, slicePitch, array, true, dependencies);
    }

    /**
     * <p>Write data from a NIO buffer to a region of an OpenCL image.</p>
     *
     * @param stack MemoryStack used for temporary native allocations.
     * @param commandQueue The write operation will be enqueued on this {@link CommandQueue}.
     * @param from Origin of the image region.
     * @param size Size of the image region.
     * @param rowPitch Row pitch in bytes. A value of 0 lets OpenCL derive it.
     * @param slicePitch Slice pitch in bytes. A value of 0 lets OpenCL derive it.
     * @param buffer Source NIO buffer containing the image data.
     * @param blocking Whether the operation blocks until the transfer is complete.
     * @param dependencies Additional events this operation depends on.
     * @param <B> Type of NIO buffer.
     * @return Event of the operation.
     * @see com.cleanroommc.cleanroom.compute.cmd.ImageCommands#write(MemoryStack, Image, Object, Object, long, long, java.nio.Buffer, boolean, CommandQueue.Event...)
     * @author EΣrie
     * @apiNote Treated as writing to mipmap 0.
     */
    public final <B extends java.nio.Buffer> long write(MemoryStack stack, CommandQueue commandQueue, C from, C size,
            long rowPitch, long slicePitch, B buffer, boolean blocking, CommandQueue.Event... dependencies) {
        return this.write(stack, commandQueue, from, 0, size, rowPitch, slicePitch, buffer, blocking, dependencies);
    }

    /**
     * <p>Write data from a short array to a region of an OpenCL image.</p>
     *
     * @param stack MemoryStack used for temporary native allocations.
     * @param commandQueue The write operation will be enqueued on this {@link CommandQueue}.
     * @param from Origin of the image region.
     * @param size Size of the image region.
     * @param rowPitch Row pitch in bytes. A value of 0 lets OpenCL derive it.
     * @param slicePitch Slice pitch in bytes. A value of 0 lets OpenCL derive it.
     * @param array Source array containing the image data.
     * @param dependencies Additional events this operation depends on.
     * @return Event of the operation.
     * @see com.cleanroommc.cleanroom.compute.cmd.ImageCommands#write(MemoryStack, Image, Object, int, Object, long, long, short[], boolean, CommandQueue.Event...)
     * @author EΣrie
     * @apiNote Treated as writing to mipmap 0.
     */
    public final long write(MemoryStack stack, CommandQueue commandQueue, C from, C size, long rowPitch,
            long slicePitch, short[] array, CommandQueue.Event... dependencies) {
        return this.write(stack, commandQueue, from, 0, size, rowPitch, slicePitch, array, dependencies);
    }

    /**
     * <p>Write data from an int array to a region of an OpenCL image.</p>
     *
     * @param stack MemoryStack used for temporary native allocations.
     * @param commandQueue The write operation will be enqueued on this {@link CommandQueue}.
     * @param from Origin of the image region.
     * @param size Size of the image region.
     * @param rowPitch Row pitch in bytes. A value of 0 lets OpenCL derive it.
     * @param slicePitch Slice pitch in bytes. A value of 0 lets OpenCL derive it.
     * @param array Source array containing the image data.
     * @param dependencies Additional events this operation depends on.
     * @return Event of the operation.
     * @see com.cleanroommc.cleanroom.compute.cmd.ImageCommands#write(MemoryStack, Image, Object, int, Object, long, long, int[], CommandQueue.Event...)
     * @author EΣrie
     * @apiNote Treated as writing to mipmap 0.
     */
    public final long write(MemoryStack stack, CommandQueue commandQueue, C from, C size, long rowPitch,
            long slicePitch, int[] array, CommandQueue.Event... dependencies) {
        return this.write(stack, commandQueue, from, 0, size, rowPitch, slicePitch, array, dependencies);
    }

    /**
     * <p>Write data from a float array to a region of an OpenCL image.</p>
     *
     * @param stack MemoryStack used for temporary native allocations.
     * @param commandQueue The write operation will be enqueued on this {@link CommandQueue}.
     * @param from Origin of the image region.
     * @param size Size of the image region.
     * @param rowPitch Row pitch in bytes. A value of 0 lets OpenCL derive it.
     * @param slicePitch Slice pitch in bytes. A value of 0 lets OpenCL derive it.
     * @param array Source array containing the image data.
     * @param dependencies Additional events this operation depends on.
     * @return Event of the operation.
     * @see com.cleanroommc.cleanroom.compute.cmd.ImageCommands#write(MemoryStack, Image, Object, int, Object, long, long, float[], CommandQueue.Event...)
     * @author EΣrie
     * @apiNote Treated as writing to mipmap 0.
     */
    public final long write(MemoryStack stack, CommandQueue commandQueue, C from, C size, long rowPitch,
            long slicePitch, float[] array, CommandQueue.Event... dependencies) {
        return this.write(stack, commandQueue, from, 0, size, rowPitch, slicePitch, array, dependencies);
    }

    /**
     * <p>Write data from a double array to a region of an OpenCL image.</p>
     *
     * @param stack MemoryStack used for temporary native allocations.
     * @param commandQueue The write operation will be enqueued on this {@link CommandQueue}.
     * @param from Origin of the image region.
     * @param size Size of the image region.
     * @param rowPitch Row pitch in bytes. A value of 0 lets OpenCL derive it.
     * @param slicePitch Slice pitch in bytes. A value of 0 lets OpenCL derive it.
     * @param array Source array containing the image data.
     * @param dependencies Additional events this operation depends on.
     * @return Event of the operation.
     * @see com.cleanroommc.cleanroom.compute.cmd.ImageCommands#write(MemoryStack, Image, Object, int, Object, long, long, double[], CommandQueue.Event...)
     * @author EΣrie
     * @apiNote Treated as writing to mipmap 0.
     */
    public final long write(MemoryStack stack, CommandQueue commandQueue, C from, C size, long rowPitch,
            long slicePitch, double[] array, CommandQueue.Event... dependencies) {
        return this.write(stack, commandQueue, from, 0, size, rowPitch, slicePitch, array, dependencies);
    }

    /**
     * Releases the image and frees the memory.
     *
     * @author EΣrie
     */
    @Override
    public final void close() {
        super.close();
        this.cleanable.clean();
    }

    /**
     * @return Is this GL shared?
     */
    public final boolean isGLTexture() {
        return this.texture != null;
    }

    private long fillRegion(MemoryStack stack, CommandQueue queue, Object color, C from, C size, int mipmap,
            CommandQueue.Event... dependencies) {
        Preconditions.checkArgument(Commands.byteLength(color) >= 4 * Integer.BYTES,
                "A fill colour needs four components.");
        checkRegion(from, size, mipmap);
        return Commands.enqueue(stack, queue, "clEnqueueFillImage", glObjects(), null, dependencies, (frame, waitList,
                        event) -> {
                    PointerBuffer origin = origin(frame, from, mipmap);
                    PointerBuffer region = frame.pointers(components(size, 1));
                    return switch (color) {
                        case ByteBuffer bytes ->
                                CL12.clEnqueueFillImage(queue.commandQueue, handle, bytes, origin, region, waitList,
                                        event);
                        case IntBuffer ints ->
                                CL12.clEnqueueFillImage(queue.commandQueue, handle, ints, origin, region, waitList,
                                        event);
                        case FloatBuffer floats ->
                                CL12.clEnqueueFillImage(queue.commandQueue, handle, floats, origin, region, waitList,
                                        event);
                        case int[] ints ->
                                CL12.clEnqueueFillImage(queue.commandQueue, handle, ints, origin, region, waitList,
                                        event);
                        case float[] floats ->
                                CL12.clEnqueueFillImage(queue.commandQueue, handle, floats, origin, region, waitList,
                                        event);
                        default -> throw new IllegalArgumentException("Unsupported colour type: " + color.getClass());
                    };
                });
    }

    private <C2> long copyRegion(MemoryStack stack, CommandQueue queue, Image<C2> destination, C from, int fromMipmap,
            C2 to, int toMipmap, C2 size, CommandQueue.Event... dependencies) {
        checkRegion(from, size, fromMipmap);
        destination.checkRegion(to, size, toMipmap);
        long[] glObjects = LongStream.concat(LongStream.of(glObjects()), LongStream.of(destination.glObjects()))
                .distinct()
                .toArray();
        return Commands.enqueue(stack, queue, "clEnqueueCopyImage", glObjects, null, dependencies, (frame, waitList,
                        event) -> CL10.clEnqueueCopyImage(queue.commandQueue, handle, destination.handle, origin(frame,
                                from, fromMipmap),
                        origin(frame, to, toMipmap), frame.pointers(components(size, 1)), waitList, event));
    }

    private long transfer(MemoryStack stack, CommandQueue queue, boolean write, C from, int mipmap, C size,
            long rowPitch, long slicePitch, Object data, boolean blocking, CommandQueue.Event... dependencies) {
        checkRegion(from, size, mipmap);
        checkHostMemory(components(size, 1), rowPitch, slicePitch, Commands.byteLength(data));
        long queueHandle = queue.commandQueue;
        return Commands.enqueue(stack, queue, write ? "clEnqueueWriteImage" : "clEnqueueReadImage", glObjects(),
                blocking ? null : data, dependencies, (frame, waitList, event) -> {
                    PointerBuffer origin = origin(frame, from, mipmap);
                    PointerBuffer region = frame.pointers(components(size, 1));
                    if (write) {
                        return switch (data) {
                            case ByteBuffer bytes ->
                                    CL10.clEnqueueWriteImage(queueHandle, handle, blocking, origin, region, rowPitch,
                                            slicePitch, bytes, waitList, event);
                            case ShortBuffer shorts ->
                                    CL10.clEnqueueWriteImage(queueHandle, handle, blocking, origin, region, rowPitch,
                                            slicePitch, shorts, waitList, event);
                            case IntBuffer ints ->
                                    CL10.clEnqueueWriteImage(queueHandle, handle, blocking, origin, region, rowPitch,
                                            slicePitch, ints, waitList, event);
                            case FloatBuffer floats ->
                                    CL10.clEnqueueWriteImage(queueHandle, handle, blocking, origin, region, rowPitch,
                                            slicePitch, floats, waitList, event);
                            case DoubleBuffer doubles ->
                                    CL10.clEnqueueWriteImage(queueHandle, handle, blocking, origin, region, rowPitch,
                                            slicePitch, doubles, waitList, event);
                            case short[] shorts ->
                                    CL10.clEnqueueWriteImage(queueHandle, handle, blocking, origin, region, rowPitch,
                                            slicePitch, shorts, waitList, event);
                            case int[] ints ->
                                    CL10.clEnqueueWriteImage(queueHandle, handle, blocking, origin, region, rowPitch,
                                            slicePitch, ints, waitList, event);
                            case float[] floats ->
                                    CL10.clEnqueueWriteImage(queueHandle, handle, blocking, origin, region, rowPitch,
                                            slicePitch, floats, waitList, event);
                            case double[] doubles ->
                                    CL10.clEnqueueWriteImage(queueHandle, handle, blocking, origin, region, rowPitch,
                                            slicePitch, doubles, waitList, event);
                            default -> throw new IllegalArgumentException("Unsupported data type: " + data.getClass());
                        };
                    }
                    return switch (data) {
                        case ByteBuffer bytes ->
                                CL10.clEnqueueReadImage(queueHandle, handle, blocking, origin, region, rowPitch,
                                        slicePitch, bytes, waitList, event);
                        case ShortBuffer shorts ->
                                CL10.clEnqueueReadImage(queueHandle, handle, blocking, origin, region, rowPitch,
                                        slicePitch, shorts, waitList, event);
                        case IntBuffer ints ->
                                CL10.clEnqueueReadImage(queueHandle, handle, blocking, origin, region, rowPitch,
                                        slicePitch, ints, waitList, event);
                        case FloatBuffer floats ->
                                CL10.clEnqueueReadImage(queueHandle, handle, blocking, origin, region, rowPitch,
                                        slicePitch, floats, waitList, event);
                        case DoubleBuffer doubles ->
                                CL10.clEnqueueReadImage(queueHandle, handle, blocking, origin, region, rowPitch,
                                        slicePitch, doubles, waitList, event);
                        case short[] shorts ->
                                CL10.clEnqueueReadImage(queueHandle, handle, blocking, origin, region, rowPitch,
                                        slicePitch, shorts, waitList, event);
                        case int[] ints ->
                                CL10.clEnqueueReadImage(queueHandle, handle, blocking, origin, region, rowPitch,
                                        slicePitch, ints, waitList, event);
                        case float[] floats ->
                                CL10.clEnqueueReadImage(queueHandle, handle, blocking, origin, region, rowPitch,
                                        slicePitch, floats, waitList, event);
                        case double[] doubles ->
                                CL10.clEnqueueReadImage(queueHandle, handle, blocking, origin, region, rowPitch,
                                        slicePitch, doubles, waitList, event);
                        default -> throw new IllegalArgumentException("Unsupported data type: " + data.getClass());
                    };
                });
    }

    private void checkRegion(Object from, Object size, int mipmap) {
        Preconditions.checkElementIndex(mipmap, Math.max(1, mipmaps), "mipmap");
        long width = Math.max(1, this.size.x >> mipmap);
        long height = Math.max(1, this.size.y >> mipmap);
        long[] extent = switch (this) {
            case Image1D ignored -> new long[] { width, 1, 1 };
            case Image1DArray ignored -> new long[] { width, length, 1 };
            case Image2D ignored -> new long[] { width, height, 1 };
            case Image2DArray ignored -> new long[] { width, height, length };
            case Image3D ignored -> new long[] { width, height, Math.max(1, this.size.z >> mipmap) };
        };
        long[] origin = components(from, 0);
        long[] region = components(size, 1);
        for (int i = 0; i < extent.length; i++) {
            Preconditions.checkArgument(origin[i] >= 0 && region[i] > 0 && origin[i] <= extent[i] - region[i],
                    "Region %s at %s does not fit mipmap %s of the image.", size, from, mipmap);
        }
    }

    private void checkHostMemory(long[] region, long rowPitch, long slicePitch, long available) {
        Preconditions.checkArgument(rowPitch >= 0 && slicePitch >= 0, "Pitches cannot be negative.");
        long rowBytes = Math.multiplyExact(region[0], elementSize);
        long row = rowPitch == 0 ? rowBytes : rowPitch;
        long slice = slicePitch == 0 ? Math.multiplyExact(row, region[1]) : slicePitch;
        if (this instanceof Image1DArray && slicePitch != 0) // The layers of a 1D array are slices
        {
            row = slicePitch;
        }
        long required = Math.addExact(rowBytes, Math.addExact(Math.multiplyExact(region[1] - 1, row),
                        Math.multiplyExact(region[2] - 1, slice)));
        Preconditions.checkArgument(required <= available, "The region needs %s bytes of host memory, got %s.",
                required, available);
    }

    private long[] glObjects() {
        return isGLTexture() ? new long[] { handle } : new long[0];
    }

    private long query(int parameter) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer result = stack.callocPointer(1);
            ErrorUtils.check(CL10.clGetImageInfo(handle, parameter, result, null), "clGetImageInfo");
            return result.get(0);
        }
    }

    /**
     * Arguments for the constructor
     *
     * @param stack MemoryStack used for temporary native allocations.
     * @param memoryFlags memory access flags
     * @param format image format
     * @param descriptor image descriptor
     * @param hostMemory host memory buffer (nullable)
     * @apiNote workaround for a problem with Java
     * @author EΣrie
     */
    protected record Workaround(MemoryStack stack,
            BufferFlags memoryFlags,
            CLImageFormat format,
            CLImageDesc descriptor,
            @Nullable ByteBuffer hostMemory) { }

}
