package com.cleanroommc.cleanroom.compute.errors;

/**
 * An {@code #include} the compute API cannot resolve to a header.
 */
public class HeaderParsingException extends CompilationException {

    public HeaderParsingException(String message) {
        super(message);
    }

}
