package com.cleanroommc.cleanroom.compute.programs;

import net.minecraft.util.ResourceLocation;
import org.lwjgl.opencl.CL10;

import java.io.Closeable;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Headers shared by the programs of one compile run.
 */
public final class ProgramHeaders implements Closeable {

    private final Map<ResourceLocation, Header> loaded = new HashMap<>();

    private static Header load(ResourceLocation location) {
        String source = ComputeProgram.getResourceAsString(location);
        Set<ResourceLocation> includes = ComputeProgram.getHeadersFromFile(source, location);
        return new Header(ComputeProgram.createProgram(source), includes);
    }

    @Override
    public void close() {
        loaded.values().forEach(header -> CL10.clReleaseProgram(header.program()));
        loaded.clear();
    }

    /**
     * @return the OpenCL program of every header that the given ones reach
     */
    Map<ResourceLocation, Long> resolve(Collection<ResourceLocation> includes) {
        Map<ResourceLocation, Long> resolved = new LinkedHashMap<>();
        ArrayDeque<ResourceLocation> open = new ArrayDeque<>(includes);
        while (!open.isEmpty()) {
            ResourceLocation location = open.poll();
            if (resolved.containsKey(location)) {
                continue;
            }
            Header header = loaded.computeIfAbsent(location, ProgramHeaders::load);
            resolved.put(location, header.program());
            open.addAll(header.includes());
        }
        return resolved;
    }

    private record Header(long program, Set<ResourceLocation> includes) { }

}
