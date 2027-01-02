package com.cleanroommc.compute;

import com.cleanroommc.cleanroom.event.Events;
import com.cleanroommc.compute.events.RegisterComputeProgramsEvent;

import org.junit.jupiter.api.Test;

import net.minecraft.init.Bootstrap;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.common.DummyModContainer;
import net.minecraftforge.fml.common.Loader;
import net.minecraftforge.fml.common.ModMetadata;
import net.minecraftforge.fml.common.registry.ForgeTestRunner;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@ForgeTestRunner.Isolated
class ComputeStartTest {

    @Test
    void startsOnlyForRegisteredProgramsAndSkipsBrokenOnes() {
        Loader.instance();
        Bootstrap.register();
        ModMetadata metadata = new ModMetadata();
        metadata.modId = "cleanroom";
        Loader.instance().setupTestHarness(new DummyModContainer(metadata));

        ComputeSetup.start(false);
        assertFalse(Compute.isAvailable());
        assertThrows(IllegalStateException.class, Compute::instance);

        ResourceLocation program = new ResourceLocation("cleanroom", "program");
        Events.on(RegisterComputeProgramsEvent.class)
                .listen(event -> event.registerAll(new ResourceLocation("cleanroom", "missing"), program));
        ComputeSetup.start(false);
        assumeTrue(Compute.isAvailable(), "OpenCL is unavailable.");
        assertEquals(Set.of(program), Compute.instance().programs.keySet());
    }

}
