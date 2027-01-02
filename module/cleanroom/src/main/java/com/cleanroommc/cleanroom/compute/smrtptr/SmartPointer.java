package com.cleanroommc.cleanroom.compute.smrtptr;

import java.io.Closeable;
import java.lang.ref.Cleaner;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Smart Pointer class. Used to track references to OpenCL objects.
 * Should not be relied on, closing manually is preferable.
 *
 * @see GarbageCollector
 */
public abstract class SmartPointer implements Closeable {

    private final AtomicBoolean isClosed = new AtomicBoolean(false);

    /**
     * @return whether {@link #close()} was called
     */
    public final boolean isClosed() {
        return this.isClosed.getAcquire();
    }

    /**
     * Releases the OpenCL object. Later calls do nothing.
     *
     * @implSpec Call this method, then {@link Cleaner.Cleanable#clean()} so the object is released once.
     */
    @Override
    public void close() {
        this.isClosed.compareAndExchangeRelease(false, true);
    }

}
