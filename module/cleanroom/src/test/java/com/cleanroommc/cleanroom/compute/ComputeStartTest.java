package com.cleanroommc.cleanroom.compute;

import com.cleanroommc.cleanroom.compute.events.RegisterComputeProgramsEvent;
import com.cleanroommc.cleanroom.event.Events;

import org.junit.jupiter.api.Test;

import net.minecraft.init.Bootstrap;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.common.DummyModContainer;
import net.minecraftforge.fml.common.Loader;
import net.minecraftforge.fml.common.ModMetadata;
import net.minecraftforge.fml.common.registry.ForgeTestRunner;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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
        assertThat(Compute.isAvailable()).isFalse();
        assertThatThrownBy(Compute::instance).isInstanceOf(IllegalStateException.class);

        ResourceLocation program = new ResourceLocation("cleanroom", "program");
        Events.on(RegisterComputeProgramsEvent.class)
                .listen(event -> event.registerAll(new ResourceLocation("cleanroom", "missing"), program));
        ComputeSetup.start(false);
        assumeTrue(Compute.isAvailable(), "OpenCL is unavailable.");
        assertThat(Compute.instance().programs.keySet()).isEqualTo(Set.of(program));
    }

}
