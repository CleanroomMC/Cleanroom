package com.cleanroommc.cleanroom.compute.buffers;

import com.cleanroommc.cleanroom.compute.Compute;
import com.cleanroommc.cleanroom.compute.cmd.CommandQueue;
import com.cleanroommc.cleanroom.compute.cmd.Commands;
import com.cleanroommc.cleanroom.compute.errors.ComputeException;
import com.cleanroommc.cleanroom.compute.smrtptr.GarbageCollector;
import com.cleanroommc.cleanroom.compute.smrtptr.SmartPointer;
import com.cleanroommc.cleanroom.compute.utils.ErrorUtils;
import com.cleanroommc.kirino.gl.buffer.GLBuffer;

import com.google.common.base.Preconditions;
import com.google.common.base.Supplier;
import com.google.common.base.Suppliers;
import com.google.common.math.LongMath;
import it.unimi.dsi.fastutil.objects.ObjectArraySet;
import org.jspecify.annotations.Nullable;

import org.lwjgl.PointerBuffer;
import org.lwjgl.opencl.CL10;
import org.lwjgl.opencl.CL10GL;
import org.lwjgl.opencl.CL11;
import org.lwjgl.opencl.CLBufferRegion;
import org.lwjgl.system.MemoryStack;

import java.lang.ref.Cleaner;
import java.nio.ByteBuffer;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import java.util.Set;

/**
 * OpenCL Buffer
 *
 * @author EΣrie
 */
public class Buffer extends SmartPointer {

    // Compute owns one context. Query it lazily, after device selection.
    private static final Supplier<Long> SUB_BUFFER_ALIGNMENT = Suppliers.memoize(() -> {
        Preconditions.checkState(Compute.isAvailable(), "OpenCL is not initialized.");
        var devices = Compute.instance().devices;
        Preconditions.checkState(devices.length != 0, "No OpenCL devices available.");
        int[] bits = new int[1];
        // LCM in bits, including the requirement that the origin be a whole byte.
        long alignmentBits = Byte.SIZE;
        for (var device : devices) {
            int error = CL10.clGetDeviceInfo(device.handle(), CL10.CL_DEVICE_MEM_BASE_ADDR_ALIGN, bits, null);
            if (error != CL10.CL_SUCCESS) {
                throw new ComputeException("Cannot query CL_DEVICE_MEM_BASE_ADDR_ALIGN (OpenCL error " + error + ").");
            }
            if (bits[0] == 0) {
                throw new ComputeException("Device " + device.handle() + " reported zero sub-buffer alignment.");
            }
            long required = Integer.toUnsignedLong(bits[0]);
            alignmentBits = Math.multiplyExact(alignmentBits / LongMath.gcd(alignmentBits, required), required);
        }
        return alignmentBits / Byte.SIZE;
    });

    /**
     * The actual OpenCL Buffer
     */
    public final long handle;
    /**
     * Size of this buffer.
     */
    public final long size;
    /**
     * Is this Buffer readable?
     */
    public final boolean canRead;
    /**
     * Is this Buffer writable?
     */
    public final boolean canWrite;

    private final Cleaner.Cleanable cleanable;
    private final @Nullable Buffer parent;
    private final Set<BufferFlags> flags = new ObjectArraySet<>();
    private final @Nullable GLBuffer glBuffer;

    /**
     * Creates an OpenCL Buffer
     *
     * @param stack MemoryStack
     * @param size length of the buffer in bytes
     * @param flags {@link BufferFlags Buffer memory flags}
     * @author EΣrie
     */
    public Buffer(MemoryStack stack, long size, BufferFlags... flags) {
        Preconditions.checkNotNull(stack);
        Preconditions.checkArgument(size > 0, "Size must be positive.");
        Preconditions.checkNotNull(flags);
        Preconditions.checkArgument(flags.length != 0, "At least one flag must be provided.");

        super();

        long openCLFlags = 0;

        for (BufferFlags flag : flags) {
            Preconditions.checkNotNull(flag);
            openCLFlags |= flag.flags;
            this.flags.add(flag);
        }

        this.parent = null;
        this.size = size;
        this.glBuffer = null;
        this.canRead = !this.flags.contains(BufferFlags.HOST_WRITE_ONLY) && !this.flags.contains(BufferFlags.NO_ACCESS);
        this.canWrite = !this.flags.contains(BufferFlags.HOST_READ_ONLY) && !this.flags.contains(BufferFlags.NO_ACCESS);

        try (MemoryStack substack = stack.push()) {
            IntBuffer err = substack.mallocInt(1);
            handle = CL10.clCreateBuffer(Compute.instance().context, openCLFlags, size, err);

            ErrorUtils.check(err.get(0), "clCreateBuffer");
        }

        final long tmp = handle;

        this.cleanable = GarbageCollector.INSTANCE.cleaner.register(this, () -> CL10.clReleaseMemObject(tmp));
    }

