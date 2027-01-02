package com.cleanroommc.compute.cmd;

import com.cleanroommc.compute.utils.ErrorUtils;
import com.cleanroommc.compute.Compute;
import com.cleanroommc.compute.errors.ComputeException;
import com.cleanroommc.compute.smrtptr.GarbageCollector;
import com.cleanroommc.compute.smrtptr.SmartPointer;
import com.google.common.base.Preconditions;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opencl.CL10;
import org.lwjgl.opencl.CL12;
import org.lwjgl.system.MemoryStack;

import java.lang.ref.Cleaner;
import java.util.ArrayDeque;

/**
 * An OpenCL CommandQueue
 * @apiNote This is how you should use almost everything in OpenCL.
 * @author EΣrie
 */
public class CommandQueue extends SmartPointer {

    private final Cleaner.Cleanable cleanable;
    public final long commandQueue;
    private final PendingTransfers transfers = new PendingTransfers();
    private final long device;
    public final BufferCommands buffers = new BufferCommands(this);
    public final ImageCommands images = new ImageCommands(this);
    public final KernelCommands kernels = new KernelCommands(this);

    public long device() { return device; }

    /**
     * Creates a new CommandQueue for a device.
     * @param device Commands passed via this queue will be executed on this device.
     * @author EΣrie
     * @throws RuntimeException If the OpenCL context is invalid or,
     * the properties of the command queue are invalid or unsupported by the device.
     * @throws ComputeException If the device is not available for the context.
     * @throws ComputeException If there are not enough resources available to create the command queue.
     * @see CommandQueueDispatch#dispatch(String)
     * @see CommandQueueDispatch#dispatch(String, boolean, boolean, boolean)
     */
    CommandQueue(long device) {
        super();
        int[] err = new int[1];
        commandQueue = CL10.clCreateCommandQueue(
                Compute.instance().context,
                device,
                0,
                err
        );
        this.device = device;
        ErrorUtils.check(err[0], "clCreateCommandQueue");

        final long tmp = commandQueue;
        final PendingTransfers pending = this.transfers;

        this.cleanable = GarbageCollector.INSTANCE.cleaner.register(this,
                () -> pending.close(tmp)
        );
    }

    public DeviceQueue getDeviceQueue() {
        return new DeviceQueue(Compute.instance().getDevice(device));
    }

    /**
     * Releases this OpenCL command queue.
     * @author EΣrie
     */
    @Override
    public void close() {
        super.close();
        this.cleanable.clean();
    }

    /**
     * An event returned by a queued OpenCL command.
     * <p>Event instances form a chain that reuses the same MemoryStack until the chain is executed.</p>
     * @author EΣrie
     */
    public final class Event extends SmartPointer {
        public final long eventID;
        public final BufferEventCommands buffers = new BufferEventCommands(CommandQueue.this, this);
        public final ImageEventCommands images = new ImageEventCommands(CommandQueue.this, this);
        public final KernelEventCommands kernels = new KernelEventCommands(CommandQueue.this, this);
        final MemoryStack stack;
        private final Cleaner.Cleanable cleanable;

        /** True only when this chain created the stack itself. */
        boolean ownsStack;

        /**
         * A chained Event transfers its stack ownership to the next Event.
         * The previous Event stays usable as a dependency until the chain is executed.
         */
        boolean chainable = true;

        private @Nullable Event previous;

        Event(long eventID, MemoryStack stack) {
            Preconditions.checkNotNull(stack);

            this.eventID = eventID;
            this.stack = stack;
            this.cleanable = GarbageCollector.INSTANCE.cleaner.register(this,
                    () -> CL10.clReleaseEvent(eventID)
            );
        }

        /**
         * Queues a barrier after this event and returns the next event in the chain.
         * @param dependencies Additional events this operation depends on. They are borrowed; the caller remains responsible for closing them.
         * @return The next event in the chain.
         * @throws IllegalStateException If this event can no longer be chained.
         * @author EΣrie
         */
        public Event barrier(final Event... dependencies) {
            Preconditions.checkState(
                    chainable,
                    "This Event has already transferred or released its MemoryStack."
            );
            return transferOwnership(new Event(Commands.enqueue(stack, CommandQueue.this, "clEnqueueBarrierWithWaitList",
                    new long[0], null, dependencyEvents(dependencies),
                    (frame, waitList, event) -> CL12.clEnqueueBarrierWithWaitList(commandQueue, waitList, event)), stack));
        }

