package com.cleanroommc.cleanroom.compute.kernels;

import com.cleanroommc.cleanroom.compute.programs.ComputeProgram;
import com.cleanroommc.cleanroom.compute.types.OpenCLType;

import com.google.gson.annotations.SerializedName;
import org.jspecify.annotations.Nullable;

import java.util.Map;

/**
 * <p><i>Internal class</i></p>
 * <p>
 *     Kernel metadata. Used for the jsons.
 * </p>
 *
 * @author EΣrie
 */
public class KernelMetadata {

    /**
     * Kernel name. Filled by {@link ComputeProgram}.
     */
    public transient String kernelName;
    /**
     * Parent program metadata. Filled by {@link ComputeProgram}.
     */
    public transient ComputeProgram.ProgramMetadata parent;
    /**
     * 0 to device max work group dimensions, the dimensionality of the work groups.
     * 0 implies task
     */
    @SerializedName("work_group_dimensions") public int dimensions = 0;
    /**
     * Optional. Key is argument name, value is the type.
     */
    @SerializedName("arguments") public @Nullable Map<String, OpenCLType> arguments;

}