    /**
     * Creates an OpenCL Buffer from host memory.
     *
     * @param stack MemoryStack
     * @param hostMemoryBuffer NIO Buffer whose data will be copied to the OpenCL buffer.
     * @param flags {@link BufferFlags Buffer memory flags}
     * @param <B> NIO Buffer type
     * @author EΣrie
     */
    public <B extends java.nio.Buffer> Buffer(MemoryStack stack, B hostMemoryBuffer, BufferFlags... flags) {
        Preconditions.checkNotNull(stack);
        Preconditions.checkNotNull(hostMemoryBuffer);
        Preconditions.checkNotNull(flags);
        Preconditions.checkArgument(flags.length != 0, "At least one flag must be provided.");

        super();

        long openCLFlags = CL10.CL_MEM_COPY_HOST_PTR;

        for (BufferFlags flag : flags) {
            Preconditions.checkNotNull(flag);
            openCLFlags |= flag.flags;
            this.flags.add(flag);
        }

        this.parent = null;
        this.size = Commands.byteLength(hostMemoryBuffer);
        Preconditions.checkArgument(size > 0, "The host memory buffer is empty.");
        this.glBuffer = null;
        this.canRead = !this.flags.contains(BufferFlags.HOST_WRITE_ONLY) && !this.flags.contains(BufferFlags.NO_ACCESS);
        this.canWrite = !this.flags.contains(BufferFlags.HOST_READ_ONLY) && !this.flags.contains(BufferFlags.NO_ACCESS);

        try (MemoryStack substack = stack.push()) {
            IntBuffer err = substack.mallocInt(1);

            handle = switch (hostMemoryBuffer) {
                case ByteBuffer buffer -> CL10.clCreateBuffer(Compute.instance().context, openCLFlags, buffer, err);
                case ShortBuffer buffer -> CL10.clCreateBuffer(Compute.instance().context, openCLFlags, buffer, err);
                case IntBuffer buffer -> CL10.clCreateBuffer(Compute.instance().context, openCLFlags, buffer, err);
                case FloatBuffer buffer -> CL10.clCreateBuffer(Compute.instance().context, openCLFlags, buffer, err);
                case DoubleBuffer buffer -> CL10.clCreateBuffer(Compute.instance().context, openCLFlags, buffer, err);
                default -> throw new IllegalArgumentException("Unsupported host memory buffer type.");
            };

            ErrorUtils.check(err.get(0), "clCreateBuffer");
        }

        final long tmp = handle;

        this.cleanable = GarbageCollector.INSTANCE.cleaner.register(this, () -> CL10.clReleaseMemObject(tmp));
    }

    /**
     * Create a sub-buffer
     *
     * @param stack MemoryStack
     * @param parent Parent buffer. This buffer will be divided from said parent.
     * @param offset Exact byte offset in the parent. See {@link #alignSubBufferOffset(long)}.
     * @param size Size in bytes of the sub-buffer.
     * @param flags {@link BufferFlags Buffer memory flags}
     * @author EΣrie
     */
    public Buffer(MemoryStack stack, Buffer parent, long offset, long size, BufferFlags... flags) {
        Preconditions.checkNotNull(stack);
        Preconditions.checkNotNull(parent);
        Preconditions.checkState(!parent.isClosed(), "Parent buffer is closed.");
        Preconditions.checkArgument(parent.parent == null, "Cannot subdivide a sub-buffer.");
        Preconditions.checkArgument(!parent.isGLObject(), "Cannot subdivide a shared GL buffer.");
        Preconditions.checkArgument(size > 0, "Sub-buffer size must be positive.");
        Preconditions.checkArgument(offset >= 0 && offset <= parent.size - size, "Sub-buffer is outside its parent.");
        long alignment = SUB_BUFFER_ALIGNMENT.get();
        Preconditions.checkArgument(offset % alignment == 0,
                "Sub-buffer offset %s must be a multiple of %s bytes. Use Buffer.alignSubBufferOffset(offset).", offset,
                alignment);
        Preconditions.checkNotNull(flags);
        Preconditions.checkArgument(flags.length != 0, "At least one flag must be provided.");

        super();

        long openCLFlags = 0;

        for (BufferFlags flag : flags) {
            Preconditions.checkNotNull(flag);

            for (BufferFlags parentFlag : parent.flags) {
                Preconditions.checkArgument(!parentFlag.isConflicting(flag));
            }

            openCLFlags |= flag.flags;
            this.flags.add(flag);
        }

        this.parent = parent;
        this.size = size;
        this.glBuffer = null;
        this.canRead = parent.canRead
                && !this.flags.contains(BufferFlags.HOST_WRITE_ONLY)
                && !this.flags.contains(BufferFlags.NO_ACCESS);
        this.canWrite = parent.canWrite
                && !this.flags.contains(BufferFlags.HOST_READ_ONLY)
                && !this.flags.contains(BufferFlags.NO_ACCESS);

        try (MemoryStack substack = stack.push()) {
            IntBuffer err = substack.mallocInt(1);
            ByteBuffer region = substack.malloc(CLBufferRegion.SIZEOF);

            // This view belongs to the MemoryStack; do not free it independently.
            new CLBufferRegion(region).set(offset, size);

            handle = CL11.clCreateSubBuffer(parent.handle, openCLFlags, CL11.CL_BUFFER_CREATE_TYPE_REGION, region, err);

            ErrorUtils.check(err.get(0), "clCreateSubBuffer");
        }

        final long tmp = handle;

        this.cleanable = GarbageCollector.INSTANCE.cleaner.register(this, () -> CL10.clReleaseMemObject(tmp));

    }

