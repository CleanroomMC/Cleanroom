/**
 * Cleanroom OpenCL wrapper API
 *
 * <p>Provides functionality for the usage of OpenCL in Cleanroom and Cleanroom Mods. </p>
 * <p>The API, while designed with simplicity in mind, requires the knowledge of {@link java.nio.Buffer NIO Buffers},
 * memory management, parallel computation, and GPU based optimisations to be used effectively.
 * Misuse of the API can cause performance penalties.</p>
 * <p>
 *     The API relies on chained calls to the {@link com.cleanroommc.cleanroom.compute.cmd.CommandQueue CommandQueue} class.
 *     Other Memory objects such as {@link com.cleanroommc.cleanroom.compute.buffers.Buffer Buffers} and
 *     {@link com.cleanroommc.cleanroom.compute.images.Image Images} are instantiated outside the chains.
 * </p>
 * <p>Register a program with {@link com.cleanroommc.cleanroom.compute.events.RegisterComputeProgramsEvent}, and check
 * {@link com.cleanroommc.cleanroom.compute.Compute#isAvailable()} before using anything else, because many machines have no OpenCL.
 * {@snippet :
 * Kernel kernel = Compute.instance().programs.get(new ResourceLocation("examplemod", "example")).kernel("example");
 * float[] values = new float[100];
 * try (CommandQueue queue = Compute.instance().createQueue();
 *      Buffer buffer = new Buffer(values.length * Float.BYTES, BufferFlags.READ_WRITE)) {
 *     KernelParameterList arguments = new KernelParameterList(kernel);
 *     arguments.add(buffer);
 *     queue.buffers.write(buffer, values)
 *             .kernels.dispatch(kernel, arguments, null, new long[]{values.length})
 *             .buffers.read(buffer, values).execute();
 * }
 * }
 * <p>Objects shared with OpenGL work only when {@link com.cleanroommc.cleanroom.compute.Compute#glSharing} is true. Create them on
 * the render thread, call {@code glFinish()} there before a command uses them, and call
 * {@link com.cleanroommc.cleanroom.compute.cmd.CommandQueue.Event#execute() execute()} before OpenGL uses them again.
 * <p>A mod creates its own queues, and keeps one as long as it has work for it.
 * <p>A queue may be used from any thread, but an event chain belongs to the thread that started it.
 */
@NullMarked package com.cleanroommc.cleanroom.compute;

import org.jspecify.annotations.NullMarked;
