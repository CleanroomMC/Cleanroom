package com.cleanroommc.cleanroom.compute.pipes;

import com.cleanroommc.cleanroom.compute.Compute;
import com.cleanroommc.cleanroom.compute.smrtptr.GarbageCollector;
import com.cleanroommc.cleanroom.compute.smrtptr.SmartPointer;
import com.cleanroommc.cleanroom.compute.types.OpenCLType;
import com.cleanroommc.cleanroom.compute.utils.ErrorUtils;

import com.google.common.base.Preconditions;

import org.lwjgl.opencl.CL20;

import java.lang.ref.Cleaner;

/**
 * OpenCL Pipe
 *
 * @author EΣrie
 */
public class Pipe extends SmartPointer {

    /**
     * The actual OpenCL Pipe
     */
    public final long handle;
    /**
     * How many packets can the pipe hold?
     */
    public final int capacity;
    /**
     * Size of one packet.
     */
    public final int packetSize;

    private final Cleaner.Cleanable cleanable;

    /**
     * Creates a new OpenCL Pipe.
     *
     * @param capacity how many packets can the pipe hold?
     * @param schema Composition of a packet (this does not get stored)
     * @author EΣrie
     */
    public Pipe(int capacity, OpenCLType... schema) {
        Preconditions.checkNotNull(schema);
        Preconditions.checkArgument(schema.length > 0);

        int size = 0;
        for (OpenCLType field : schema) {
            size += field.sizeof();
        }

        this(capacity, size);
    }

    /**
     * Creates a new OpenCL Pipe.
     *
     * @param capacity how many packets can the pipe hold?
     * @param packetSize size of one packet.
     * @author EΣrie
     */
    public Pipe(int capacity, int packetSize) {
        super();
        Preconditions.checkState(Compute.instance().supportsPipes, "Pipes are not supported.");
        Preconditions.checkArgument(capacity > 0);
        Preconditions.checkArgument(packetSize > 0);

        this.capacity = capacity;
        this.packetSize = packetSize;

        int[] err = new int[1];

        this.handle = CL20.clCreatePipe(Compute.instance().context, CL20.CL_MEM_READ_WRITE | CL20.CL_MEM_HOST_NO_ACCESS,
                packetSize, capacity, null, err);

        ErrorUtils.check(err[0], "clCreatePipe");

        final long tmp = handle;

        this.cleanable = GarbageCollector.INSTANCE.cleaner.register(this, () -> CL20.clReleaseMemObject(tmp));
    }

    /**
     * Closes the pipe and releases the OpenCL memory object.
     *
     * @author EΣrie
     */
    @Override
    public void close() {
        super.close();
        this.cleanable.clean();
    }

}