    /**
     * Create an OpenCL Buffer.
     *
     * @param size Size of the buffer in bytes.
     * @param flags {@link BufferFlags Buffer memory flags}
     * @author EΣrie
     */
    public Buffer(long size, BufferFlags... flags) {
        Preconditions.checkArgument(size > 0, "Size must be positive.");
        Preconditions.checkNotNull(flags);
        Preconditions.checkArgument(flags.length != 0, "At least one flag must be provided.");

        super();

        long openCLFlags = 0;

        for (BufferFlags flag : flags) {
            Preconditions.checkNotNull(flag);
            openCLFlags |= flag.flags;
            this.flags.add(flag);
        }

        this.parent = null;
        this.size = size;
        this.glBuffer = null;
        this.canRead = !this.flags.contains(BufferFlags.HOST_WRITE_ONLY) && !this.flags.contains(BufferFlags.NO_ACCESS);
        this.canWrite = !this.flags.contains(BufferFlags.HOST_READ_ONLY) && !this.flags.contains(BufferFlags.NO_ACCESS);

        try (MemoryStack substack = MemoryStack.stackPush()) {
            IntBuffer err = substack.mallocInt(1);
            handle = CL10.clCreateBuffer(Compute.instance().context, openCLFlags, size, err);

            ErrorUtils.check(err.get(0), "clCreateBuffer");
        }

        final long tmp = handle;

        this.cleanable = GarbageCollector.INSTANCE.cleaner.register(this, () -> CL10.clReleaseMemObject(tmp));
    }

    /**
     * Creates an OpenCL Buffer from host memory.
     *
     * @param hostMemoryBuffer NIO Buffer whose data will be copied to the OpenCL buffer.
     * @param flags {@link BufferFlags Buffer memory flags}
     * @param <B> NIO Buffer type
     * @author EΣrie
     */
    public <B extends java.nio.Buffer> Buffer(B hostMemoryBuffer, BufferFlags... flags) {
        Preconditions.checkNotNull(hostMemoryBuffer);
        Preconditions.checkNotNull(flags);
        Preconditions.checkArgument(flags.length != 0, "At least one flag must be provided.");

        super();

        long openCLFlags = CL10.CL_MEM_COPY_HOST_PTR;

        for (BufferFlags flag : flags) {
            Preconditions.checkNotNull(flag);
            openCLFlags |= flag.flags;
            this.flags.add(flag);
        }

        this.parent = null;
        this.size = Commands.byteLength(hostMemoryBuffer);
        Preconditions.checkArgument(size > 0, "The host memory buffer is empty.");
        this.glBuffer = null;
        this.canRead = !this.flags.contains(BufferFlags.HOST_WRITE_ONLY) && !this.flags.contains(BufferFlags.NO_ACCESS);
        this.canWrite = !this.flags.contains(BufferFlags.HOST_READ_ONLY) && !this.flags.contains(BufferFlags.NO_ACCESS);

        try (MemoryStack substack = MemoryStack.stackPush()) {
            IntBuffer err = substack.mallocInt(1);

            handle = switch (hostMemoryBuffer) {
                case ByteBuffer buffer -> CL10.clCreateBuffer(Compute.instance().context, openCLFlags, buffer, err);
                case ShortBuffer buffer -> CL10.clCreateBuffer(Compute.instance().context, openCLFlags, buffer, err);
                case IntBuffer buffer -> CL10.clCreateBuffer(Compute.instance().context, openCLFlags, buffer, err);
                case FloatBuffer buffer -> CL10.clCreateBuffer(Compute.instance().context, openCLFlags, buffer, err);
                case DoubleBuffer buffer -> CL10.clCreateBuffer(Compute.instance().context, openCLFlags, buffer, err);
                default -> throw new IllegalArgumentException("Unsupported host memory buffer type.");
            };

            ErrorUtils.check(err.get(0), "clCreateBuffer");
        }

        final long tmp = handle;

        this.cleanable = GarbageCollector.INSTANCE.cleaner.register(this, () -> CL10.clReleaseMemObject(tmp));
    }