        /**
         * Waits until the queue has run every command, then closes this event and the events it was chained from.
         * A caller-supplied MemoryStack stays open.
         */
        public void execute() {
            Preconditions.checkState(
                    chainable,
                    "This Event has already transferred or released its MemoryStack."
            );

            try {
                transfers.finish(commandQueue);
            } finally {
                Event event = this;
                while (event != null) {
                    Event before = event.previous;
                    event.previous = null;
                    event.close();
                    event = before;
                }
            }
        }

        /**
         * Releases Event and the MemoryStack
         */
        @Override
        public synchronized void close() {
            if (isClosed())
                return;
            super.close();
            cleanable.clean();
            chainable = false;
            releaseOwnedStack();
        }

        /**
         * Transfers ownership of the current chain stack to the next Event.
         */
        Event transferOwnership(Event next) {
            Preconditions.checkNotNull(next);

            next.previous = this;
            next.ownsStack = this.ownsStack;
            this.ownsStack = false;
            this.chainable = false;
            return next;
        }

        /**
         * The current event is always the first OpenCL dependency.
         */
        Event[] dependencyEvents(Event... dependencies) {
            Preconditions.checkNotNull(dependencies);
            Event[] result = new CommandQueue.Event[dependencies.length + 1];
            result[0] = this;
            for (int i = 0; i < dependencies.length; i++) {
                Event dependency = Preconditions.checkNotNull(dependencies[i]);
                Preconditions.checkArgument(dependency != this,
                        "The current Event is already an implicit dependency.");
                result[i + 1] = dependency;
            }
            return result;
        }

        /**
         * Releases only stacks created by CommandQueue itself. An externally
         * supplied MemoryStack remains the caller's responsibility.
         */
        private void releaseOwnedStack() {
            if (ownsStack) {
                stack.close();
                ownsStack = false;
                chainable = false;
            }
        }
    }

    /** Converts dependency events to the native event wait list. */
    public static long[] eventIDs(Event... dependencies) {
        Preconditions.checkNotNull(dependencies);
        long[] ids = new long[dependencies.length];
        for (int i = 0; i < dependencies.length; i++) {
            Event dependency = Preconditions.checkNotNull(dependencies[i]);
            Preconditions.checkState(!dependency.isClosed(), "Dependency event has already been closed.");
            ids[i] = dependency.eventID;
        }
        return ids;
    }

    /**
     * Keeps host memory reachable until the device has finished with it. Memory that is not garbage collected, such as a
     * MemoryStack or memAlloc, has to stay allocated by its owner until then.
     */
    void retain(long event, Object hostMemory) {
        transfers.add(event, hostMemory);
    }

    private static final class PendingTransfers {

        private record Pending(long event, Object hostMemory) {
        }

        private final ArrayDeque<Pending> pending = new ArrayDeque<>();

        synchronized void add(long event, Object hostMemory) {
            releaseCompleted();
            ErrorUtils.check(CL10.clRetainEvent(event), "clRetainEvent");
            pending.add(new Pending(event, hostMemory));
        }

        void finish(long queue) {
            ErrorUtils.check(CL10.clFinish(queue), "clFinish");
            synchronized (this) {
                releaseCompleted();
            }
        }

        synchronized void close(long queue) {
            if (!pending.isEmpty()) {
                CL10.clFinish(queue);
                pending.forEach(transfer -> CL10.clReleaseEvent(transfer.event()));
                pending.clear();
            }
            CL10.clReleaseCommandQueue(queue);
        }

        private void releaseCompleted() {
            int[] status = new int[1];
            pending.removeIf(transfer -> {
                int error = CL10.clGetEventInfo(transfer.event(), CL10.CL_EVENT_COMMAND_EXECUTION_STATUS, status, null);
                if (error != CL10.CL_SUCCESS || status[0] > CL10.CL_COMPLETE)
                    return false;
                CL10.clReleaseEvent(transfer.event());
                return true;
            });
        }
    }
}
