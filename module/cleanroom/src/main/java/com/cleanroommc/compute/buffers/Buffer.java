package com.cleanroommc.compute.buffers;

import com.cleanroommc.compute.Compute;
import com.cleanroommc.compute.cmd.CommandQueue;
import com.cleanroommc.compute.errors.BufferError;
import com.cleanroommc.compute.smrtptr.GarbageCollector;
import com.cleanroommc.compute.smrtptr.SmartPointer;
import com.cleanroommc.kirino.gl.buffer.GLBuffer;
import com.google.common.base.Preconditions;
import com.google.common.base.Supplier;
import com.google.common.base.Suppliers;
import com.google.common.math.LongMath;
import it.unimi.dsi.fastutil.objects.ObjectArraySet;
import it.unimi.dsi.fastutil.objects.ReferenceArrayList;
import org.jspecify.annotations.Nullable;
import org.lwjgl.PointerBuffer;
import org.lwjgl.opencl.CL10;
import org.lwjgl.opencl.CL10GL;
import org.lwjgl.opencl.CL11;
import org.lwjgl.opencl.CLBufferRegion;
import org.lwjgl.system.MemoryStack;

import java.awt.*;
import java.lang.ref.Cleaner;
import java.nio.*;
import java.util.List;
import java.util.Set;

