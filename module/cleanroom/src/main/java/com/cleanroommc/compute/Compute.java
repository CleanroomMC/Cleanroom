package com.cleanroommc.compute;

import com.cleanroommc.client.LoadingTracker;
import com.cleanroommc.compute.cmd.CommandQueueDispatch;
import com.cleanroommc.compute.programs.ComputeProgram;
import com.cleanroommc.compute.programs.ProgramCacheIntegrityTable;
import com.cleanroommc.kirino.utils.MinecraftResourceUtils;
import com.google.common.graph.GraphBuilder;
import com.google.common.graph.MutableGraph;
import it.unimi.dsi.fastutil.Stack;
import it.unimi.dsi.fastutil.longs.LongArraySet;
import it.unimi.dsi.fastutil.objects.Object2ObjectAVLTreeMap;
import it.unimi.dsi.fastutil.objects.ReferenceArrayList;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.common.ProgressManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opencl.CL10;
import org.lwjgl.opencl.CLCapabilities;
import org.lwjgl.system.MemoryStack;

import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Hub of the API.
 * @author EΣrie
 * @apiNote Singleton.
 */
public class Compute {

    private static @Nullable Compute INSTANCE = null;

    /**
     * Platform capabilities.
     */
    public final CLCapabilities PLATFORM_CAPABILITIES;

    /**
     * Logging.
     */
    public final Logger LOGGER;

    /**
     * The OpenCL context.
     */
    public final long context;
    /**
     * All devices available to the platform.
     */
    public final Device[] devices;
    /**
     * How all the headers depend on eachother.
     */
    public final MutableGraph<ResourceLocation> dependencyGraph = GraphBuilder.directed().build();
    /**
     * Cache of all the headers.
     */
    public final Map<ResourceLocation, Long> libraries = new Object2ObjectAVLTreeMap<>();
    /**
     * All programs.
     */
    public final Map<ResourceLocation, ComputeProgram> programs = new Object2ObjectAVLTreeMap<>();
    /**
     * Used for dispatching queues.
     */
    public final CommandQueueDispatch queueDispatch = new CommandQueueDispatch();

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
     * Unused
     */
    private final ProgramCacheIntegrityTable programCacheIntegrityTable = new ProgramCacheIntegrityTable();

    /** Releases queues, programs, and cached headers before the context is destroyed. */
    public void close() {
        queueDispatch.close();
        for (ComputeProgram program : programs.values())
            program.close();
        programs.clear();
        for (long library : libraries.values())
            CL10.clReleaseProgram(library);
        libraries.clear();
        com.cleanroommc.compute.smrtptr.GarbageCollector.INSTANCE.deleteAllSweptObjects();
    }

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
        this.LOGGER = log;
        this.PLATFORM_CAPABILITIES = platformCapabilities;
        this.context = context;
        this.devices = devices;

        Arrays.sort(devices);

        boolean supportsImages = false;
        boolean supportsMipmaps = false;
        boolean supportsPipes = false;

        for (Device device : devices) {
            if (device.supportsImages()) supportsImages = true;
            if (device.supportsMipmaps()) supportsMipmaps = true;
            if (device.supportsPipes()) supportsPipes = true;
            if (supportsImages && supportsMipmaps && supportsPipes)
                break;
        }

        this.supportsImages = supportsImages;
        this.supportsMipmaps = supportsMipmaps;
        this.supportsPipes = supportsPipes;

        this.glSharing = isClient;
    }

    /**
     * @return Singleton instance.
     * @author EΣrie
     */
    @SuppressWarnings("DataFlowIssue")
    public static Compute instance() {
        return INSTANCE;
    }

    /**
     * Register a program for compilation.
     *
     * @param location Where is the program in the "assets/modid/compute/" subfolder?
     * @author EΣrie
     */
    public void registerProgram(ResourceLocation location) {
        programs.put(location, new ComputeProgram(location));
    }

    /**
     * Compile all programs.
     *
     * @author EΣrie
     */
    void compilePrograms() {
        int count = programs.size();
        ProgressManager.ProgressBar progress = ProgressManager.push("Compiling OpenCL programs: ", count);
        for (var entry : programs.entrySet()) {
            ComputeProgram program = entry.getValue();
            try (MemoryStack stack = MemoryStack.stackPush()) {
                progress.step(entry.getKey().toString());
                program.compile(programCacheIntegrityTable, stack);
            }
        }
        ProgressManager.pop(progress);
    }

    /**
     * Reads headers.
     *
     * @param rl    start header
     * @param stack MemoryStack for temporary variables.
     * @return OpenCL handles to all headers.
     * @apiNote This caches headers, then puts them into a dependency graph to account for headers that include headers.
     * @author EΣrie
     */
    public Long[] getOrCreateLibraries(ResourceLocation rl, MemoryStack stack) {
        Set<Long> found = new LongArraySet();
        Set<ResourceLocation> visited = new HashSet<>();
        Stack<ResourceLocation> browsable = new ReferenceArrayList<>();
        browsable.push(rl);
        IntBuffer err_code = stack.mallocInt(1);
        while (!browsable.isEmpty()) {
            ResourceLocation curr = browsable.pop();
            if (!visited.add(curr))
                continue;
            Long cached = libraries.get(curr);
            if (cached != null) {
                found.add(cached);
                dependencyGraph.successors(curr).forEach(browsable::push);
                continue;
            }
            String src = ComputeProgram.getResourceAsString(curr);
            Set<ResourceLocation> dependencies = ComputeProgram.getHeadersFromFile(src, curr);
            long program = CL10.clCreateProgramWithSource(Compute.instance().context, src, err_code);
            switch (err_code.get(0)) {
                case CL10.CL_INVALID_VALUE -> throw new NullPointerException(String.format("Source code of %s is null. ", curr));
                case CL10.CL_OUT_OF_RESOURCES, CL10.CL_OUT_OF_HOST_MEMORY ->
                    throw new OutOfMemoryError("Not enough resources available to create OpenCL program.");
            }
            libraries.put(curr, program);
            dependencyGraph.addNode(curr);
            for (ResourceLocation dep : dependencies) {
                // A guarded self-include needs no edge in the dependency graph.
                if (curr.equals(dep))
                    continue;
                dependencyGraph.putEdge(curr, dep);
                browsable.push(dep);
            }
            found.add(program);
        }
        return found.toArray(new Long[0]);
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
            if (device.handle() == handle)
                return device;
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
     * @return Is OpenCL available
     * @author EΣrie
     */
    public static boolean isAvailable() {
        return INSTANCE != null;
    }
}
