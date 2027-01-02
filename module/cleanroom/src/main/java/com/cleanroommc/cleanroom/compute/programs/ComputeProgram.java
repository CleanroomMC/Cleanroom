package com.cleanroommc.cleanroom.compute.programs;

import com.cleanroommc.cleanroom.compute.Compute;
import com.cleanroommc.cleanroom.compute.Device;
import com.cleanroommc.cleanroom.compute.errors.CompilationException;
import com.cleanroommc.cleanroom.compute.errors.HeaderParsingException;
import com.cleanroommc.cleanroom.compute.kernels.Kernel;
import com.cleanroommc.cleanroom.compute.kernels.KernelMetadata;
import com.cleanroommc.cleanroom.compute.types.OpenCLType;
import com.cleanroommc.cleanroom.compute.types.OpenCLTypeDeserializer;
import com.cleanroommc.cleanroom.compute.utils.ErrorUtils;

import com.google.common.base.Preconditions;
import com.google.common.collect.ImmutableMap;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.annotations.SerializedName;
import it.unimi.dsi.fastutil.objects.Object2ObjectAVLTreeMap;
import it.unimi.dsi.fastutil.objects.ObjectArraySet;
import org.jspecify.annotations.Nullable;

import net.minecraft.util.ResourceLocation;
import org.lwjgl.PointerBuffer;
import org.lwjgl.opencl.CL10;
import org.lwjgl.opencl.CL12;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.MissingResourceException;
import java.util.Set;
import java.util.StringJoiner;

/**
 * OpenCL program; holds all the kernels.
 * This is handled internally by the {@link Compute} class.
 *
 * @author EΣrie
 */
public class ComputeProgram implements Closeable {

    private final transient ResourceLocation resourceLocation;
    private final transient ProgramMetadata metadata;

    private transient long programHandle;
    private transient @Nullable Map<String, Kernel> kernels;

    /**
     * Create a new ComputeProgram.
     *
     * @param resourceLocation Location of the program's JSON file.
     * @author EΣrie
     * @throws NullPointerException if the program doesn't exist.
     * @throws RuntimeException if the program couldn't be loaded for any reason other than the file not being present.
     */
    public ComputeProgram(ResourceLocation resourceLocation) {
        this.resourceLocation = resourceLocation;

        String json = getResourceAsString(new ResourceLocation(resourceLocation.getNamespace(),
                resourceLocation.getPath() + ".json"));
        Gson gson = new GsonBuilder().registerTypeAdapter(OpenCLType.class, new OpenCLTypeDeserializer()).create();
        metadata = gson.fromJson(json, ProgramMetadata.class);
        for (var kernel : metadata.kernels.entrySet()) {
            kernel.getValue().kernelName = kernel.getKey();
            kernel.getValue().parent = metadata;
        }
    }

