package com.cleanroommc.cleanroom.compute;

import org.junit.jupiter.api.extension.ExtendWith;

import net.minecraftforge.fml.common.registry.ForgeTestRunner;

@ForgeTestRunner.Isolated
@ExtendWith(OpenCLTest.class)
public class PipeTest extends PipeTestCases { }