    /**
     * Create a sub-buffer
     *
     * @param parent Parent buffer. This buffer will be divided from said parent.
     * @param offset Exact byte offset in the parent. See {@link #alignSubBufferOffset(long)}.
     * @param size Size in bytes of the sub-buffer.
     * @param flags {@link BufferFlags Buffer memory flags}
     * @author EΣrie
     */
    public Buffer(Buffer parent, long offset, long size, BufferFlags... flags) {
        Preconditions.checkNotNull(parent);
        Preconditions.checkState(!parent.isClosed(), "Parent buffer is closed.");
        Preconditions.checkArgument(parent.parent == null, "Cannot subdivide a sub-buffer.");
        Preconditions.checkArgument(!parent.isGLObject(), "Cannot subdivide a shared GL buffer.");
        Preconditions.checkArgument(size > 0, "Sub-buffer size must be positive.");
        Preconditions.checkArgument(offset >= 0 && offset <= parent.size - size, "Sub-buffer is outside its parent.");
        long alignment = SUB_BUFFER_ALIGNMENT.get();
        Preconditions.checkArgument(offset % alignment == 0,
                "Sub-buffer offset %s must be a multiple of %s bytes. Use Buffer.alignSubBufferOffset(offset).", offset,
                alignment);
        Preconditions.checkNotNull(flags);
        Preconditions.checkArgument(flags.length != 0, "At least one flag must be provided.");

        super();

        long openCLFlags = 0;

        for (BufferFlags flag : flags) {
            Preconditions.checkNotNull(flag);

            for (BufferFlags parentFlag : parent.flags) {
                Preconditions.checkArgument(!parentFlag.isConflicting(flag));
            }

            openCLFlags |= flag.flags;
            this.flags.add(flag);
        }

        this.parent = parent;
        this.size = size;
        this.canRead = parent.canRead
                && !this.flags.contains(BufferFlags.HOST_WRITE_ONLY)
                && !this.flags.contains(BufferFlags.NO_ACCESS);
        this.canWrite = parent.canWrite
                && !this.flags.contains(BufferFlags.HOST_READ_ONLY)
                && !this.flags.contains(BufferFlags.NO_ACCESS);
        this.glBuffer = null;

        try (MemoryStack substack = MemoryStack.stackPush()) {
            IntBuffer err = substack.mallocInt(1);
            ByteBuffer region = substack.malloc(CLBufferRegion.SIZEOF);

            // This view belongs to the MemoryStack; do not free it independently.
            new CLBufferRegion(region).set(offset, size);

            handle = CL11.clCreateSubBuffer(parent.handle, openCLFlags, CL11.CL_BUFFER_CREATE_TYPE_REGION,
                    region.rewind(), err);

            ErrorUtils.check(err.get(0), "clCreateSubBuffer");
        }

        final long tmp = handle;

        this.cleanable = GarbageCollector.INSTANCE.cleaner.register(this, () -> CL10.clReleaseMemObject(tmp));

    }

    /**
     * Create an OpenCL Buffer from an OpenGL buffer.
     * This is necessary for GL sharing.
     *
     * @param glBuffer The OpenGL buffer.
     * @param flags {@link BufferFlags Buffer memory flags}
     * @author EΣrie
     */
    public Buffer(GLBuffer glBuffer, BufferFlags... flags) {
        Preconditions.checkNotNull(glBuffer);
        Preconditions.checkState(Compute.instance().glSharing, "OpenCL does not share the OpenGL context.");
        Preconditions.checkNotNull(flags);
        Preconditions.checkArgument(flags.length != 0, "At least one flag must be provided.");
        Preconditions.checkArgument(glBuffer.bufferID != 0, "Can't create buffer from a null GL buffer.");

        super();

        long openCLFlags = 0;

        for (BufferFlags flag : flags) {
            Preconditions.checkNotNull(flag);
            Preconditions.checkArgument(flag.ordinal() < 3, "Flag %s is not allowed for GL buffers.", flag);

            openCLFlags |= flag.flags;
            this.flags.add(flag);
        }

        this.parent = null;
        this.glBuffer = glBuffer;
        // GL buffers accept only kernel access flags.
        this.canRead = true;
        this.canWrite = true;

        int[] err = new int[1];

        this.handle = CL10GL.clCreateFromGLBuffer(Compute.instance().context, openCLFlags, glBuffer.bufferID, err);

        ErrorUtils.check(err[0], "clCreateFromGLBuffer");

        final long tmp = handle;

        this.cleanable = GarbageCollector.INSTANCE.cleaner.register(this, () -> CL10.clReleaseMemObject(tmp));
        try (MemoryStack substack = MemoryStack.stackPush()) {
            PointerBuffer bytes = substack.callocPointer(1);
            ErrorUtils.check(CL10.clGetMemObjectInfo(handle, CL10.CL_MEM_SIZE, bytes, null), "clGetMemObjectInfo");
            this.size = bytes.get(0);
        }
    }

    /**
     * Returns the first valid sub-buffer origin at or after the given byte offset.
     * Use the result both to size the parent and to place the sub-buffer.
     * Only the origin needs alignment. The length can be any positive byte count.
     *
     * @param offset Minimum byte offset from the beginning of the parent buffer.
     * @return Aligned byte offset valid for all devices in the context.
     * @throws IllegalArgumentException if the offset is negative
     * @throws ArithmeticException if the aligned offset does not fit in a long
     */
    public static long alignSubBufferOffset(long offset) {
        Preconditions.checkArgument(offset >= 0, "Negative sub-buffer offset.");
        long alignment = SUB_BUFFER_ALIGNMENT.get();
        long remainder = offset % alignment;
        return remainder == 0 ? offset : Math.addExact(offset, alignment - remainder);
    }