/**
 * OpenCL Buffer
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
            if (error != CL10.CL_SUCCESS)
                throw new BufferError("Cannot query CL_DEVICE_MEM_BASE_ADDR_ALIGN (OpenCL error " + error + ").");
            if (bits[0] == 0)
                throw new BufferError("Device " + device.handle() + " reported zero sub-buffer alignment.");
            long required = Integer.toUnsignedLong(bits[0]);
            alignmentBits = Math.multiplyExact(alignmentBits / LongMath.gcd(alignmentBits, required), required);
        }
        return alignmentBits / Byte.SIZE;
    });

    private final Cleaner.Cleanable cleanable;
    private final @Nullable Buffer parent;
    private final List<Buffer> children = new ReferenceArrayList<>();
    /**
     * The actual OpenCL Buffer
     */
    public final long handle;
    /**
     * Size of this buffer.
     */
    public final long size;
    private final Set<BufferFlags> flags = new ObjectArraySet<>();
    private final @Nullable GLBuffer glBuffer;
    /**
     * Is this Buffer readable?
     */
    public final boolean canRead;
    /**
     * Is this Buffer writable?
     */
    public final boolean canWrite;

    /**
     * Creates an OpenCL Buffer
     * @param stack MemoryStack
     * @param size length of the buffer in bytes
     * @param flags {@link BufferFlags Buffer memory flags}
     * @author EΣrie
     */
    public Buffer(MemoryStack stack, long size, BufferFlags... flags) {
        Preconditions.checkNotNull(stack);
        Preconditions.checkArgument(size != 0, "Size can not be equal to 0.");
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

            switch (err.get(0)) {
                case CL10.CL_INVALID_CONTEXT -> throw new IllegalStateException("Can't create buffer, invalid context. This should not hapen. Something is seriously wrong.");
                case CL10.CL_INVALID_VALUE -> throw new IllegalArgumentException("Can't create buffer, invalid provided flags.");
                case CL10.CL_MEM_OBJECT_ALLOCATION_FAILURE -> throw new BufferError("Can't create buffer, allocation failed.");
                case CL10.CL_OUT_OF_RESOURCES, CL10.CL_OUT_OF_HOST_MEMORY -> throw new OutOfMemoryError("Not enough resources available to create a buffer.");
            }
        }

        final long tmp = handle;

        this.cleanable = GarbageCollector.INSTANCE.cleaner.register(this,
            GarbageCollector.INSTANCE.deletionTask(() -> CL10.clReleaseMemObject(tmp))
        );
    }

    /**
     * Creates an OpenCL Buffer from host memory.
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
        this.size = switch (hostMemoryBuffer) {
            case ByteBuffer buffer -> buffer.remaining();
            case ShortBuffer buffer -> (long) buffer.remaining() * Short.BYTES;
            case IntBuffer buffer -> (long) buffer.remaining() * Integer.BYTES;
            case FloatBuffer buffer -> (long) buffer.remaining() * Float.BYTES;
            case DoubleBuffer buffer -> (long) buffer.remaining() * Double.BYTES;
            default -> throw new IllegalArgumentException("Unsupported host memory buffer type.");
        };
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

            switch (err.get(0)) {
                case CL10.CL_INVALID_CONTEXT -> throw new IllegalStateException("Can't create buffer, invalid context. This should not hapen. Something is seriously wrong.");
                case CL10.CL_INVALID_VALUE -> throw new IllegalArgumentException("Can't create buffer, invalid provided flags.");
                case CL10.CL_INVALID_HOST_PTR -> throw new IllegalArgumentException("Can't create buffer, invalid host memory buffer.");
                case CL10.CL_MEM_OBJECT_ALLOCATION_FAILURE -> throw new BufferError("Can't create buffer, allocation failed.");
                case CL10.CL_OUT_OF_RESOURCES, CL10.CL_OUT_OF_HOST_MEMORY -> throw new OutOfMemoryError("Not enough resources available to create a buffer.");
            }
        }

        final long tmp = handle;

        this.cleanable = GarbageCollector.INSTANCE.cleaner.register(this,
            GarbageCollector.INSTANCE.deletionTask(() -> CL10.clReleaseMemObject(tmp))
        );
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
     * Create a sub-buffer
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
        Preconditions.checkArgument(size > 0, "Sub-buffer size must be positive.");
        Preconditions.checkArgument(offset >= 0 && offset <= (parent.isGLObject() ? Long.MAX_VALUE : parent.size) - size,
                "Sub-buffer is outside its parent.");
        long alignment = SUB_BUFFER_ALIGNMENT.get();
        Preconditions.checkArgument(offset % alignment == 0,
                "Sub-buffer offset %s must be a multiple of %s bytes. Use Buffer.alignSubBufferOffset(offset).", offset, alignment);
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
        this.canRead = parent.canRead && !this.flags.contains(BufferFlags.HOST_WRITE_ONLY) && !this.flags.contains(BufferFlags.NO_ACCESS);
        this.canWrite = parent.canWrite && !this.flags.contains(BufferFlags.HOST_READ_ONLY) && !this.flags.contains(BufferFlags.NO_ACCESS);

        try (MemoryStack substack = stack.push()) {
            IntBuffer err = substack.mallocInt(1);
            ByteBuffer region = substack.malloc(CLBufferRegion.SIZEOF);

            // This view belongs to the MemoryStack; do not free it independently.
            new CLBufferRegion(region).set(offset, size);

            handle = CL11.clCreateSubBuffer(parent.handle, openCLFlags, CL11.CL_BUFFER_CREATE_TYPE_REGION, region, err);

            switch (err.get(0)) {
                case CL10.CL_SUCCESS -> Preconditions.checkState(handle != 0, "OpenCL returned a null sub-buffer.");
                case CL11.CL_MISALIGNED_SUB_BUFFER_OFFSET ->
                    throw new IllegalArgumentException("OpenCL rejected sub-buffer offset " + offset + " (alignment " + alignment + " bytes).");
                case CL10.CL_INVALID_VALUE, CL10.CL_INVALID_BUFFER_SIZE, CL10.CL_INVALID_MEM_OBJECT ->
                    throw new IllegalArgumentException("Invalid sub-buffer region, parent or flags (OpenCL error " + err.get(0) + ").");
                case CL10.CL_MEM_OBJECT_ALLOCATION_FAILURE -> throw new BufferError("Can't create buffer, allocation failed.");
                case CL10.CL_OUT_OF_RESOURCES, CL10.CL_OUT_OF_HOST_MEMORY -> throw new OutOfMemoryError("Not enough resources available to create a buffer.");
                default -> throw new BufferError("clCreateSubBuffer failed with OpenCL error " + err.get(0));
            }
        }

        final long tmp = handle;

        this.cleanable = GarbageCollector.INSTANCE.cleaner.register(this,
            GarbageCollector.INSTANCE.deletionTask(() -> CL10.clReleaseMemObject(tmp))
        );

        this.parent.children.add(this);
    }

    /**
     * Create an OpenCL Buffer.
     * @param size Size of the buffer in bytes.
     * @param flags {@link BufferFlags Buffer memory flags}
     * @author EΣrie
     */
    public Buffer(long size, BufferFlags... flags) {
        Preconditions.checkArgument(size != 0, "Size can not be equal to 0.");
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

            switch (err.get(0)) {
                case CL10.CL_INVALID_CONTEXT -> throw new IllegalStateException("Can't create buffer, invalid context. This should not hapen. Something is seriously wrong.");
                case CL10.CL_INVALID_VALUE -> throw new IllegalArgumentException("Can't create buffer, invalid provided flags.");
                case CL10.CL_MEM_OBJECT_ALLOCATION_FAILURE -> throw new BufferError("Can't create buffer, allocation failed.");
                case CL10.CL_OUT_OF_RESOURCES, CL10.CL_OUT_OF_HOST_MEMORY -> throw new OutOfMemoryError("Not enough resources available to create a buffer.");
            }
        }

        final long tmp = handle;

        this.cleanable = GarbageCollector.INSTANCE.cleaner.register(this,
            GarbageCollector.INSTANCE.deletionTask(() -> CL10.clReleaseMemObject(tmp))
        );
    }

    /**
     * Creates an OpenCL Buffer from host memory.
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
        this.size = switch (hostMemoryBuffer) {
            case ByteBuffer buffer -> buffer.remaining();
            case ShortBuffer buffer -> (long) buffer.remaining() * Short.BYTES;
            case IntBuffer buffer -> (long) buffer.remaining() * Integer.BYTES;
            case FloatBuffer buffer -> (long) buffer.remaining() * Float.BYTES;
            case DoubleBuffer buffer -> (long) buffer.remaining() * Double.BYTES;
            default -> throw new IllegalArgumentException("Unsupported host memory buffer type.");
        };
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

            switch (err.get(0)) {
                case CL10.CL_INVALID_CONTEXT -> throw new IllegalStateException("Can't create buffer, invalid context. This should not hapen. Something is seriously wrong.");
                case CL10.CL_INVALID_VALUE -> throw new IllegalArgumentException("Can't create buffer, invalid provided flags.");
                case CL10.CL_INVALID_HOST_PTR -> throw new IllegalArgumentException("Can't create buffer, invalid host memory buffer.");
                case CL10.CL_MEM_OBJECT_ALLOCATION_FAILURE -> throw new BufferError("Can't create buffer, allocation failed.");
                case CL10.CL_OUT_OF_RESOURCES, CL10.CL_OUT_OF_HOST_MEMORY -> throw new OutOfMemoryError("Not enough resources available to create a buffer.");
            }
        }

        final long tmp = handle;

        this.cleanable = GarbageCollector.INSTANCE.cleaner.register(this,
            GarbageCollector.INSTANCE.deletionTask(() -> CL10.clReleaseMemObject(tmp))
        );
    }

    /**
     * Create a sub-buffer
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
        Preconditions.checkArgument(size > 0, "Sub-buffer size must be positive.");
        Preconditions.checkArgument(offset >= 0 && offset <= (parent.isGLObject() ? Long.MAX_VALUE : parent.size) - size,
                "Sub-buffer is outside its parent.");
        long alignment = SUB_BUFFER_ALIGNMENT.get();
        Preconditions.checkArgument(offset % alignment == 0,
                "Sub-buffer offset %s must be a multiple of %s bytes. Use Buffer.alignSubBufferOffset(offset).", offset, alignment);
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
        this.canRead = parent.canRead && !this.flags.contains(BufferFlags.HOST_WRITE_ONLY) && !this.flags.contains(BufferFlags.NO_ACCESS);
        this.canWrite = parent.canWrite && !this.flags.contains(BufferFlags.HOST_READ_ONLY) && !this.flags.contains(BufferFlags.NO_ACCESS);
        this.glBuffer = null;

        try (MemoryStack substack = MemoryStack.stackPush()) {
            IntBuffer err = substack.mallocInt(1);
            ByteBuffer region = substack.malloc(CLBufferRegion.SIZEOF);

            // This view belongs to the MemoryStack; do not free it independently.
            new CLBufferRegion(region).set(offset, size);

            handle = CL11.clCreateSubBuffer(parent.handle, openCLFlags, CL11.CL_BUFFER_CREATE_TYPE_REGION, region.rewind(), err);

            switch (err.get(0)) {
                case CL10.CL_SUCCESS -> Preconditions.checkState(handle != 0, "OpenCL returned a null sub-buffer.");
                case CL11.CL_MISALIGNED_SUB_BUFFER_OFFSET ->
                    throw new IllegalArgumentException("OpenCL rejected sub-buffer offset " + offset + " (alignment " + alignment + " bytes).");
                case CL10.CL_INVALID_VALUE, CL10.CL_INVALID_BUFFER_SIZE, CL10.CL_INVALID_MEM_OBJECT ->
                    throw new IllegalArgumentException("Invalid sub-buffer region, parent or flags (OpenCL error " + err.get(0) + ").");
                case CL10.CL_MEM_OBJECT_ALLOCATION_FAILURE -> throw new BufferError("Can't create buffer, allocation failed.");
                case CL10.CL_OUT_OF_RESOURCES, CL10.CL_OUT_OF_HOST_MEMORY -> throw new OutOfMemoryError("Not enough resources available to create a buffer.");
                default -> throw new BufferError("clCreateSubBuffer failed with OpenCL error " + err.get(0));
            }
        }

        final long tmp = handle;

        this.cleanable = GarbageCollector.INSTANCE.cleaner.register(this,
            GarbageCollector.INSTANCE.deletionTask(() -> CL10.clReleaseMemObject(tmp))
        );

        this.parent.children.add(this);
    }

    /**
     * Create an OpenCL Buffer from an OpenGL buffer.
     * This is necessary for GL sharing.
     * @param glBuffer The OpenGL buffer.
     * @param flags {@link BufferFlags Buffer memory flags}
     * @author EΣrie
     */
    public Buffer(GLBuffer glBuffer, BufferFlags... flags) {
        Preconditions.checkNotNull(glBuffer);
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
        this.size = -1;
        this.glBuffer = glBuffer;
        // GL buffers accept only kernel access flags.
        this.canRead = true;
        this.canWrite = true;

        int[] err = new int[1];

        this.handle = CL10GL.clCreateFromGLBuffer(
            Compute.instance().context,
            openCLFlags,
            glBuffer.bufferID,
            err
        );

        switch (err[0]) {
            case CL10.CL_INVALID_CONTEXT -> throw new IllegalStateException("Can't create buffer, invalid context. This should not hapen. Something is seriously wrong.");
            case CL10.CL_INVALID_VALUE -> throw new IllegalArgumentException("Can't create buffer, invalid provided flags, most likely conflicting with the GL buffer's.");
            case CL10GL.CL_INVALID_GL_OBJECT -> throw new BufferError("Can't create buffer, invalid gl object.");
            case CL10.CL_OUT_OF_RESOURCES, CL10.CL_OUT_OF_HOST_MEMORY -> throw new OutOfMemoryError("Not enough resources available to create a buffer.");
        }

        final long tmp = handle;

        this.cleanable = GarbageCollector.INSTANCE.cleaner.register(this,
            GarbageCollector.INSTANCE.deletionTask(() -> CL10.clReleaseMemObject(tmp))
        );
    }

    /**
     * <p>Write data to the buffer from a float array.</p>
     * @param stack MemoryStack
     * @param commandQueue The write operation will be enqueued on this {@link CommandQueue}.
     * @param data Data to write to the buffer.
     * @param offset Where to start the writing.
     * @param events What this operation depends on.
     * @return Event of the write operation.
     * @apiNote Do not call directly, only call from {@link CommandQueue}
     * @see com.cleanroommc.compute.cmd.BufferCommands#write(MemoryStack, Buffer, float[], long, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#write(MemoryStack, Buffer, long, float[], CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#write(MemoryStack, Buffer, float[], boolean, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#write(MemoryStack, Buffer, float[], CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#write(Buffer, float[], long, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#write(Buffer, float[], boolean, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#write(Buffer, long, float[], CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#write(Buffer, float[], CommandQueue.Event...)
     * @implNote This operation is enqueued on the OpenCL {@link CommandQueue}
     * and ran when said queue is flushed with {@link CommandQueue.Event#execute()}
     * @throws NullPointerException If stack, data or commandQueue is null.
     * @throws IllegalArgumentException If data is empty, an attempt to write data beyond the buffer's end is made,
     * the commandQueue has already been closed, or when there has been a negative value passed in events.
     * @throws IllegalStateException When the buffer does not support writing.
     * @throws BufferError Either when: this buffer is an invalid memory object, one or more events is invalid, or when
     * the sub-buffer offset is misaligned.
     * @throws OutOfMemoryError When there is not enough memory available to write to the buffer.
     * @author EΣrie
     */
    public long write(MemoryStack stack, CommandQueue commandQueue,
                      float [] data,
                      long offset, CommandQueue.Event... events) throws
        NullPointerException, IllegalArgumentException,
        IllegalStateException, BufferError, OutOfMemoryError {
        final int sizeof = 4;

        Preconditions.checkNotNull(stack);
        Preconditions.checkNotNull(data);
        Preconditions.checkArgument(data.length > 0, "Attempted to write data of size 0.");
        if (glBuffer == null) Preconditions.checkArgument(offset + ((long) data.length * sizeof) <= size,
            "Attempted to write more data than the buffer can hold.");
        Preconditions.checkState(canWrite, "Attempted to write to read-only or no-access buffer");
        Preconditions.checkArgument(!commandQueue.isClosed());

        try (MemoryStack substack = stack.push()) {
            PointerBuffer dependencies;
            if (events.length > 0) {
                dependencies = substack.mallocPointer(events.length);
                dependencies.put(CommandQueue.eventIDs(events));
                dependencies.rewind();
            } else {
                dependencies = null;
            }
            PointerBuffer event = substack.mallocPointer(1);
            if (glBuffer != null)
                dependencies = acquireGLObjects(substack, commandQueue, dependencies, event, events);
            checkBufferWriteErrors(CL10.clEnqueueWriteBuffer(commandQueue.commandQueue, handle,
                    true, offset, data, dependencies, event));
            if (glBuffer == null)
                for (CommandQueue.Event dependency : events)
                    dependency.close();
            else if (dependencies != null)
                releaseGLObjects(commandQueue, dependencies, event);
            return event.get(0);
        }
    }

    /**
     * <p>Write data to the buffer from a double array.</p>
     * @param stack MemoryStack
     * @param commandQueue The write operation will be enqueued on this {@link CommandQueue}.
     * @param data Data to write to the buffer.
     * @param offset Where to start the writing.
     * @param events What this operation depends on.
     * @return Event of the write operation.
     * @apiNote Do not call directly, only call from {@link CommandQueue}
     * @see com.cleanroommc.compute.cmd.BufferCommands#write(MemoryStack, Buffer, double[], long, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#write(MemoryStack, Buffer, long, double[], CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#write(MemoryStack, Buffer, double[], boolean, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#write(MemoryStack, Buffer, double[], CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#write(Buffer, double[], long, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#write(Buffer, double[], boolean, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#write(Buffer, long, double[], CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#write(Buffer, double[], CommandQueue.Event...)
     * @implNote This operation is enqueued on the OpenCL {@link CommandQueue}
     * and ran when said queue is flushed with {@link CommandQueue.Event#execute()}
     * @throws NullPointerException If stack, data or commandQueue is null.
     * @throws IllegalArgumentException If data is empty, an attempt to write data beyond the buffer's end is made,
     * the commandQueue has already been closed, or when there has been a negative value passed in events.
     * @throws IllegalStateException When the buffer does not support writing.
     * @throws BufferError Either when: this buffer is an invalid memory object, one or more events is invalid, or when
     * the sub-buffer offset is misaligned.
     * @author EΣrie
     * @throws OutOfMemoryError When there is not enough memory available to write to the buffer.
     */
    public long write(MemoryStack stack, CommandQueue commandQueue,
                      double [] data,
                      long offset, CommandQueue.Event... events) throws
        NullPointerException, IllegalArgumentException,
        IllegalStateException, BufferError, OutOfMemoryError {
        final int sizeof = 8;

        Preconditions.checkNotNull(stack);
        Preconditions.checkNotNull(data);
        Preconditions.checkArgument(data.length > 0, "Attempted to write data of size 0.");
        if (glBuffer == null) Preconditions.checkArgument(offset + ((long) data.length * sizeof) <= size,
            "Attempted to write more data than the buffer can hold.");
        Preconditions.checkState(canWrite, "Attempted to write to read-only or no-access buffer");
        Preconditions.checkArgument(!commandQueue.isClosed());

        try (MemoryStack substack = stack.push()) {
            PointerBuffer dependencies;
            if (events.length > 0) {
                dependencies = substack.mallocPointer(events.length);
                dependencies.put(CommandQueue.eventIDs(events));
                dependencies.rewind();
            } else {
                dependencies = null;
            }
            PointerBuffer event = substack.mallocPointer(1);
            if (glBuffer != null)
                dependencies = acquireGLObjects(substack, commandQueue, dependencies, event, events);
            checkBufferWriteErrors(CL10.clEnqueueWriteBuffer(commandQueue.commandQueue, handle, true, offset, data, dependencies, event));
            if (glBuffer == null)
                for (CommandQueue.Event dependency : events)
                    dependency.close();
            else if (dependencies != null)
                releaseGLObjects(commandQueue, dependencies, event);
            return event.get(0);
        }
    }

    /**
     * <p>Write data to the buffer from a short array.</p>
     * @param stack MemoryStack
     * @param commandQueue The write operation will be enqueued on this {@link CommandQueue}.
     * @param data Data to write to the buffer.
     * @param offset Where to start the writing.
     * @param events What this operation depends on.
     * @return Event of the write operation.
     * @apiNote Do not call directly, only call from {@link CommandQueue}
     * @see com.cleanroommc.compute.cmd.BufferCommands#write(MemoryStack, Buffer, short[], long, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#write(MemoryStack, Buffer, long, short[], CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#write(MemoryStack, Buffer, short[], boolean, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#write(MemoryStack, Buffer, short[], CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#write(Buffer, short[], long, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#write(Buffer, short[], boolean, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#write(Buffer, long, short[], CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#write(Buffer, short[], CommandQueue.Event...)
     * @implNote This operation is enqueued on the OpenCL {@link CommandQueue}
     * and ran when said queue is flushed with {@link CommandQueue.Event#execute()}
     * @throws NullPointerException If stack, data or commandQueue is null.
     * @throws IllegalArgumentException If data is empty, an attempt to write data beyond the buffer's end is made,
     * the commandQueue has already been closed, or when there has been a negative value passed in events.
     * @throws IllegalStateException When the buffer does not support writing.
     * @throws BufferError Either when: this buffer is an invalid memory object, one or more events is invalid, or when
     * the sub-buffer offset is misaligned.
     * @throws OutOfMemoryError When there is not enough memory available to write to the buffer.
     * @author EΣrie
     */
    public long write(MemoryStack stack, CommandQueue commandQueue, short [] data, long offset, CommandQueue.Event... events) {
        final int sizeof = 2;

        Preconditions.checkNotNull(stack);
        Preconditions.checkNotNull(data);
        Preconditions.checkArgument(data.length > 0, "Attempted to write data of size 0.");
        if (glBuffer == null) Preconditions.checkArgument(offset + ((long) data.length * sizeof) <= size, "Attempted to write more data than the buffer can hold.");
        Preconditions.checkState(canWrite, "Attempted to write to read-only or no-access buffer");
        Preconditions.checkArgument(!commandQueue.isClosed());

        try (MemoryStack substack = stack.push()) {
            PointerBuffer dependencies;
            if (events.length > 0) {
                dependencies = substack.mallocPointer(events.length);
                dependencies.put(CommandQueue.eventIDs(events));
                dependencies.rewind();
            } else {
                dependencies = null;
            }
            PointerBuffer event = substack.mallocPointer(1);
            if (glBuffer != null)
                dependencies = acquireGLObjects(substack, commandQueue, dependencies, event, events);
            checkBufferWriteErrors(CL10.clEnqueueWriteBuffer(commandQueue.commandQueue, handle, true, offset, data, dependencies, event));
            if (glBuffer == null)
                for (CommandQueue.Event dependency : events)
                    dependency.close();
            else if (dependencies != null)
                releaseGLObjects(commandQueue, dependencies, event);
            return event.get(0);
        }
    }

    /**
     * <p>Write data to the buffer from an int array.</p>
     * @param stack MemoryStack
     * @param commandQueue The write operation will be enqueued on this {@link CommandQueue}.
     * @param data Data to write to the buffer.
     * @param offset Where to start the writing.
     * @param events What this operation depends on.
     * @return Event of the write operation.
     * @apiNote Do not call directly, only call from {@link CommandQueue}
     * @see com.cleanroommc.compute.cmd.BufferCommands#write(MemoryStack, Buffer, int[], long, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#write(MemoryStack, Buffer, long, int[], CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#write(MemoryStack, Buffer, int[], boolean, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#write(MemoryStack, Buffer, int[], CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#write(Buffer, int[], long, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#write(Buffer, int[], boolean, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#write(Buffer, long, int[], CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#write(Buffer, int[], CommandQueue.Event...)
     * @implNote This operation is enqueued on the OpenCL {@link CommandQueue}
     * and ran when said queue is flushed with {@link CommandQueue.Event#execute()}
     * @throws NullPointerException If stack, data or commandQueue is null.
     * @throws IllegalArgumentException If data is empty, an attempt to write data beyond the buffer's end is made,
     * the commandQueue has already been closed, or when there has been a negative value passed in events.
     * @throws IllegalStateException When the buffer does not support writing.
     * @throws BufferError Either when: this buffer is an invalid memory object, one or more events is invalid, or when
     * the sub-buffer offset is misaligned.
     * @throws OutOfMemoryError When there is not enough memory available to write to the buffer.
     * @author EΣrie
     */
    public long write(MemoryStack stack, CommandQueue commandQueue, int [] data, long offset, CommandQueue.Event... events) {
        final int sizeof = 4;

        Preconditions.checkNotNull(stack);
        Preconditions.checkNotNull(data);
        Preconditions.checkArgument(data.length > 0, "Attempted to write data of size 0.");
        if (glBuffer == null) Preconditions.checkArgument(offset + ((long) data.length * sizeof) <= size, "Attempted to write more data than the buffer can hold.");
        Preconditions.checkState(canWrite, "Attempted to write to read-only or no-access buffer");
        Preconditions.checkArgument(!commandQueue.isClosed());

        try (MemoryStack substack = stack.push()) {
            PointerBuffer dependencies;
            if (events.length > 0) {
                dependencies = substack.mallocPointer(events.length);
                dependencies.put(CommandQueue.eventIDs(events));
                dependencies.rewind();
            } else {
                dependencies = null;
            }
            PointerBuffer event = substack.mallocPointer(1);
            if (glBuffer != null)
                dependencies = acquireGLObjects(substack, commandQueue, dependencies, event, events);
            checkBufferWriteErrors(CL10.clEnqueueWriteBuffer(commandQueue.commandQueue, handle, true, offset, data, dependencies, event));
            if (glBuffer == null)
                for (CommandQueue.Event dependency : events)
                    dependency.close();
            else if (dependencies != null)
                releaseGLObjects(commandQueue, dependencies, event);
            return event.get(0);
        }
    }

    /**
     * <p>Write data to the buffer from a NIO Buffer.</p>
     * @param stack MemoryStack
     * @param commandQueue The write operation will be enqueued on this {@link CommandQueue}.
     * @param data Data to write to the buffer.
     * @param blocking Is this a blocking operation?
     * @param offset Where to start the writing.
     * @param events What this operation depends on.
     * @param <B> Type of the NIO buffer this will fetch data from.
     * @return Event of the write operation.
     * @apiNote Do not call directly, only call from {@link CommandQueue}
     * @see com.cleanroommc.compute.cmd.BufferCommands#write(MemoryStack, Buffer, java.nio.Buffer, long, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#write(MemoryStack, Buffer, long, java.nio.Buffer, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#write(MemoryStack, Buffer, java.nio.Buffer, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#write(MemoryStack, Buffer, java.nio.Buffer, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#write(Buffer, java.nio.Buffer, long, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#write(Buffer, java.nio.Buffer, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#write(Buffer, long, java.nio.Buffer, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#write(Buffer, java.nio.Buffer, CommandQueue.Event...)
     * @implNote This operation is enqueued on the OpenCL {@link CommandQueue}
     * and ran when said queue is flushed with {@link CommandQueue.Event#execute()}
     * @throws NullPointerException If stack, data or commandQueue is null.
     * @throws IllegalArgumentException If data is empty, an attempt to write data beyond the buffer's end is made,
     * the commandQueue has already been closed, or when there has been a negative value passed in events.
     * @throws IllegalStateException When the buffer does not support writing.
     * @throws BufferError Either when: this buffer is an invalid memory object, one or more events is invalid, or when
     * the sub-buffer offset is misaligned.
     * @throws OutOfMemoryError When there is not enough memory available to write to the buffer.
     * @author EΣrie
     */
    public <B extends java.nio.Buffer> long write(
        MemoryStack stack,
        CommandQueue commandQueue,
        B data,
        boolean blocking,
        long offset,
        CommandQueue.Event... events
    ) {
        final int sizeof = bufferElementSize(data);

        Preconditions.checkNotNull(stack);
        Preconditions.checkNotNull(data);
        Preconditions.checkArgument(data.remaining() > 0, "Attempted to write data of size 0.");
        Preconditions.checkArgument(
            glBuffer != null || offset + ((long) data.remaining() * sizeof) <= size,
            "Attempted to write more data than the buffer can hold."
        );
        Preconditions.checkState(canWrite, "Attempted to write to read-only or no-access buffer");
        Preconditions.checkArgument(!commandQueue.isClosed());
        try (MemoryStack substack = stack.push()) {
            PointerBuffer dependencies;
            if (events.length > 0) {
                dependencies = substack.mallocPointer(events.length);
                dependencies.put(CommandQueue.eventIDs(events));
                dependencies.rewind();
            } else {
                dependencies = null;
            }
            PointerBuffer event = substack.mallocPointer(1);
            if (glBuffer != null) {
                dependencies = acquireGLObjects(substack, commandQueue, dependencies, event, events);
            }
            checkBufferWriteErrors(switch (data) {
                case ByteBuffer buffer ->
                    CL10.clEnqueueWriteBuffer(
                        commandQueue.commandQueue,
                        handle,
                        blocking,
                        offset,
                        buffer,
                        dependencies,
                        event
                    );
                case ShortBuffer buffer ->
                    CL10.clEnqueueWriteBuffer(
                        commandQueue.commandQueue,
                        handle,
                        blocking,
                        offset,
                        buffer,
                        dependencies,
                        event
                    );
                case IntBuffer buffer ->
                    CL10.clEnqueueWriteBuffer(
                        commandQueue.commandQueue,
                        handle,
                        blocking,
                        offset,
                        buffer,
                        dependencies,
                        event
                    );
                case FloatBuffer buffer ->
                    CL10.clEnqueueWriteBuffer(
                        commandQueue.commandQueue,
                        handle,
                        blocking,
                        offset,
                        buffer,
                        dependencies,
                        event
                    );
                case DoubleBuffer buffer ->
                    CL10.clEnqueueWriteBuffer(
                        commandQueue.commandQueue,
                        handle,
                        blocking,
                        offset,
                        buffer,
                        dependencies,
                        event
                    );
                default -> throw new IllegalArgumentException("Wrong buffer type.");
            });
            if (glBuffer == null) {
                for (CommandQueue.Event dependency : events) {
                    dependency.close();
                }
            } else if (dependencies != null) {
                releaseGLObjects(commandQueue, dependencies, event);
            }
            return event.get(0);
        }
    }

    /**
     * <p>Read data from the buffer and write it to a NIO Buffer.</p>
     * @param stack MemoryStack
     * @param commandQueue The read operation will be enqueued on this {@link CommandQueue}.
     * @param target Buffer where data from the OpenCL buffer will be written to.
     * @param blocking Is this a blocking operation?
     * @param offset Where to start the reading.
     * @param events What this operation depends on.
     * @param <B> Type of the NIO buffer this will fetch data from.
     * @return Event of the read operation.
     * @apiNote Do not call directly, only call from {@link CommandQueue}
     * @see com.cleanroommc.compute.cmd.BufferCommands#read(MemoryStack, Buffer, java.nio.Buffer, long, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#read(MemoryStack, Buffer, long, java.nio.Buffer, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#read(MemoryStack, Buffer, java.nio.Buffer, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#read(MemoryStack, Buffer, java.nio.Buffer, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#read(Buffer, java.nio.Buffer, long, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#read(Buffer, java.nio.Buffer, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#read(Buffer, long, java.nio.Buffer, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#read(Buffer, java.nio.Buffer, CommandQueue.Event...)
     * @implNote This operation is enqueued on the OpenCL {@link CommandQueue}
     * and ran when said queue is flushed with {@link CommandQueue.Event#execute()}
     * @throws NullPointerException If stack, data or commandQueue is null.
     * @throws IllegalArgumentException If the target buffer is too small,
     * the commandQueue has already been closed, or when there has been a negative value passed in events.
     * @throws IllegalStateException When the buffer does not support reading.
     * @throws BufferError Either when: this buffer is an invalid memory object, one or more events is invalid, or when
     * the sub-buffer offset is misaligned.
     * @throws OutOfMemoryError When there is not enough memory available to read from to the buffer.
     * @author EΣrie
     */
    public <B extends java.nio.Buffer> long read(
        MemoryStack stack,
        CommandQueue commandQueue,
        B target,
        boolean blocking,
        long offset,
        CommandQueue.Event... events
    ) {
        final int sizeof = bufferElementSize(target);

        Preconditions.checkNotNull(stack);
        Preconditions.checkNotNull(target);
        Preconditions.checkArgument(
            target.remaining() >= sizeof,
            "Attempted to write to a buffer that is too small."
        );
        Preconditions.checkState(canRead, "Attempted to read from a write-only or no-access buffer");
        Preconditions.checkArgument(!commandQueue.isClosed());

        try (MemoryStack substack = stack.push()) {
            PointerBuffer dependencies;
            if (events.length > 0) {
                dependencies = substack.mallocPointer(events.length);
                dependencies.put(CommandQueue.eventIDs(events));
                dependencies.rewind();
            } else {
                dependencies = null;
            }
            PointerBuffer event = substack.mallocPointer(1);
            if (glBuffer != null) {
                dependencies = acquireGLObjects(substack, commandQueue, dependencies, event, events);
            }
            checkBufferReadErrors(switch (target) {
                case ByteBuffer buffer ->
                    CL10.clEnqueueReadBuffer(
                        commandQueue.commandQueue,
                        handle,
                        blocking,
                        offset,
                        buffer,
                        dependencies,
                        event
                    );
                case ShortBuffer buffer ->
                    CL10.clEnqueueReadBuffer(
                        commandQueue.commandQueue,
                        handle,
                        blocking,
                        offset,
                        buffer,
                        dependencies,
                        event
                    );
                case IntBuffer buffer ->
                    CL10.clEnqueueReadBuffer(
                        commandQueue.commandQueue,
                        handle,
                        blocking,
                        offset,
                        buffer,
                        dependencies,
                        event
                    );
                case FloatBuffer buffer ->
                    CL10.clEnqueueReadBuffer(
                        commandQueue.commandQueue,
                        handle,
                        blocking,
                        offset,
                        buffer,
                        dependencies,
                        event
                    );
                case DoubleBuffer buffer ->
                    CL10.clEnqueueReadBuffer(
                        commandQueue.commandQueue,
                        handle,
                        blocking,
                        offset,
                        buffer,
                        dependencies,
                        event
                    );
                default -> throw new IllegalArgumentException("Wrong buffer type.");
            });
            if (glBuffer == null) {
                for (CommandQueue.Event dependency : events) {
                    dependency.close();
                }
            } else if (dependencies != null) {
                releaseGLObjects(commandQueue, dependencies, event);
            }
            return event.get(0);
        }
    }

    /**
     * <p>Read data from the buffer and write it to a short array.</p>
     * @param stack MemoryStack
     * @param commandQueue The read operation will be enqueued on this {@link CommandQueue}.
     * @param target Array where data from the OpenCL buffer will be written to.
     * @param offset Where to start the reading.
     * @param events What this operation depends on.
     * @return Event of the read operation.
     * @apiNote Do not call directly, only call from {@link CommandQueue}
     * @see com.cleanroommc.compute.cmd.BufferCommands#read(MemoryStack, Buffer, short[], long, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#read(MemoryStack, Buffer, long, short[], CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#read(MemoryStack, Buffer, short[], boolean, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#read(MemoryStack, Buffer, short[], CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#read(Buffer, short[], long, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#read(Buffer, short[], boolean, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#read(Buffer, long, short[], CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#read(Buffer, short[], CommandQueue.Event...)
     * @implNote This operation is enqueued on the OpenCL {@link CommandQueue}
     * and ran when said queue is flushed with {@link CommandQueue.Event#execute()}
     * @throws NullPointerException If stack, data or commandQueue is null.
     * @throws IllegalArgumentException If the target array is too small,
     * the commandQueue has already been closed, or when there has been a negative value passed in events.
     * @throws IllegalStateException When the buffer does not support reading.
     * @throws BufferError Either when: this buffer is an invalid memory object, one or more events is invalid, or when
     * the sub-buffer offset is misaligned.
     * @throws OutOfMemoryError When there is not enough memory available to read from the buffer.
     * @author EΣrie
     */
    public long read(MemoryStack stack, CommandQueue commandQueue, short [] target, long offset, CommandQueue.Event... events) {
        final int sizeof = 2;

        Preconditions.checkNotNull(stack);
        Preconditions.checkNotNull(target);
        Preconditions.checkArgument(target.length > 0, "Destination array is empty.");
        Preconditions.checkArgument(offset >= 0, "Negative buffer offset.");
        Preconditions.checkArgument(glBuffer != null || offset <= size && (long) target.length * sizeof <= size - offset,
            "Attempted to read beyond the buffer.");
        Preconditions.checkState(canRead, "Attempted to read from a write-only or no-access buffer");
        Preconditions.checkArgument(!commandQueue.isClosed());

        try (MemoryStack substack = stack.push()) {
            PointerBuffer dependencies;
            if (events != null && events.length > 0) {
                dependencies = substack.mallocPointer(events.length);
                dependencies.put(CommandQueue.eventIDs(events));
                dependencies.rewind();
            } else {
                dependencies = null;
            }
            PointerBuffer event = substack.mallocPointer(1);
            if (glBuffer != null)
                dependencies = acquireGLObjects(substack, commandQueue, dependencies, event, events);
            checkBufferReadErrors(CL10.clEnqueueReadBuffer(commandQueue.commandQueue, this.handle, true,
                    offset, target, dependencies, event));
            if (events != null && glBuffer == null)
                for (CommandQueue.Event dependency : events)
                    dependency.close();
            else if (glBuffer != null)
                releaseGLObjects(commandQueue, dependencies, event);
            return event.get(0);
        }
    }

    /**
     * <p>Read data from the buffer and write it to an int array.</p>
     * @param stack MemoryStack
     * @param commandQueue The read operation will be enqueued on this {@link CommandQueue}.
     * @param target Array where data from the OpenCL buffer will be written to.
     * @param offset Where to start the reading.
     * @param events What this operation depends on.
     * @return Event of the read operation.
     * @apiNote Do not call directly, only call from {@link CommandQueue}
     * @see com.cleanroommc.compute.cmd.BufferCommands#read(MemoryStack, Buffer, int[], long, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#read(MemoryStack, Buffer, long, int[], CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#read(MemoryStack, Buffer, int[], boolean, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#read(MemoryStack, Buffer, int[], CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#read(Buffer, int[], long, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#read(Buffer, int[], boolean, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#read(Buffer, long, int[], CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#read(Buffer, int[], CommandQueue.Event...)
     * @implNote This operation is enqueued on the OpenCL {@link CommandQueue}
     * and ran when said queue is flushed with {@link CommandQueue.Event#execute()}
     * @throws NullPointerException If stack, data or commandQueue is null.
     * @throws IllegalArgumentException If the target array is too small,
     * the commandQueue has already been closed, or when there has been a negative value passed in events.
     * @throws IllegalStateException When the buffer does not support reading.
     * @throws BufferError Either when: this buffer is an invalid memory object, one or more events is invalid, or when
     * the sub-buffer offset is misaligned.
     * @throws OutOfMemoryError When there is not enough memory available to read from the buffer.
     * @author EΣrie
     */
    public long read(MemoryStack stack, CommandQueue commandQueue, int [] target, long offset, CommandQueue.Event... events) {
        final int sizeof = 4;

        Preconditions.checkNotNull(stack);
        Preconditions.checkNotNull(target);
        Preconditions.checkArgument(target.length > 0, "Destination array is empty.");
        Preconditions.checkArgument(offset >= 0, "Negative buffer offset.");
        Preconditions.checkArgument(glBuffer != null || offset <= size && (long) target.length * sizeof <= size - offset,
            "Attempted to read beyond the buffer.");
        Preconditions.checkState(canRead, "Attempted to read from a write-only or no-access buffer");
        Preconditions.checkArgument(!commandQueue.isClosed());

        try (MemoryStack substack = stack.push()) {
            PointerBuffer dependencies;
            if (events != null && events.length > 0) {
                dependencies = substack.mallocPointer(events.length);
                dependencies.put(CommandQueue.eventIDs(events));
                dependencies.rewind();
            } else {
                dependencies = null;
            }
            PointerBuffer event = substack.mallocPointer(1);
            if (glBuffer != null)
                dependencies = acquireGLObjects(substack, commandQueue, dependencies, event, events);
            checkBufferReadErrors(CL10.clEnqueueReadBuffer(commandQueue.commandQueue, this.handle,
                    true, offset, target, dependencies, event));
            if (events != null && glBuffer == null)
                for (CommandQueue.Event dependency : events)
                    dependency.close();
            else if (glBuffer != null)
                releaseGLObjects(commandQueue, dependencies, event);
            return event.get(0);
        }
    }

    /**
     * <p>Read data from the buffer and write it to a float array.</p>
     * @param stack MemoryStack
     * @param commandQueue The read operation will be enqueued on this {@link CommandQueue}.
     * @param target Array where data from the OpenCL buffer will be written to.
\     * @param offset Where to start the reading.
     * @param events What this operation depends on.
     * @return Event of the read operation.
     * @apiNote Do not call directly, only call from {@link CommandQueue}
     * @see com.cleanroommc.compute.cmd.BufferCommands#read(MemoryStack, Buffer, float[], long, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#read(MemoryStack, Buffer, long, float[], CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#read(MemoryStack, Buffer, float[], boolean, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#read(MemoryStack, Buffer, float[], CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#read(Buffer, float[], long, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#read(Buffer, float[], boolean, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#read(Buffer, long, float[], CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#read(Buffer, float[], CommandQueue.Event...)
     * @implNote This operation is enqueued on the OpenCL {@link CommandQueue}
     * and ran when said queue is flushed with {@link CommandQueue.Event#execute()}
     * @throws NullPointerException If stack, data or commandQueue is null.
     * @throws IllegalArgumentException If the target array is too small,
     * the commandQueue has already been closed, or when there has been a negative value passed in events.
     * @throws IllegalStateException When the buffer does not support reading.
     * @throws BufferError Either when: this buffer is an invalid memory object, one or more events is invalid, or when
     * the sub-buffer offset is misaligned.
     * @throws OutOfMemoryError When there is not enough memory available to read from the buffer.
     * @author EΣrie
     */
    public long read(MemoryStack stack, CommandQueue commandQueue, float [] target, long offset, CommandQueue.Event... events) {
        final int sizeof = 4;

        Preconditions.checkNotNull(stack);
        Preconditions.checkNotNull(target);
        Preconditions.checkArgument(target.length > 0, "Destination array is empty.");
        Preconditions.checkArgument(offset >= 0, "Negative buffer offset.");
        Preconditions.checkArgument(glBuffer != null || offset <= size && (long) target.length * sizeof <= size - offset,
            "Attempted to read beyond the buffer.");
        Preconditions.checkState(canRead, "Attempted to read from a write-only or no-access buffer");
        Preconditions.checkArgument(!commandQueue.isClosed());

        try (MemoryStack substack = stack.push()) {
            PointerBuffer dependencies;
            if (events != null && events.length > 0) {
                dependencies = substack.mallocPointer(events.length);
                dependencies.put(CommandQueue.eventIDs(events));
                dependencies.rewind();
            } else {
                dependencies = null;
            }
            PointerBuffer event = substack.mallocPointer(1);
            if (glBuffer != null)
                dependencies = acquireGLObjects(substack, commandQueue, dependencies, event, events);
            checkBufferReadErrors(CL10.clEnqueueReadBuffer(commandQueue.commandQueue, this.handle,
                    true, offset, target, dependencies, event));
            if (events != null && glBuffer == null)
                for (CommandQueue.Event dependency : events)
                    dependency.close();
            else if (dependencies != null)
                releaseGLObjects(commandQueue, dependencies, event);
            return event.get(0);
        }
    }

    /**
     * <p>Read data from the buffer and write it to a double array.</p>
     * @param stack MemoryStack
     * @param commandQueue The read operation will be enqueued on this {@link CommandQueue}.
     * @param target Array where data from the OpenCL buffer will be written to.
     * @param offset Where to start the reading.
     * @param events What this operation depends on.
     * @return Event of the read operation.
     * @apiNote Do not call directly, only call from {@link CommandQueue}
     * @see com.cleanroommc.compute.cmd.BufferCommands#read(MemoryStack, Buffer, double[], long, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#read(MemoryStack, Buffer, long, double[], CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#read(MemoryStack, Buffer, double[], boolean, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#read(MemoryStack, Buffer, double[], CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#read(Buffer, double[], long, boolean, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#read(Buffer, double[], boolean, CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#read(Buffer, long, double[], CommandQueue.Event...)
     * @see com.cleanroommc.compute.cmd.BufferCommands#read(Buffer, double[], CommandQueue.Event...)
     * @implNote This operation is enqueued on the OpenCL {@link CommandQueue}
     * and ran when said queue is flushed with {@link CommandQueue.Event#execute()}
     * @throws NullPointerException If stack, data or commandQueue is null.
     * @throws IllegalArgumentException If the target array is too small,
     * the commandQueue has already been closed, or when there has been a negative value passed in events.
     * @throws IllegalStateException When the buffer does not support reading.
     * @throws BufferError Either when: this buffer is an invalid memory object, one or more events is invalid, or when
     * the sub-buffer offset is misaligned.
     * @throws OutOfMemoryError When there is not enough memory available to read from the buffer.
     * @author EΣrie
     */
    public long read(MemoryStack stack, CommandQueue commandQueue, double [] target, long offset, CommandQueue.Event... events) {
        final int sizeof = 8;

        Preconditions.checkNotNull(stack);
        Preconditions.checkNotNull(target);
        Preconditions.checkArgument(target.length > 0, "Destination array is empty.");
        Preconditions.checkArgument(offset >= 0, "Negative buffer offset.");
        Preconditions.checkArgument(glBuffer != null || offset <= size && (long) target.length * sizeof <= size - offset,
            "Attempted to read beyond the buffer.");
        Preconditions.checkState(canRead, "Attempted to read from a write-only or no-access buffer");
        Preconditions.checkArgument(!commandQueue.isClosed());

        try (MemoryStack substack = stack.push()) {
            PointerBuffer dependencies;
            if (events != null && events.length > 0) {
                dependencies = substack.mallocPointer(events.length);
                dependencies.put(CommandQueue.eventIDs(events));
                dependencies.rewind();
            } else {
                dependencies = null;
            }
            PointerBuffer event = substack.mallocPointer(1);
            if (glBuffer != null)
                dependencies = acquireGLObjects(substack, commandQueue, dependencies, event, events);
            checkBufferReadErrors(CL10.clEnqueueReadBuffer(commandQueue.commandQueue, this.handle,
                    true, offset, target, dependencies, event));
            if (events != null && glBuffer == null)
                for (CommandQueue.Event dependency : events)
                    dependency.close();
            else if (glBuffer != null)
                releaseGLObjects(commandQueue, dependencies, event);
            return event.get(0);
        }
    }

    /**
     * <p>Closes the buffer and frees the memory.</p>
     * <p>The buffer will be removed from the reference graph.</p>
     * @implNote If the buffer has any children, they will be closed as well.
     * @see SmartPointer#close()
     * @author EΣrie
     */
    @Override
    public void close() {
        super.close();
        for(Buffer child : children) {
            if (!child.isClosed())
                child.close();
        }
        cleanable.clean();
    }

    /**
     * @return Is this a GL shared buffer or not?
     */
    public boolean isGLObject() {
        return glBuffer != null;
    }

    /**
     * <p><i>Internal Function</i></p>
     * <p>Used to acquire GL objects to prevent data races between OpenGL and OpenCL.</p>
     * @param substack MemoryStack
     * @param commandQueue CommandQueue
     * @param dependencies dependent events, can be null
     * @param event event of the acquisition
     * @param events same as dependencies, just in array format for ease of use.
     * @return A one-element wait list containing the acquisition event.
     * @apiNote This is an internal function, do not use it yourself and <b>DO NOT</b> MIXIN OR ASM THIS FUNCTION OUT,
     * IT WILL CAUSE ANY POTENTIAL USES OF COMPUTE IN RENDERING TO CRASH!!!
     * @author EΣrie
     */
    private PointerBuffer acquireGLObjects(MemoryStack substack, CommandQueue commandQueue,
                                          @Nullable PointerBuffer dependencies,
                                          PointerBuffer event, CommandQueue.Event... events) {
        int error = CL10GL.clEnqueueAcquireGLObjects(commandQueue.commandQueue, this.handle, dependencies, event);
        if (error != CL10.CL_SUCCESS)
            throw new BufferError("Failed to acquire GL buffer: " + error);
        if (events != null)
            for (CommandQueue.Event dependency : events)
                dependency.close();
        return substack.mallocPointer(1).put(0, event.get(0));
    }

    /**
     * <p><i>Internal Function</i></p>
     * <p>Used to release GL objects to prevent data races between OpenGL and OpenCL.</p>
     * @param commandQueue CommandQueue
     * @param dependencies dependent events
     * @param event buffer with the event of the previous operation.
     * @apiNote This is an internal function, do not use it yourself and <b>DO NOT</b> MIXIN OR ASM THIS FUNCTION OUT,
     * IT WILL CAUSE ANY POTENTIAL USES OF COMPUTE IN RENDERING TO CRASH!!!
     * @author EΣrie
     */
    private void releaseGLObjects(CommandQueue commandQueue, PointerBuffer dependencies, PointerBuffer event) {
        long acquisition = dependencies.get(0);
        long transfer = event.get(0);
        dependencies.put(0, transfer).rewind();
        int error = CL10GL.clEnqueueReleaseGLObjects(commandQueue.commandQueue, handle, dependencies, event);
        CL10.clReleaseEvent(acquisition);
        CL10.clReleaseEvent(transfer);
        if (error != CL10.CL_SUCCESS)
            throw new BufferError("Failed to release GL buffer: " + error);
    }

    /**
     * <p><i>Internal Function</i></p>
     * <p>Error check</p>
     * @param err error code
     * @author EΣrie
     */
    private static void checkBufferWriteErrors(int err) {
        switch (err) {
            case CL10.CL_INVALID_MEM_OBJECT -> throw new BufferError("Buffer is not a valid memory object.");
            case CL10.CL_INVALID_EVENT_WAIT_LIST -> throw new BufferError("One or more events in wait list is invalid.");
            case CL11.CL_MISALIGNED_SUB_BUFFER_OFFSET -> throw new BufferError("Misaligned subbuffer offset");
            case CL11.CL_EXEC_STATUS_ERROR_FOR_EVENTS_IN_WAIT_LIST -> throw new IllegalArgumentException("Negative event value in wait list for blocking buffer write operation.");
            case CL10.CL_OUT_OF_RESOURCES, CL10.CL_OUT_OF_HOST_MEMORY -> throw new OutOfMemoryError("Not enough resources available to write to buffer.");
        }
    }

    /**
     * <p><i>Internal Function</i></p>
     * <p>Error check</p>
     * @param err error code
     * @author EΣrie
     */
    private static void checkBufferReadErrors(int err) {
        switch (err) {
            case CL10.CL_INVALID_MEM_OBJECT -> throw new BufferError("Buffer is not a valid memory object.");
            case CL10.CL_INVALID_VALUE -> throw new ArrayIndexOutOfBoundsException("Attempted to read buffer out of bounds.");
            case CL11.CL_MISALIGNED_SUB_BUFFER_OFFSET -> throw new BufferError("Misaligned subbuffer offset");
            case CL11.CL_EXEC_STATUS_ERROR_FOR_EVENTS_IN_WAIT_LIST -> throw new IllegalArgumentException("Negative event value in wait list for blocking buffer write operation.");
            case CL10.CL_OUT_OF_RESOURCES, CL10.CL_OUT_OF_HOST_MEMORY -> throw new OutOfMemoryError("Not enough resources available to write to buffer.");
        }
    }

    /**
     * <p><i>Internal function</i></p>
     * @param buffer NIO Buffer
     * @return Size of a single buffer element.
     * @throws IllegalArgumentException If the buffer is not one of: ByteBuffer, ShortBuffer,
     * IntBuffer, FloatBuffer, DoubleBuffer.
     */
    private static int bufferElementSize(java.nio.Buffer buffer) throws IllegalArgumentException {
        return switch (buffer) {
            case ByteBuffer ignored -> Byte.BYTES;
            case ShortBuffer ignored -> Short.BYTES;
            case IntBuffer ignored -> Integer.BYTES;
            case FloatBuffer ignored -> Float.BYTES;
            case DoubleBuffer ignored -> Double.BYTES;
            default -> throw new IllegalArgumentException("Wrong buffer type.");
        };
    }
}
