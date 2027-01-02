/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata.event;

import com.cleanroommc.cleanroom.event.Event;
import com.cleanroommc.cleanroom.event.Events;
import com.cleanroommc.cleanroom.strata.Vein;
import com.cleanroommc.cleanroom.util.KeyDiff;

import org.jspecify.annotations.Nullable;

import net.minecraftforge.fml.relauncher.Side;

import java.util.Map;
import java.util.function.Function;

/**
 * Posted on a side's game thread whenever one category's {@link Vein#live() live} result changes. A startup bake, a
 * reload, a client sync, a world join and leaving a world all do, and a bake that reuses the previous result doesn't.
 * In singleplayer each side posts its own. Other categories of the same batch may not have applied yet, so read
 * several together in {@link VeinReloadedEvent}.
 * <p>
 * The replaced result answers {@link #stale} and {@link #diff} while listeners run, and the event drops it after them.
 * {@snippet lang = java:
 * @Subscribe
 * static void changed(VeinChangedEvent event) {
 *     KeyDiff<Namespaced> labels = event.diff(Labels.ITEM.vein(), index -> index.names().asMap());
 *     if (labels != null) {
 *         labels.removed().forEach(CACHE::remove);
 *         labels.changed().forEach(CACHE::remove);
 *     }
 * }
 *}
 */
public final class VeinChangedEvent implements Event {

    private final Side side;
    private final Vein<?, ?> vein;
    private final Object live;

    private @Nullable Object stale;

    private VeinChangedEvent(Side side, Vein<?, ?> vein, Object stale, Object live) {
        this.side = side;
        this.vein = vein;
        this.stale = stale;
        this.live = live;
    }

    public static <R> void post(Side side, Vein<?, R> vein, R stale, R live) {
        VeinChangedEvent event = new VeinChangedEvent(side, vein, stale, live);
        try {
            Events.post(event);
        } finally {
            event.stale = null;
        }
    }

    public Side side() {
        return side;
    }

    public Vein<?, ?> vein() {
        return vein;
    }

    /**
     * The new result when the event is for {@code vein}, null otherwise.
     */
    @SuppressWarnings("unchecked")
    public <R> @Nullable R live(Vein<?, R> vein) {
        return this.vein == vein ? (R) live : null;
    }

    /**
     * Asks the replaced result one question. Don't return the result itself or a view of it, because keeping either
     * keeps the whole result in memory.
     *
     * @return the answer when the event is for {@code vein}, null otherwise
     * @throws IllegalStateException once the listeners have run
     */
    @SuppressWarnings("unchecked")
    public <R, T> @Nullable T stale(Vein<?, R> vein, Function<? super R, ? extends @Nullable T> query) {
        if (this.vein != vein) {
            return null;
        }
        Object stale = this.stale;
        if (stale == null) {
            throw new IllegalStateException("The replaced result of Strata category '" + vein
                            + "' is only available while VeinChangedEvent listeners run");
        }
        return query.apply((R) stale);
    }

    /**
     * Compares the replaced result with the new one. {@code parts} splits either into values by key, which
     * {@link KeyDiff#of} compares. Leave out of the values what every reload makes anew, such as the source of a
     * {@code Deposit}.
     *
     * @return the difference when the event is for {@code vein}, null otherwise
     * @throws IllegalStateException once the listeners have run
     */
    public <R, K> @Nullable KeyDiff<K> diff(Vein<?, R> vein, Function<? super R, ? extends Map<K, ?>> parts) {
        Map<K, ?> before = stale(vein, parts);
        R live = live(vein);
        return before == null || live == null ? null : KeyDiff.of(before, parts.apply(live));
    }

}
