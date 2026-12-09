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
import com.cleanroommc.cleanroom.label.Labelable;
import com.cleanroommc.cleanroom.label.LabelableImpl;
import com.cleanroommc.cleanroom.mod.ModHandle;
import com.cleanroommc.cleanroom.mod.Mods;
import com.cleanroommc.cleanroom.strata.Basin;
import com.cleanroommc.cleanroom.strata.StrataRegistry;
import com.cleanroommc.cleanroom.strata.Vein;
import com.cleanroommc.cleanroom.strata.condition.ConditionType;
import com.cleanroommc.cleanroom.util.Namespaced;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * The only way to register with Strata, posted once at the end of preInit, before Forge loads recipes. The registry
 * freezes when it returns.
 */
public record StrataSetupEvent(StrataRegistry registry) implements Event {

    private static String modId() {
        ModHandle mod = Mods.active();
        return mod == null ? "unknown" : mod.descriptor().id();
    }

    public StrataSetupEvent register(Vein<?, ?>... veins) {
        registry.register(modId(), veins);
        return this;
    }

    public StrataSetupEvent register(Labelable<?>... labelables) {
        Vein<?, ?>[] veins = new Vein<?, ?>[labelables.length];
        for (int i = 0; i < labelables.length; i++) {
            veins[i] = labelables[i].vein();
        }
        return register(veins);
    }

    /**
     * Adds entries below every file.
     */
    public <E> StrataSetupEvent contribute(Vein<E, ?> vein, Consumer<Vein.Entries<E>> entries) {
        registry.contribute(modId(), vein, entries);
        return this;
    }

    /**
     * Adds entries above every mod's files and below every pack's.
     */
    public <E> StrataSetupEvent edit(Vein<E, ?> vein, Consumer<Vein.Entries<E>> entries) {
        registry.edit(modId(), vein, entries);
        return this;
    }

    public <T> Labelable.Mutable<T> labels(Labelable<T> labelable) {
        return LabelableImpl.open(labelable, registry, modId());
    }

    public StrataSetupEvent registerBasin(Basin basin) {
        registry.registerBasin(basin);
        return this;
    }

    /**
     * @param reads the categories the condition reads, which load before every category with conditions
     */
    public StrataSetupEvent condition(Namespaced type, ConditionType condition, Vein<?, ?>... reads) {
        registry.conditions().register(type, condition, reads);
        return this;
    }

    public StrataSetupEvent condition(Namespaced type, BooleanSupplier condition) {
        return condition(type, (_, _) -> condition.getAsBoolean());
    }

    /**
     * Declares what a condition type that is already registered reads.
     */
    public StrataSetupEvent conditionReads(Namespaced type, Vein<?, ?>... reads) {
        registry.conditions().reads(type, reads);
        return this;
    }

}
