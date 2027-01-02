package com.cleanroommc.cleanroom.compute.errors;

/**
 * A failed OpenCL operation. {@link #status()} tells failures apart.
 */
public class ComputeException extends RuntimeException {

    private final int status;

    public ComputeException(String message) {
        this(message, 0);
    }

    public ComputeException(String message, int status) {
        super(message);
        this.status = status;
    }

    public ComputeException(String message, Throwable cause) {
        super(message, cause);
        this.status = 0;
    }

    /**
     * @return the OpenCL status code, or 0 when the failure did not come from the driver
     */
    public final int status() {
        return status;
    }

}
