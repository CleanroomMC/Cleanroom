package com.cleanroommc.cleanroom.compute;

import com.cleanroommc.cleanroom.compute.buffers.Buffer;
import com.cleanroommc.cleanroom.compute.buffers.BufferFlags;
import com.cleanroommc.cleanroom.compute.cmd.CommandQueue;
import com.cleanroommc.cleanroom.compute.images.ChannelOrder;
import com.cleanroommc.cleanroom.compute.images.ChannelType;
import com.cleanroommc.cleanroom.compute.images.Image2D;
import com.cleanroommc.cleanroom.compute.images.samplers.AddressingMode;
import com.cleanroommc.cleanroom.compute.images.samplers.FilteringMode;
import com.cleanroommc.cleanroom.compute.images.samplers.Sampler;
import com.cleanroommc.cleanroom.compute.kernels.Kernel;
import com.cleanroommc.cleanroom.compute.kernels.params.KernelParameterList;
import com.cleanroommc.cleanroom.compute.programs.ComputeProgram;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.common.registry.ForgeTestRunner;
import org.lwjgl.opencl.CL10;
import org.lwjgl.system.MemoryStack;

import java.nio.FloatBuffer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@ForgeTestRunner.Isolated
@ExtendWith(OpenCLTest.class)
public class SamplerTest {

    private static CommandQueue queue;
    private static ComputeProgram program;

    @BeforeAll
    public static void setup() {
        assumeTrue(Compute.isAvailable(), "OpenCL is unavailable.");
        assumeTrue(Compute.instance().supportsImages, "Images are not supported.");
        queue = Compute.instance().queueDispatch.dispatch("sampler_test", true, false, false);
        ResourceLocation location = new ResourceLocation("cleanroom", "sampler_test");
        Compute.instance().registerProgram(location);
        Compute.instance().compilePrograms();
        program = Compute.instance().programs.get(location);
        assertThat(program).isNotNull();
    }

    @AfterAll
    public static void cleanup() {
        if (queue != null) {
            queue.close();
        }
    }

    @ParameterizedTest
    @EnumSource(AddressingMode.class)
    public void samplerPropertiesTest(AddressingMode addressing) {
        try (Sampler sampler = new Sampler(true, addressing, FilteringMode.NEAREST, null, 0, 0)) {
            assertThat(sampler.handle).isNotEqualTo(0);
            int[] value = new int[1];
            assertThat(CL10.clGetSamplerInfo(sampler.handle, CL10.CL_SAMPLER_NORMALIZED_COORDS, value,
                    null)).isEqualTo(CL10.CL_SUCCESS);
            assertThat(value[0]).isEqualTo(CL10.CL_TRUE);
            assertThat(CL10.clGetSamplerInfo(sampler.handle, CL10.CL_SAMPLER_ADDRESSING_MODE, value,
                    null)).isEqualTo(CL10.CL_SUCCESS);
            assertThat(value[0]).isEqualTo(addressing.addressingMode);
            assertThat(CL10.clGetSamplerInfo(sampler.handle, CL10.CL_SAMPLER_FILTER_MODE, value,
                    null)).isEqualTo(CL10.CL_SUCCESS);
            assertThat(value[0]).isEqualTo(FilteringMode.NEAREST.filteringMode);
            assertThat(sampler.isClosed()).isFalse();
        }
    }

    @Test
    public void samplerNearestTest() {
        sample(false, AddressingMode.NONE, FilteringMode.NEAREST, 2.2F, 1.2F, 12.F, false);
    }

    @Test
    public void samplerNormalizedTest() {
        sample(true, AddressingMode.NONE, FilteringMode.NEAREST, 2.5F / 7, 1.5F / 5, 12.F, false);
    }

    @Test
    public void samplerLinearTest() {
        sample(false, AddressingMode.EDGE, FilteringMode.LINEAR, 2.F, 1.5F, 11.5F, false);
    }

    @Test
    public void samplerEdgeTest() {
        sample(false, AddressingMode.EDGE, FilteringMode.NEAREST, -1.F, 1.5F, 10.F, false);
    }

    @Test
    public void samplerBorderTest() {
        sample(false, AddressingMode.CLAMP, FilteringMode.NEAREST, -1.F, 1.5F, 0.F, true);
    }

    @Test
    public void samplerRepeatTest() {
        sample(true, AddressingMode.REPEAT, FilteringMode.NEAREST, -.5F / 7, 1.5F / 5, 16.F, false);
    }

    @Test
    public void samplerMirrorTest() {
        sample(true, AddressingMode.MIRROR, FilteringMode.NEAREST, -.5F / 7, 1.5F / 5, 10.F, false);
    }

    @Test
    public void samplerInvalidLodTest() {
        assertThatThrownBy(() -> new Sampler(true, AddressingMode.EDGE, FilteringMode.NEAREST, FilteringMode.LINEAR, 2,
                1)).isInstanceOf(IllegalStateException.class);
    }

    protected ImageTest.ImageResource createImage(MemoryStack stack) {
        // Initialize every texel, including the edge used by REPEAT and MIRROR.
        ImageTest.Shape shape = ImageTest.Shape.IMAGE_2D;
        var hostMemory = stack.malloc(shape.elements() * Float.BYTES);
        FloatBuffer values = hostMemory.asFloatBuffer();
        for (int py = 0; py < shape.height; py++) {
            for (int px = 0; px < shape.width; px++) {
                for (int c = 0; c < 4; c++) {
                    values.put((py * shape.width + px) * 4 + c, py * 10.F + px + c);
                }
            }
        }
        return new ImageTest.ImageResource(new Image2D(stack, BufferFlags.READ_WRITE, shape.width, shape.height, 0,
                        ChannelType.FLOAT, ChannelOrder.RGBA, hostMemory),
                null);
    }

    private void sample(boolean normalized, AddressingMode addressing, FilteringMode filtering, float x, float y,
            float expected, boolean border) {
        Kernel kernel = program.kernel("sample_image");
        try (MemoryStack stack = MemoryStack.stackPush(); ImageTest.ImageResource resource = createImage(stack); Sampler sampler = new Sampler(
                normalized, addressing, filtering, null, 0, 0); Buffer output = new Buffer(stack, 4 * Float.BYTES,
                BufferFlags.READ_WRITE)) {
            FloatBuffer result = stack.mallocFloat(4);
            KernelParameterList parameters = new KernelParameterList(kernel);
            parameters.add(resource.image);
            parameters.add(sampler);
            parameters.add(x, y);
            parameters.add(output);
            queue.kernels
                    .dispatch(stack, kernel, parameters, null, new long[] { 1 })
                    .buffers
                    .read(output, result)
                    .execute();
            for (int c = 0; c < 4; c++) {
                assertThat(result.get(c)).isCloseTo(border ? 0.F : expected + c, within(.0001F));
            }
        }
    }

}
