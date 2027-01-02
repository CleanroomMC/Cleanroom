package com.cleanroommc.cleanroom.compute;

import com.cleanroommc.test.kirino.gl.ext.GLTestExtension;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import net.minecraftforge.fml.common.registry.ForgeTestRunner;
import org.lwjgl.system.Configuration;

import static org.assertj.core.api.Assertions.assertThatCode;

@ForgeTestRunner.Isolated
@ExtendWith(GLTestExtension.class)
public class ClientSetupTest {

    @Test
    public void setupTestClient() {
        GLTestExtension.assumeInitialized();
        GLTestExtension.submit(() -> {
            GLTestExtension.assumeGL46();
            Logger testLogger = LogManager.getLogger("TestLogger");
            assertThatCode(() -> Configuration.OPENCL_EXPLICIT_INIT.set(true)).doesNotThrowAnyException();
            assertThatCode(() -> ComputeSetup.initOpenCL(testLogger, true)).doesNotThrowAnyException();
        }).join();
    }

}
