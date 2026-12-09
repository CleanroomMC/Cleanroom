/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata.source;

import java.io.IOException;
import java.util.Iterator;
import java.util.List;

/**
 * An ordered stack of open strata, lowest layer first. Closing it closes every stratum's index and records any
 * failure as suppressed on the first.
 * <p>
 * A {@link StratumProvider} builds layers on each reload. {@link StratumIndex#open} opens their files.
 * {@link PackOrder} controls ordering and exclusions for data packs.
 */
public record Strata(List<Stratum> layers) implements AutoCloseable, Iterable<Stratum> {

    public Strata {
        layers = List.copyOf(layers);
    }

    @Override
    public Iterator<Stratum> iterator() {
        return layers.iterator();
    }

    @Override
    public void close() {
        IOException failure = null;
        for (Stratum stratum : layers) {
            StratumIndex source = stratum.source();
            if (source == null) {
                continue;
            }
            try {
                source.close();
            } catch (IOException e) {
                if (failure == null) {
                    failure = e;
                } else {
                    failure.addSuppressed(e);
                }
            }
        }
        if (failure != null) {
            throw new IllegalStateException("Failed to close Strata layers", failure);
        }
    }

}