    /**
     * <p>Write data to the buffer from a float array.</p>
     *
     * @param stack MemoryStack
     * @param commandQueue The write operation will be enqueued on this {@link CommandQueue}.
     * @param data Data to write to the buffer.
     * @param offset Where to start the writing.
     * @param events What this operation depends on.
     * @return Event of the write operation.
     * @apiNote Do not call directly, only call from {@link CommandQueue}
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#write(MemoryStack, Buffer, float[], long, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#write(MemoryStack, Buffer, long, float[], CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#write(MemoryStack, Buffer, float[], boolean, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#write(MemoryStack, Buffer, float[], CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#write(Buffer, float[], long, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#write(Buffer, float[], boolean, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#write(Buffer, long, float[], CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#write(Buffer, float[], CommandQueue.Event...)
     * @implNote This operation is enqueued on the OpenCL {@link CommandQueue}
     * and ran when said queue is flushed with {@link CommandQueue.Event#execute()}
     * @throws NullPointerException If stack, data or commandQueue is null.
     * @throws IllegalArgumentException If data is empty, an attempt to write data beyond the buffer's end is made,
     * the commandQueue has already been closed, or when there has been a negative value passed in events.
     * @throws IllegalStateException When the buffer does not support writing.
     * @throws ComputeException if OpenCL reports an error
     * @author EΣrie
     */
    public long write(MemoryStack stack, CommandQueue commandQueue, float[] data, long offset,
            CommandQueue.Event... events) {
        return transfer(stack, commandQueue, true, data, true, offset, events);
    }

    /**
     * <p>Write data to the buffer from a double array.</p>
     *
     * @param stack MemoryStack
     * @param commandQueue The write operation will be enqueued on this {@link CommandQueue}.
     * @param data Data to write to the buffer.
     * @param offset Where to start the writing.
     * @param events What this operation depends on.
     * @return Event of the write operation.
     * @apiNote Do not call directly, only call from {@link CommandQueue}
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#write(MemoryStack, Buffer, double[], long, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#write(MemoryStack, Buffer, long, double[], CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#write(MemoryStack, Buffer, double[], boolean, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#write(MemoryStack, Buffer, double[], CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#write(Buffer, double[], long, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#write(Buffer, double[], boolean, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#write(Buffer, long, double[], CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#write(Buffer, double[], CommandQueue.Event...)
     * @implNote This operation is enqueued on the OpenCL {@link CommandQueue}
     * and ran when said queue is flushed with {@link CommandQueue.Event#execute()}
     * @throws NullPointerException If stack, data or commandQueue is null.
     * @throws IllegalArgumentException If data is empty, an attempt to write data beyond the buffer's end is made,
     * the commandQueue has already been closed, or when there has been a negative value passed in events.
     * @throws IllegalStateException When the buffer does not support writing.
     * @throws ComputeException if OpenCL reports an error
     * @author EΣrie
     * @throws ComputeException if OpenCL reports an error
     */
    public long write(MemoryStack stack, CommandQueue commandQueue, double[] data, long offset,
            CommandQueue.Event... events) {
        return transfer(stack, commandQueue, true, data, true, offset, events);
    }

    /**
     * <p>Write data to the buffer from a short array.</p>
     *
     * @param stack MemoryStack
     * @param commandQueue The write operation will be enqueued on this {@link CommandQueue}.
     * @param data Data to write to the buffer.
     * @param offset Where to start the writing.
     * @param events What this operation depends on.
     * @return Event of the write operation.
     * @apiNote Do not call directly, only call from {@link CommandQueue}
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#write(MemoryStack, Buffer, short[], long, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#write(MemoryStack, Buffer, long, short[], CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#write(MemoryStack, Buffer, short[], boolean, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#write(MemoryStack, Buffer, short[], CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#write(Buffer, short[], long, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#write(Buffer, short[], boolean, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#write(Buffer, long, short[], CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#write(Buffer, short[], CommandQueue.Event...)
     * @implNote This operation is enqueued on the OpenCL {@link CommandQueue}
     * and ran when said queue is flushed with {@link CommandQueue.Event#execute()}
     * @throws NullPointerException If stack, data or commandQueue is null.
     * @throws IllegalArgumentException If data is empty, an attempt to write data beyond the buffer's end is made,
     * the commandQueue has already been closed, or when there has been a negative value passed in events.
     * @throws IllegalStateException When the buffer does not support writing.
     * @throws ComputeException if OpenCL reports an error
     * @author EΣrie
     */
    public long write(MemoryStack stack, CommandQueue commandQueue, short[] data, long offset,
            CommandQueue.Event... events) {
        return transfer(stack, commandQueue, true, data, true, offset, events);
    }

