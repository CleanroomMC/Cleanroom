package com.cleanroommc.cleanroom.compute;

import net.minecraftforge.fml.common.registry.ForgeTestRunner;

@ForgeTestRunner.Isolated
public class SetupTest {

    /*@Test
    public void setupTest() {
        Logger testLogger = LogManager.getLogger("TestLogger");
        assertDoesNotThrow(() -> Configuration.OPENCL_EXPLICIT_INIT.set(true));
        assertDoesNotThrow(() -> ComputeSetup.initOpenCL(testLogger, false));
    }

    @AfterEach
    public void cleanup() {
        assertDoesNotThrow(CL::destroy);
    }*/
}
