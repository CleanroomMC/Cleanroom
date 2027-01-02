package com.cleanroommc.cleanroom.compute.utils;

import com.cleanroommc.cleanroom.compute.errors.ComputeException;

import org.lwjgl.opencl.CL10;
import org.lwjgl.opencl.CL10GL;
import org.lwjgl.opencl.CL11;
import org.lwjgl.opencl.CL12;
import org.lwjgl.opencl.CL20;
import org.lwjgl.opencl.CL22;
import org.lwjgl.system.APIUtil;

import java.nio.Buffer;
import java.util.Map;

public final class ErrorUtils {

    private ErrorUtils() { }

    /**
     * @param status status an OpenCL call returned
     * @param operation name of that call
     * @throws ComputeException if OpenCL reports an error
     */
    public static void check(int status, String operation) {
        if (status != CL10.CL_SUCCESS) {
            throw new ComputeException(operation + " failed with " + name(status), status);
        }
    }

    public static <T> void handleKernelParamError(int status, int index, T value) {
        if (status == CL10.CL_INVALID_ARG_SIZE) {
            throw new IllegalArgumentException(String.format("Invalid size of argument %d=%s", index, value));
        }
        if (status != CL10.CL_SUCCESS) {
            throw new ComputeException(String.format("Setting kernel argument %d to %s failed with %s", index, value,
                            name(status)),
                    status);
        }
    }

    /**
     * LWJGL passes the address of a buffer to the driver, and only direct buffers have one.
     *
     * @throws IllegalArgumentException if the buffer is on the heap
     */
    public static <B extends Buffer> B requireDirect(B buffer) {
        if (!buffer.isDirect()) {
            throw new IllegalArgumentException("OpenCL needs a direct buffer, got " + buffer);
        }
        return buffer;
    }

    private static String name(int status) {
        Map<Integer, String> names = APIUtil.apiClassTokens((field, value) -> -1200 < value && value < 0, null,
                CL10.class, CL10GL.class, CL11.class, CL12.class, CL20.class, CL22.class);
        return names.getOrDefault(status, "OpenCL status") + " (" + status + ")";
    }

}
