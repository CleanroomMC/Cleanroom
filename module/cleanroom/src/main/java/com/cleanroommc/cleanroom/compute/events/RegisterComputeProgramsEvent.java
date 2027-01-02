package com.cleanroommc.cleanroom.compute.events;

import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.common.eventhandler.Event;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Collects the OpenCL programs of every mod. OpenCL starts only if there is at least one.
 */
public class RegisterComputeProgramsEvent extends Event {

    private final Set<ResourceLocation> locations = new LinkedHashSet<>();

    /**
     * @param location the program's JSON file under {@code assets/<namespace>/compute/}, without its extension
     */
    public void register(ResourceLocation location) {
        locations.add(location);
    }

    public void registerAll(ResourceLocation... locations) {
        Collections.addAll(this.locations, locations);
    }

    public Set<ResourceLocation> locations() {
        return Collections.unmodifiableSet(locations);
    }

}
