/**
 * <p>Command queue API</p>
 * <p>
 *     This is the heart of the API, it's where every OpenCL computation is scheduled to be executed.
 *     Create a {@link com.cleanroommc.cleanroom.compute.cmd.CommandQueue} with
 *     {@link com.cleanroommc.cleanroom.compute.Compute#createQueue(boolean, boolean, boolean)}, which picks a device that
 *     has the features you need.
 * </p>
 * <p>
 *     The code can be said to use a river-like approach. Chains of queue operations are joined together into one
 *     and then executed. This applies to both kernel dispatching and writing and reading to images and buffers.
 * </p>
 */
@NullMarked package com.cleanroommc.cleanroom.compute.cmd;

import org.jspecify.annotations.NullMarked;