    /**
     * @param location path under {@code assets/<namespace>/compute/}
     * @throws MissingResourceException if no mod has the file
     */
    public static String getResourceAsString(ResourceLocation location) {
        String path = String.format("assets/%s/compute/%s", location.getNamespace(), location.getPath());
        try (InputStream in = ComputeProgram.class.getClassLoader().getResourceAsStream(path)) {
            if (in == null) {
                throw new MissingResourceException("There is no " + path, ComputeProgram.class.getName(),
                        location.toString());
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read " + path, e);
        }
    }

    /**
     * <p><i>Internal function</i></p>
     * <p>
     *     Reads all the headers from the OpenCL source file and returns their
     *     {@link ResourceLocation ResourceLocations} as a Set.
     * </p>
     *
     * @param source source code
     * @param program RL of the program.
     * @return all headers in a set.
     * @author EΣrie
     * @implSpec This has to be a finite state machine.
     */
    public static Set<ResourceLocation> getHeadersFromFile(String source, ResourceLocation program) {
        final char[] INCLUDE = { 'i', 'n', 'c', 'l', 'u', 'd', 'e' };
        Set<ResourceLocation> headers = new ObjectArraySet<>();
        char[] buffer = new char[7]; // Only 7 chars are needed to fit "include", the # doesn't get stored.
        StringBuilder builder = new StringBuilder();
        String namespace = null;
        int bufferIdx = 0;
        int line = 0;
        // States:
        // 0 - searching for #
        // 1 - found #, checking for include
        // 2 - found line comment, skipping until new line
        // 3 - found block comment skipping until end
        // 4 - found include, skipping until <
        // 5 - found <, reading header name until first /
        // 6 - found first /, namespace detected, now detect path
        // 7 - comment between #include and <mod/library.h>
        int state = 0;
        for (int i = 0; i < source.length(); i++) {
            if (source.charAt(i) == '\n') {
                line++;
            }
            switch (state) {
                case 0 -> {
                    if (source.charAt(i) == '#') {
                        state = 1;
                    } else if (source.charAt(i) == '/') {
                        if (i + 1 < source.length() && source.charAt(i + 1) == '/') {
                            state = 2;
                            i++;
                        } else if (i + 1 < source.length() && source.charAt(i + 1) == '*') {
                            state = 3;
                            i++;
                        }
                    }
                    continue;
                }
                case 1 -> {
                    if (source.charAt(i) == '\n' || source.charAt(i) == '#') {
                        bufferIdx = 0;
                        state = 0;
                        i--; // Reprocess a following directive instead of swallowing it.
                        continue;
                    }
                    if (bufferIdx == 0 && Character.isWhitespace(source.charAt(i))) {
                        continue;
                    }
                    if (bufferIdx < 7) {
                        buffer[bufferIdx] = source.charAt(i);
                        bufferIdx++;
                    } else {
                        if (Arrays.compare(buffer, INCLUDE) == 0) {
                            state = 4;
                        } else {
                            state = 0;
                        }
                        bufferIdx = 0;
                        i--; // prevent the fsm from going over an <
                    }
                    continue;
                }
                case 2 -> {
                    if (source.charAt(i) == '\n') {
                        state = 0;
                    }
                    continue;
                }
                case 3 -> {
                    if (source.charAt(i) == '*' && i + 1 < source.length() && source.charAt(i + 1) == '/') {
                        state = 0;
                        i++;
                    }
                    continue;
                }
                case 4 -> {
                    if (source.charAt(i) == '<') {
                        state = 5;
                    } else if (source.charAt(i) == '/' && i + 1 < source.length() && source.charAt(i + 1) == '*') {
                        state = 7;
                    } else if (!Character.isWhitespace(source.charAt(i))) {
                        throw new HeaderParsingException(String.format("Malformed OpenCL code at line %d in program %s",
                                line, program));
                    }
                    continue;
                }
                case 5 -> {
                    if (Character.isWhitespace(source.charAt(i))) {
                        throw new HeaderParsingException(String.format("Malformed OpenCL code at line %d in program %s",
                                line, program));
                    } else if (source.charAt(i) == '/') {
                        namespace = builder.toString();
                        builder.delete(0, Integer.MAX_VALUE);
                        state = 6;
                    } else if (source.charAt(i) == '>') {
                        throw new HeaderParsingException(String.format(
                                "Error at line %d in program %s. OpenCL libraries need to be in \"mod/library.h\" "
                                        + "format.",
                                line, program));
                    } else {
                        builder.append(source.charAt(i));
                    }
                    continue;
                }
                case 6 -> {
                    if (Character.isWhitespace(source.charAt(i))) {
                        throw new HeaderParsingException(String.format("Malformed OpenCL code at line %d in program %s",
                                line, program));
                    } else if (source.charAt(i) == '>') {
                        headers.add(new ResourceLocation(namespace, builder.toString()));
                        builder.delete(0, Integer.MAX_VALUE);
                        state = 0;
                    } else {
                        builder.append(source.charAt(i));
                    }
                    continue;
                }
                case 7 -> {
                    if (source.charAt(i) == '*' && i + 1 < source.length() && source.charAt(i + 1) == '/') {
                        state = 4;
                        i++;
                    }
                }
                default -> throw new IllegalStateException("Unknown state " + state);
            }
        }
        return headers;
    }

    static long createProgram(String source) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer error = stack.mallocInt(1);
            long program = CL10.clCreateProgramWithSource(Compute.instance().context, source, error);
            ErrorUtils.check(error.get(0), "clCreateProgramWithSource");
            return program;
        }
    }

    private static String getBuildLog(long program, List<Device> devices) {
        StringJoiner logs = new StringJoiner("\n");
        for (Device device : devices) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                PointerBuffer size = stack.callocPointer(1);
                if (CL10.clGetProgramBuildInfo(program, device.handle(), CL10.CL_PROGRAM_BUILD_LOG, (ByteBuffer) null,
                                size)
                        != CL10.CL_SUCCESS) {
                    continue;
                }
                // Logs can be larger than the stack
                ByteBuffer data = MemoryUtil.memAlloc((int) size.get(0));
                try {
                    CL10.clGetProgramBuildInfo(program, device.handle(), CL10.CL_PROGRAM_BUILD_LOG, data, null);
                    String log = StandardCharsets.UTF_8.decode(data).toString().replace("\0", "").trim();
                    if (!log.isEmpty()) {
                        logs.add(log);
                    }
                } finally {
                    MemoryUtil.memFree(data);
                }
            }
        }
        return logs.toString();
    }

    /**
     * Compiles and links the program for every device that meets its requirements.
     *
     * @throws CompilationException if no device does, or the source does not compile
     */
    public synchronized void compile(ProgramHeaders headers) {
        if (kernels != null) {
            return;
        }
        List<Device> buildDevices = Arrays.stream(Compute.instance().devices)
                .filter(metadata.requirements::supports)
                .toList();
        if (buildDevices.isEmpty()) {
            throw new CompilationException("No device satisfies the requirements of " + resourceLocation);
        }

        long context = Compute.instance().context;
        String source = getResourceAsString(new ResourceLocation(resourceLocation.getNamespace(), metadata.fname));
        Map<ResourceLocation, Long> libraries = headers.resolve(getHeadersFromFile(source, resourceLocation));
        long program = createProgram(source);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer devices = stack.pointers(buildDevices.stream().mapToLong(Device::handle).toArray());
            PointerBuffer names = null;
            PointerBuffer handles = null;
            if (!libraries.isEmpty()) {
                // clCompileProgram pairs each header with the include name at the same index
                names = stack.mallocPointer(libraries.size());
                handles = stack.mallocPointer(libraries.size());
                for (var library : libraries.entrySet()) {
                    names.put(stack.UTF8(library.getKey().getNamespace() + "/" + library.getKey().getPath()));
                    handles.put(library.getValue().longValue());
                }
                names.flip();
                handles.flip();
            }
            checkBuild(CL12.clCompileProgram(program, devices, "", handles, names, null, 0), "compile", program,
                    buildDevices);
            IntBuffer error = stack.mallocInt(1);
            programHandle = CL12.clLinkProgram(context, devices, "", program, null, 0, error);
            checkBuild(error.get(0), "link", programHandle, buildDevices);

            ImmutableMap.Builder<String, Kernel> created = ImmutableMap.builder();
            for (KernelMetadata kernel : metadata.kernels.values()) {
                created.put(kernel.kernelName, new Kernel(programHandle, kernel));
            }
            kernels = created.build();
        } catch (RuntimeException e) {
            close();
            throw e;
        } finally {
            CL10.clReleaseProgram(program);
        }
    }

    /**
     * Returns a kernel
     *
     * @param name name of the kernel
     * @return kernel with a name
     */
    public Kernel kernel(String name) {
        Preconditions.checkNotNull(name);
        Preconditions.checkState(kernels != null, "Program %s is not compiled.", resourceLocation);
        Kernel kernel = kernels.get(name);
        Preconditions.checkArgument(kernel != null, "Program has no kernel named \"%s\"", name);
        return kernel;
    }

    /**
     * Releases the program.
     *
     * @author EΣrie
     */
    @Override
    public synchronized void close() {
        if (kernels != null) {
            for (Kernel kernel : kernels.values()) {
                CL10.clReleaseKernel(kernel.kernel());
            }
            kernels = null;
        }
        if (programHandle != 0) {
            CL10.clReleaseProgram(programHandle);
            programHandle = 0;
        }
    }

    private void checkBuild(int status, String step, long program, List<Device> devices) {
        String log = program == 0 ? "" : getBuildLog(program, devices);
        if (status != CL10.CL_SUCCESS) {
            throw new CompilationException(String.format("Could not %s program %s, status %d.%n%s", step,
                    resourceLocation, status, log));
        }
        if (!log.isEmpty()) {
            Compute.instance().logger.info("Log of the {} step for {}:\n{}", step, resourceLocation, log);
        }
    }

    /**
     * Metadata of the program. This is what is read from the JSON file.
     */
    public static class ProgramMetadata {

        /**
         * Name of the code file.
         */
        @SerializedName("file_name") public String fname;
        /**
         * Requirements of the program in terms of OpenCL features.
         */
        @SerializedName("requirements") public Requirements requirements = new Requirements();
        /**
         * The kernels.
         */
        @SerializedName("kernels") public Map<String, KernelMetadata> kernels = new Object2ObjectAVLTreeMap<>();

        /**
         * Requirements of the program in terms of OpenCL features.
         */
        public static class Requirements {

            /**
             * Does the program use images.
             */
            public boolean images = false;
            /**
             * Does the program use mipmaps.
             */
            public boolean mipmaps = false;
            /**
             * Does the program use pipes.
             */
            public boolean pipes = false;

            public boolean supports(Device device) {
                return (!(images || mipmaps) || device.supportsImages())
                        && (!mipmaps || device.supportsMipmaps())
                        && (!pipes || device.supportsPipes());
            }

        }

    }

}