    /**
     * <p>Write data to the buffer from an int array.</p>
     *
     * @param stack MemoryStack
     * @param commandQueue The write operation will be enqueued on this {@link CommandQueue}.
     * @param data Data to write to the buffer.
     * @param offset Where to start the writing.
     * @param events What this operation depends on.
     * @return Event of the write operation.
     * @apiNote Do not call directly, only call from {@link CommandQueue}
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#write(MemoryStack, Buffer, int[], long, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#write(MemoryStack, Buffer, long, int[], CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#write(MemoryStack, Buffer, int[], boolean, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#write(MemoryStack, Buffer, int[], CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#write(Buffer, int[], long, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#write(Buffer, int[], boolean, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#write(Buffer, long, int[], CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#write(Buffer, int[], CommandQueue.Event...)
     * @implNote This operation is enqueued on the OpenCL {@link CommandQueue}
     * and ran when said queue is flushed with {@link CommandQueue.Event#execute()}
     * @throws NullPointerException If stack, data or commandQueue is null.
     * @throws IllegalArgumentException If data is empty, an attempt to write data beyond the buffer's end is made,
     * the commandQueue has already been closed, or when there has been a negative value passed in events.
     * @throws IllegalStateException When the buffer does not support writing.
     * @throws ComputeException if OpenCL reports an error
     * @author EΣrie
     */
    public long write(MemoryStack stack, CommandQueue commandQueue, int[] data, long offset,
            CommandQueue.Event... events) {
        return transfer(stack, commandQueue, true, data, true, offset, events);
    }

    /**
     * <p>Write data to the buffer from a NIO Buffer.</p>
     *
     * @param stack MemoryStack
     * @param commandQueue The write operation will be enqueued on this {@link CommandQueue}.
     * @param data Data to write to the buffer.
     * @param blocking Is this a blocking operation?
     * @param offset Where to start the writing.
     * @param events What this operation depends on.
     * @param <B> Type of the NIO buffer this will fetch data from.
     * @return Event of the write operation.
     * @apiNote Do not call directly, only call from {@link CommandQueue}
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#write(MemoryStack, Buffer, java.nio.Buffer, long, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#write(MemoryStack, Buffer, long, java.nio.Buffer, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#write(MemoryStack, Buffer, java.nio.Buffer, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#write(MemoryStack, Buffer, java.nio.Buffer, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#write(Buffer, java.nio.Buffer, long, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#write(Buffer, java.nio.Buffer, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#write(Buffer, long, java.nio.Buffer, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#write(Buffer, java.nio.Buffer, CommandQueue.Event...)
     * @implNote This operation is enqueued on the OpenCL {@link CommandQueue}
     * and ran when said queue is flushed with {@link CommandQueue.Event#execute()}
     * @throws NullPointerException If stack, data or commandQueue is null.
     * @throws IllegalArgumentException If data is empty, an attempt to write data beyond the buffer's end is made,
     * the commandQueue has already been closed, or when there has been a negative value passed in events.
     * @throws IllegalStateException When the buffer does not support writing.
     * @throws ComputeException if OpenCL reports an error
     * @author EΣrie
     */
    public <B extends java.nio.Buffer> long write(MemoryStack stack, CommandQueue commandQueue, B data,
            boolean blocking, long offset, CommandQueue.Event... events) {
        return transfer(stack, commandQueue, true, data, blocking, offset, events);
    }

    /**
     * <p>Read data from the buffer and write it to a NIO Buffer.</p>
     *
     * @param stack MemoryStack
     * @param commandQueue The read operation will be enqueued on this {@link CommandQueue}.
     * @param target Buffer where data from the OpenCL buffer will be written to.
     * @param blocking Is this a blocking operation?
     * @param offset Where to start the reading.
     * @param events What this operation depends on.
     * @param <B> Type of the NIO buffer this will fetch data from.
     * @return Event of the read operation.
     * @apiNote Do not call directly, only call from {@link CommandQueue}
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#read(MemoryStack, Buffer, java.nio.Buffer, long, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#read(MemoryStack, Buffer, long, java.nio.Buffer, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#read(MemoryStack, Buffer, java.nio.Buffer, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#read(MemoryStack, Buffer, java.nio.Buffer, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#read(Buffer, java.nio.Buffer, long, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#read(Buffer, java.nio.Buffer, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#read(Buffer, long, java.nio.Buffer, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#read(Buffer, java.nio.Buffer, CommandQueue.Event...)
     * @implNote This operation is enqueued on the OpenCL {@link CommandQueue}
     * and ran when said queue is flushed with {@link CommandQueue.Event#execute()}
     * @throws NullPointerException If stack, data or commandQueue is null.
     * @throws IllegalArgumentException If the target buffer is too small,
     * the commandQueue has already been closed, or when there has been a negative value passed in events.
     * @throws IllegalStateException When the buffer does not support reading.
     * @throws ComputeException if OpenCL reports an error
     * @author EΣrie
     */
    public <B extends java.nio.Buffer> long read(MemoryStack stack, CommandQueue commandQueue, B target,
            boolean blocking, long offset, CommandQueue.Event... events) {
        return transfer(stack, commandQueue, false, target, blocking, offset, events);
    }

