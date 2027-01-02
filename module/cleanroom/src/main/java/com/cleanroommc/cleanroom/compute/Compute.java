package com.cleanroommc.cleanroom.compute;

import com.cleanroommc.cleanroom.compute.cmd.CommandQueue;
import com.cleanroommc.cleanroom.compute.errors.ComputeException;
import com.cleanroommc.cleanroom.compute.programs.ComputeProgram;
import com.cleanroommc.cleanroom.compute.programs.ProgramHeaders;

import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.common.ProgressManager;
import org.lwjgl.opencl.CL10;
import org.lwjgl.opencl.CLCapabilities;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Hub of the API.
 *
 * @author EΣrie
 * @apiNote Singleton.
 */
public final class Compute {

    private static @Nullable Compute INSTANCE;

    /**
     * Platform capabilities.
     */
    public final CLCapabilities platformCapabilities;

    /**
     * Logging.
     */
    public final Logger logger;

    /**
     * The OpenCL context.
     */
    public final long context;
    /**
     * All devices available to the platform.
     */
    public final Device[] devices;
    private final Set<ResourceLocation> registered = new LinkedHashSet<>();
    private final Map<ResourceLocation, ComputeProgram> compiled = new HashMap<>();
    /**
     * Programs that compiled, by the location they were registered with. Read-only.
     */
    public final Map<ResourceLocation, ComputeProgram> programs = Collections.unmodifiableMap(compiled);
    private final AtomicInteger nextDevice = new AtomicInteger();

    /**
     * Is there a device that supports images?
     */
    public final boolean supportsImages;
    /**
     * Is there a device that supports mipmaps?
     */
    public final boolean supportsMipmaps;
    /**
     * Is there a device that supports pipes?
     */
    public final boolean supportsPipes;

    /**
     * Is GL sharing supported?
     */
    public final boolean glSharing;

    /**
     * Initialize Compute.
     *
     * @param log                  logger
     * @param platformCapabilities platform capabilities
     * @param context              OpenCL context
     * @param devices              all devices
     * @param isClient             is this on the client (if yes enable gl sharing)
     * @author EΣrie
     */
    private Compute(Logger log, CLCapabilities platformCapabilities, long context, Device[] devices, boolean isClient) {
        this.logger = log;
        this.platformCapabilities = platformCapabilities;
        this.context = context;
        this.devices = devices;

        Arrays.sort(devices);

        boolean supportsImages = false;
        boolean supportsMipmaps = false;
        boolean supportsPipes = false;

        for (Device device : devices) {
            if (device.supportsImages()) {
                supportsImages = true;
            }
            if (device.supportsMipmaps()) {
                supportsMipmaps = true;
            }
            if (device.supportsPipes()) {
                supportsPipes = true;
            }
            if (supportsImages && supportsMipmaps && supportsPipes) {
                break;
            }
        }

        this.supportsImages = supportsImages;
        this.supportsMipmaps = supportsMipmaps;
        this.supportsPipes = supportsPipes;

        this.glSharing = isClient;
    }

    /**
     * Releases the programs and the context. Objects that mods created stay theirs to close.
     */
    void close() {
        INSTANCE = null;
        compiled.values().forEach(ComputeProgram::close);
        compiled.clear();
        CL10.clReleaseContext(context);
    }

    /**
     * @throws IllegalStateException if {@link #isAvailable()} is false
     */
    public static Compute instance() {
        if (INSTANCE == null) {
            throw new IllegalStateException("OpenCL is not available, check Compute.isAvailable() first.");
        }
        return INSTANCE;
    }

    /**
     * @return a new queue on any device, which the caller owns and closes
     */
    public CommandQueue createQueue() {
        return createQueue(false, false, false);
    }

    /**
     * Creates a queue on a device that has the given features. Calls take turns between the devices that do.
     *
     * @param images should the device support images?
     * @param mipmaps should the device support mipmapped images?
     * @param pipes should the device support pipes?
     * @return a new queue, which the caller owns and closes
     * @throws ComputeException if no device has the features, or OpenCL reports an error
     */
    public CommandQueue createQueue(boolean images, boolean mipmaps, boolean pipes) {
        Device[] matching = Arrays.stream(devices)
                .filter(device -> (!images || device.supportsImages())
                        && (!mipmaps || device.supportsMipmaps())
                        && (!pipes || device.supportsPipes()))
                .toArray(Device[]::new);
        if (matching.length == 0) {
            throw new ComputeException("No device found matching requirements.");
        }
        return new CommandQueue(matching[Math.floorMod(nextDevice.getAndIncrement(), matching.length)]);
    }

    void registerProgram(ResourceLocation location) {
        registered.add(location);
    }

    /**
     * Compiles the registered programs. One that fails is logged and left out of {@link #programs}.
     */
    void compilePrograms() {
        ProgressManager.ProgressBar progress = ProgressManager.push("Compiling OpenCL programs", registered.size());
        try (ProgramHeaders headers = new ProgramHeaders()) {
            for (ResourceLocation location : registered) {
                progress.step(location.toString());
                try {
                    ComputeProgram program = new ComputeProgram(location);
                    program.compile(headers);
                    compiled.put(location, program);
                } catch (RuntimeException e) {
                    logger.error("Could not load OpenCL program {}", location, e);
                }
            }
        } finally {
            registered.clear();
            // pop() rejects a bar that did not reach its end
            while (progress.getStep() < progress.getSteps()) {
                progress.step("");
            }
            ProgressManager.pop(progress);
        }
    }

    /**
     * Get a device by its handle.
     *
     * @param handle device handle
     * @return {@link Device}
     * @author EΣrie
     */
    public Device getDevice(long handle) {
        for (Device device : devices) {
            if (device.handle() == handle) {
                return device;
            }
        }
        throw new IllegalArgumentException("Device not present.");
    }

    /**
     * Initialize Compute.
     *
     * @param log      Logger
     * @param platform Platform capabilities
     * @param context  OpenCL context
     * @param isClient Is this on the client?
     * @param devices  All devices
     * @apiNote Initialise the singleton.
     * @author EΣrie
     */
    static void init(Logger log, CLCapabilities platform, long context, boolean isClient, Device... devices) {
        if (INSTANCE != null) {
            throw new RuntimeException("Second attempt at invoking singleton constructor. ");
        }
        INSTANCE = new Compute(log, platform, context, devices, isClient);
    }

    /**
     * @return whether OpenCL started. It stays off when the machine has no driver, the config disables it, or no mod
     * registered a program through {@link com.cleanroommc.cleanroom.compute.events.RegisterComputeProgramsEvent}.
     */
    public static boolean isAvailable() {
        return INSTANCE != null;
    }

}
