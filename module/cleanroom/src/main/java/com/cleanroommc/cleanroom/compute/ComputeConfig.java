package com.cleanroommc.cleanroom.compute;

import net.minecraftforge.common.config.Config;

@Config(modid = "cleanroom", name = "cleanroom/compute")
public final class ComputeConfig {

    @Config.Comment("Start OpenCL when a mod uses it. Turn this off if your graphics driver has problems with OpenCL.")
    @Config.RequiresMcRestart public static boolean enabled = true;

    @Config.Comment("The default size of the MemoryStack used by the Compute API") @Config.RangeInt(min = 1024)
    public static int stackSize = 4096;

    private ComputeConfig() { }

}