    /**
     * <p>Read data from the buffer and write it to a short array.</p>
     *
     * @param stack MemoryStack
     * @param commandQueue The read operation will be enqueued on this {@link CommandQueue}.
     * @param target Array where data from the OpenCL buffer will be written to.
     * @param offset Where to start the reading.
     * @param events What this operation depends on.
     * @return Event of the read operation.
     * @apiNote Do not call directly, only call from {@link CommandQueue}
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#read(MemoryStack, Buffer, short[], long, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#read(MemoryStack, Buffer, long, short[], CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#read(MemoryStack, Buffer, short[], boolean, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#read(MemoryStack, Buffer, short[], CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#read(Buffer, short[], long, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#read(Buffer, short[], boolean, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#read(Buffer, long, short[], CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#read(Buffer, short[], CommandQueue.Event...)
     * @implNote This operation is enqueued on the OpenCL {@link CommandQueue}
     * and ran when said queue is flushed with {@link CommandQueue.Event#execute()}
     * @throws NullPointerException If stack, data or commandQueue is null.
     * @throws IllegalArgumentException If the target array is too small,
     * the commandQueue has already been closed, or when there has been a negative value passed in events.
     * @throws IllegalStateException When the buffer does not support reading.
     * @throws ComputeException if OpenCL reports an error
     * @author EΣrie
     */
    public long read(MemoryStack stack, CommandQueue commandQueue, short[] target, long offset,
            CommandQueue.Event... events) {
        return transfer(stack, commandQueue, false, target, true, offset, events);
    }

    /**
     * <p>Read data from the buffer and write it to an int array.</p>
     *
     * @param stack MemoryStack
     * @param commandQueue The read operation will be enqueued on this {@link CommandQueue}.
     * @param target Array where data from the OpenCL buffer will be written to.
     * @param offset Where to start the reading.
     * @param events What this operation depends on.
     * @return Event of the read operation.
     * @apiNote Do not call directly, only call from {@link CommandQueue}
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#read(MemoryStack, Buffer, int[], long, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#read(MemoryStack, Buffer, long, int[], CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#read(MemoryStack, Buffer, int[], boolean, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#read(MemoryStack, Buffer, int[], CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#read(Buffer, int[], long, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#read(Buffer, int[], boolean, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#read(Buffer, long, int[], CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#read(Buffer, int[], CommandQueue.Event...)
     * @implNote This operation is enqueued on the OpenCL {@link CommandQueue}
     * and ran when said queue is flushed with {@link CommandQueue.Event#execute()}
     * @throws NullPointerException If stack, data or commandQueue is null.
     * @throws IllegalArgumentException If the target array is too small,
     * the commandQueue has already been closed, or when there has been a negative value passed in events.
     * @throws IllegalStateException When the buffer does not support reading.
     * @throws ComputeException if OpenCL reports an error
     * @author EΣrie
     */
    public long read(MemoryStack stack, CommandQueue commandQueue, int[] target, long offset,
            CommandQueue.Event... events) {
        return transfer(stack, commandQueue, false, target, true, offset, events);
    }

    /**
     * <p>Read data from the buffer and write it to a float array.</p>
     *
     * @param stack MemoryStack
     * @param commandQueue The read operation will be enqueued on this {@link CommandQueue}.
     * @param target Array where data from the OpenCL buffer will be written to.
     * @param offset Where to start the reading.
     * @param events What this operation depends on.
     * @return Event of the read operation.
     * @apiNote Do not call directly, only call from {@link CommandQueue}
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#read(MemoryStack, Buffer, float[], long, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#read(MemoryStack, Buffer, long, float[], CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#read(MemoryStack, Buffer, float[], boolean, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#read(MemoryStack, Buffer, float[], CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#read(Buffer, float[], long, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#read(Buffer, float[], boolean, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#read(Buffer, long, float[], CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#read(Buffer, float[], CommandQueue.Event...)
     * @implNote This operation is enqueued on the OpenCL {@link CommandQueue}
     * and ran when said queue is flushed with {@link CommandQueue.Event#execute()}
     * @throws NullPointerException If stack, data or commandQueue is null.
     * @throws IllegalArgumentException If the target array is too small,
     * the commandQueue has already been closed, or when there has been a negative value passed in events.
     * @throws IllegalStateException When the buffer does not support reading.
     * @throws ComputeException if OpenCL reports an error
     * @author EΣrie
     */
    public long read(MemoryStack stack, CommandQueue commandQueue, float[] target, long offset,
            CommandQueue.Event... events) {
        return transfer(stack, commandQueue, false, target, true, offset, events);
    }

    /**
     * <p>Read data from the buffer and write it to a double array.</p>
     *
     * @param stack MemoryStack
     * @param commandQueue The read operation will be enqueued on this {@link CommandQueue}.
     * @param target Array where data from the OpenCL buffer will be written to.
     * @param offset Where to start the reading.
     * @param events What this operation depends on.
     * @return Event of the read operation.
     * @apiNote Do not call directly, only call from {@link CommandQueue}
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#read(MemoryStack, Buffer, double[], long, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#read(MemoryStack, Buffer, long, double[], CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#read(MemoryStack, Buffer, double[], boolean, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#read(MemoryStack, Buffer, double[], CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#read(Buffer, double[], long, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#read(Buffer, double[], boolean, CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#read(Buffer, long, double[], CommandQueue.Event...)
     * @see com.cleanroommc.cleanroom.compute.cmd.BufferCommands#read(Buffer, double[], CommandQueue.Event...)
     * @implNote This operation is enqueued on the OpenCL {@link CommandQueue}
     * and ran when said queue is flushed with {@link CommandQueue.Event#execute()}
     * @throws NullPointerException If stack, data or commandQueue is null.
     * @throws IllegalArgumentException If the target array is too small,
     * the commandQueue has already been closed, or when there has been a negative value passed in events.
     * @throws IllegalStateException When the buffer does not support reading.
     * @throws ComputeException if OpenCL reports an error
     * @author EΣrie
     */
    public long read(MemoryStack stack, CommandQueue commandQueue, double[] target, long offset,
            CommandQueue.Event... events) {
        return transfer(stack, commandQueue, false, target, true, offset, events);
    }

