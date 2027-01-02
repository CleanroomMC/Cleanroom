package com.cleanroommc.cleanroom.compute.smrtptr;

import java.lang.ref.Cleaner;

/**
 * Releases OpenCL objects that nobody closed. OpenCL allows a release from any thread.
 */
public enum GarbageCollector {

    INSTANCE;

    public final Cleaner cleaner = Cleaner.create();

}
