/**
 * <p>Command queue API</p>
 * <p>
 *     This is the heart of the API, it's where every OpenCL computation is scheduled to be executed.
 *     {@link com.cleanroommc.cleanroom.compute.cmd.CommandQueue} is at the centre, but it is not instantiated directly,
 *     instead, {@link com.cleanroommc.cleanroom.compute.cmd.CommandQueueDispatch} should be used instead, as it allows
 *     for the selection of device features one might need for their OpenCL goals.
 * </p>
 * <p>
 *     The code can be said to use a river-like approach. Chains of queue operations are joined together into one
 *     and then executed. This applies to both kernel dispatching and writing and reading to images and buffers.
 * </p>
 */
@NullMarked package com.cleanroommc.cleanroom.compute.cmd;

import org.jspecify.annotations.NullMarked;