    /**
     * <p>Closes the buffer and frees the memory.</p>
     * <p>The buffer will be removed from the reference graph.</p>
     *
     * @see SmartPointer#close()
     * @author EΣrie
     */
    @Override
    public void close() {
        super.close();
        cleanable.clean();
    }

    /**
     * @return Is this a GL shared buffer or not?
     */
    public boolean isGLObject() {
        return glBuffer != null;
    }

    private long transfer(MemoryStack stack, CommandQueue queue, boolean write, Object data, boolean blocking,
            long offset, CommandQueue.Event... dependencies) {
        if (write) {
            Preconditions.checkState(canWrite, "Attempted to write to a read-only or no-access buffer.");
        } else {
            Preconditions.checkState(canRead, "Attempted to read from a write-only or no-access buffer.");
        }
        long length = Commands.byteLength(data);
        Preconditions.checkArgument(length > 0, "Attempted to transfer no data.");
        Preconditions.checkArgument(offset >= 0 && offset <= size - length,
                "A transfer of %s bytes at %s does not fit a buffer of %s bytes.", length, offset, size);
        long queueHandle = queue.commandQueue;
        return Commands.enqueue(stack, queue, write ? "clEnqueueWriteBuffer" : "clEnqueueReadBuffer",
                isGLObject() ? new long[] { handle } : new long[0], blocking ? null : data, dependencies, (frame,
                        waitList, event) -> {
                    if (write) {
                        return switch (data) {
                            case ByteBuffer bytes ->
                                    CL10.clEnqueueWriteBuffer(queueHandle, handle, blocking, offset, bytes, waitList,
                                            event);
                            case ShortBuffer shorts ->
                                    CL10.clEnqueueWriteBuffer(queueHandle, handle, blocking, offset, shorts, waitList,
                                            event);
                            case IntBuffer ints ->
                                    CL10.clEnqueueWriteBuffer(queueHandle, handle, blocking, offset, ints, waitList,
                                            event);
                            case FloatBuffer floats ->
                                    CL10.clEnqueueWriteBuffer(queueHandle, handle, blocking, offset, floats, waitList,
                                            event);
                            case DoubleBuffer doubles ->
                                    CL10.clEnqueueWriteBuffer(queueHandle, handle, blocking, offset, doubles, waitList,
                                            event);
                            case short[] shorts ->
                                    CL10.clEnqueueWriteBuffer(queueHandle, handle, blocking, offset, shorts, waitList,
                                            event);
                            case int[] ints ->
                                    CL10.clEnqueueWriteBuffer(queueHandle, handle, blocking, offset, ints, waitList,
                                            event);
                            case float[] floats ->
                                    CL10.clEnqueueWriteBuffer(queueHandle, handle, blocking, offset, floats, waitList,
                                            event);
                            case double[] doubles ->
                                    CL10.clEnqueueWriteBuffer(queueHandle, handle, blocking, offset, doubles, waitList,
                                            event);
                            default -> throw new IllegalArgumentException("Unsupported data type: " + data.getClass());
                        };
                    }
                    return switch (data) {
                        case ByteBuffer bytes ->
                                CL10.clEnqueueReadBuffer(queueHandle, handle, blocking, offset, bytes, waitList, event);
                        case ShortBuffer shorts ->
                                CL10.clEnqueueReadBuffer(queueHandle, handle, blocking, offset, shorts, waitList,
                                        event);
                        case IntBuffer ints ->
                                CL10.clEnqueueReadBuffer(queueHandle, handle, blocking, offset, ints, waitList, event);
                        case FloatBuffer floats ->
                                CL10.clEnqueueReadBuffer(queueHandle, handle, blocking, offset, floats, waitList,
                                        event);
                        case DoubleBuffer doubles ->
                                CL10.clEnqueueReadBuffer(queueHandle, handle, blocking, offset, doubles, waitList,
                                        event);
                        case short[] shorts ->
                                CL10.clEnqueueReadBuffer(queueHandle, handle, blocking, offset, shorts, waitList,
                                        event);
                        case int[] ints ->
                                CL10.clEnqueueReadBuffer(queueHandle, handle, blocking, offset, ints, waitList, event);
                        case float[] floats ->
                                CL10.clEnqueueReadBuffer(queueHandle, handle, blocking, offset, floats, waitList,
                                        event);
                        case double[] doubles ->
                                CL10.clEnqueueReadBuffer(queueHandle, handle, blocking, offset, doubles, waitList,
                                        event);
                        default -> throw new IllegalArgumentException("Unsupported data type: " + data.getClass());
                    };
                });
    }

}
