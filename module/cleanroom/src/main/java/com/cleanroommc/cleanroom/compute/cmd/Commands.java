package com.cleanroommc.cleanroom.compute.cmd;

import com.cleanroommc.cleanroom.compute.utils.ErrorUtils;

import com.google.common.base.Preconditions;
import org.jspecify.annotations.Nullable;

import org.lwjgl.PointerBuffer;
import org.lwjgl.opencl.CL10;
import org.lwjgl.opencl.CL10GL;
import org.lwjgl.system.MemoryStack;

import java.lang.ref.Reference;
import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;

/**
 * The one path every enqueued command takes. Internal, use {@link CommandQueue}.
 */
public final class Commands {

    private Commands() { }

    /**
     * Enqueues a command after its dependencies. Shared GL objects are acquired before it and released after it, also
     * when the command fails.
     *
     * @param glObjects handles of the shared GL objects the command uses
     * @param hostMemory memory the command still uses after the call returns, if any
     * @param dependencies events to wait for, they stay open
     * @return the event of the last command enqueued, owned by the caller
     */
    public static long enqueue(MemoryStack stack, CommandQueue queue, String operation, long[] glObjects,
            @Nullable Object hostMemory, CommandQueue.Event[] dependencies, Command command) {
        long event = enqueue(stack, queue, operation, glObjects, dependencies, command);
        if (hostMemory != null) {
            queue.retain(event, hostMemory);
        }
        return event;
    }

    private static long enqueue(MemoryStack stack, CommandQueue queue, String operation, long[] glObjects,
            CommandQueue.Event[] dependencies, Command command) {
        Preconditions.checkArgument(!queue.isClosed(), "The command queue is closed.");
        long handle = queue.commandQueue;
        try (MemoryStack frame = stack.push()) {
            PointerBuffer event = frame.callocPointer(1);
            PointerBuffer waitList = dependencies.length == 0
                    ? null
                    : frame.pointers(CommandQueue.eventIDs(dependencies));
            if (glObjects.length == 0) {
                ErrorUtils.check(command.enqueue(frame, waitList, event), operation);
                return event.get(0);
            }

            PointerBuffer objects = frame.pointers(glObjects);
            ErrorUtils.check(CL10GL.clEnqueueAcquireGLObjects(handle, objects, waitList, event),
                    "clEnqueueAcquireGLObjects");
            long acquired = event.get(0);
            long last = acquired;
            int status;
            int released;
            try {
                status = command.enqueue(frame, frame.pointers(acquired), event);
                if (status == CL10.CL_SUCCESS) {
                    last = event.get(0);
                }
            } finally {
                released = CL10GL.clEnqueueReleaseGLObjects(handle, objects, frame.pointers(last), event);
                CL10.clReleaseEvent(acquired);
                if (last != acquired) {
                    CL10.clReleaseEvent(last);
                }
            }
            if (status != CL10.CL_SUCCESS && released == CL10.CL_SUCCESS) {
                CL10.clReleaseEvent(event.get(0));
            }
            ErrorUtils.check(status, operation);
            ErrorUtils.check(released, "clEnqueueReleaseGLObjects");
            return event.get(0);
        } finally {
            Reference.reachabilityFence(dependencies);
            Reference.reachabilityFence(queue);
        }
    }

    /**
     * @param data a primitive array or a direct NIO buffer
     * @return the size of the array or of the buffer's remaining elements
     */
    public static long byteLength(Object data) {
        return switch (data) {
            case short[] array -> (long) array.length * Short.BYTES;
            case int[] array -> (long) array.length * Integer.BYTES;
            case float[] array -> (long) array.length * Float.BYTES;
            case double[] array -> (long) array.length * Double.BYTES;
            case Buffer buffer -> {
                ErrorUtils.requireDirect(buffer);
                yield (long) buffer.remaining()
                        * switch (buffer) {
                            case ByteBuffer ignored -> Byte.BYTES;
                            case ShortBuffer ignored -> Short.BYTES;
                            case IntBuffer ignored -> Integer.BYTES;
                            case FloatBuffer ignored -> Float.BYTES;
                            case DoubleBuffer ignored -> Double.BYTES;
                            default -> throw new IllegalArgumentException("Unsupported buffer type: " + buffer);
                        };
            }
            default -> throw new IllegalArgumentException("Unsupported data type: " + data.getClass());
        };
    }

    /**
     * A single OpenCL enqueue call.
     */
    @FunctionalInterface
    public interface Command {

        /**
         * @param frame stack frame that lives until the call returns
         * @param waitList events to wait for
         * @param event receives the event of the command
         * @return the status of the call
         */
        int enqueue(MemoryStack frame, @Nullable PointerBuffer waitList, PointerBuffer event);

    }

}
