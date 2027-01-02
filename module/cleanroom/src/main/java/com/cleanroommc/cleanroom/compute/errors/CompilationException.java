package com.cleanroommc.cleanroom.compute.errors;

/**
 * A program that could not be loaded, compiled or linked.
 */
public class CompilationException extends ComputeException {

    public CompilationException(String message) {
        super(message);
    }

    public CompilationException(String message, Throwable cause) {
        super(message, cause);
    }

}
