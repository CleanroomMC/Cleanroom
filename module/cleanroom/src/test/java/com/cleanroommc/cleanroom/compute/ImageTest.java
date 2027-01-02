package com.cleanroommc.cleanroom.compute;

import com.cleanroommc.cleanroom.compute.buffers.Buffer;
import com.cleanroommc.cleanroom.compute.buffers.BufferFlags;
import com.cleanroommc.cleanroom.compute.cmd.CommandQueue;
import com.cleanroommc.cleanroom.compute.images.ChannelOrder;
import com.cleanroommc.cleanroom.compute.images.ChannelType;
import com.cleanroommc.cleanroom.compute.images.Image;
import com.cleanroommc.cleanroom.compute.images.Image1D;
import com.cleanroommc.cleanroom.compute.images.Image1DArray;
import com.cleanroommc.cleanroom.compute.images.Image1DBuffer;
import com.cleanroommc.cleanroom.compute.images.Image2D;
import com.cleanroommc.cleanroom.compute.images.Image2DArray;
import com.cleanroommc.cleanroom.compute.images.Image3D;
import com.cleanroommc.cleanroom.compute.kernels.Kernel;
import com.cleanroommc.cleanroom.compute.kernels.params.KernelParameterList;
import com.cleanroommc.cleanroom.compute.programs.ComputeProgram;

import org.joml.Vector2L;
import org.joml.Vector3L;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.common.registry.ForgeTestRunner;
import org.lwjgl.BufferUtils;
import org.lwjgl.opencl.CL10;
import org.lwjgl.opencl.CL12;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@ForgeTestRunner.Isolated
@ExtendWith(OpenCLTest.class)
public class ImageTest {

    protected static CommandQueue queue;
    protected static ComputeProgram program;

    @BeforeAll
    public static void setup() {
        assumeTrue(Compute.isAvailable(), "OpenCL is unavailable.");
        assumeTrue(Compute.instance().supportsImages, "Images are not supported.");
        queue = Compute.instance().queueDispatch.dispatch("image_test", true, false, false);
    }

    @AfterAll
    public static void cleanup() {
        if (queue != null) {
            queue.close();
        }
        program = null;
    }

    protected static ComputeProgram imageProgram() {
        if (program == null) {
            ResourceLocation location = new ResourceLocation("cleanroom", "image_test");
            Compute.instance().registerProgram(location);
            Compute.instance().compilePrograms();
            program = Compute.instance().programs.get(location);
            assertThat(program).isNotNull();
        }
        return program;
    }

    protected static FloatBuffer values(MemoryStack stack, int count) {
        FloatBuffer values = stack.mallocFloat(count);
        for (int i = 0; i < count; i++) {
            values.put(i, (i - 17) * .125F);
        }
        return values;
    }

    protected static void assertValues(FloatBuffer expected, FloatBuffer actual) {
        assertThat(actual.remaining()).isEqualTo(expected.remaining());
        for (int i = 0; i < expected.remaining(); i++) {
            assertThat(actual.get(actual.position() + i))
                    .as("Element " + i)
                    .isEqualTo(expected.get(expected.position() + i));
        }
    }

    protected static boolean supports3DImageWrites() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var device = stack.mallocPointer(1);
            assertThat(CL10.clGetCommandQueueInfo(queue.commandQueue, CL10.CL_QUEUE_DEVICE, device,
                    null)).isEqualTo(CL10.CL_SUCCESS);
            return Compute.instance().getDevice(device.get(0)).capabilities().cl_khr_3d_image_writes;
        }
    }

    @Test
    public void imageBufferAliasingTest() {
        try (MemoryStack stack = MemoryStack.stackPush(); Buffer buffer = new Buffer(stack, 7 * 4 * Float.BYTES,
                BufferFlags.READ_WRITE); Image1DBuffer image = new Image1DBuffer(stack, BufferFlags.READ_WRITE, 7,
                buffer, ChannelType.FLOAT, ChannelOrder.RGBA)) {
            int[] type = new int[1];
            assertThat(CL10.clGetMemObjectInfo(image.handle, CL10.CL_MEM_TYPE, type, null)).isEqualTo(CL10.CL_SUCCESS);
            assertThat(type[0]).isEqualTo(CL12.CL_MEM_OBJECT_IMAGE1D_BUFFER);
            assertThat(image.parent).isSameAs(buffer);
            FloatBuffer expected = values(stack, 7 * 4);
            FloatBuffer result = stack.mallocFloat(7 * 4);
            queue.buffers.write(stack, buffer, expected, 0, false).images.read(image, 0L, 7L, 0, 0, result).execute();
            assertValues(expected, result);
            queue.images
                    .fill(stack, image, stack.floats(1.F, 2.F, 3.F, 4.F), 0L, 7L)
                    .buffers
                    .read(buffer, result)
                    .execute();
            for (int i = 0; i < result.capacity(); i++) {
                assertThat(result.get(i)).isEqualTo((float) (i % 4 + 1));
            }
        }
    }

    @Test
    public void imageHostMemoryTest() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var host = stack.malloc(7 * 5 * 4 * Float.BYTES);
            FloatBuffer expected = host.asFloatBuffer();
            for (int i = 0; i < expected.capacity(); i++) {
                expected.put(i, i * .25F);
            }
            try (Image2D image = new Image2D(stack, BufferFlags.READ_WRITE, 7, 5, 0, ChannelType.FLOAT,
                    ChannelOrder.RGBA, host)) {
                FloatBuffer result = stack.mallocFloat(expected.capacity());
                queue.images
                        .read(stack, image, new Vector2L(0, 0), 0, new Vector2L(7, 5), 0, 0, result, true)
                        .execute();
                assertValues(expected, result);
            }
        }
    }

    @Test
    public void imageIntegerFillTest() {
        try (MemoryStack stack = MemoryStack.stackPush(); Image2D image = new Image2D(stack, BufferFlags.READ_WRITE, 7,
                5, 0, ChannelType.SIGNED_INT32, ChannelOrder.RGBA, null)) {
            int[] color = new int[] { -17, 0, 42, 123456 };
            int[] result = new int[3 * 2 * 4];
            queue.images
                    .fill(stack, image, color, new Vector2L(1, 1), new Vector2L(3, 2))
                    .images
                    .read(image, new Vector2L(1, 1), new Vector2L(3, 2), 0, 0, result)
                    .execute();
            for (int i = 0; i < result.length; i++) {
                assertThat(result[i]).isEqualTo(color[i % 4]);
            }
        }
    }

    @ParameterizedTest
    @EnumSource(Shape.class)
    public void imageCreationTest(Shape shape) {
        try (MemoryStack stack = MemoryStack.stackPush(); ImageResource resource = createImage(stack, shape)) {
            assertThat(resource.image.handle).isNotEqualTo(0);
        }
    }

    @ParameterizedTest
    @EnumSource(Shape.class)
    public void imageFillTest(Shape shape) {
        try (MemoryStack stack = MemoryStack.stackPush(); ImageResource resource = createImage(stack, shape)) {
            FloatBuffer color = stack.floats(.25F, -.5F, .75F, 1.F);
            FloatBuffer result = stack.mallocFloat(shape.regionElements());
            queue.images
                    .fill(stack, resource.image, color, shape.origin(), shape.region())
                    .images
                    .read(resource.image, shape.origin(), shape.region(), 0, 0, result)
                    .execute();
            for (int i = 0; i < result.capacity(); i++) {
                assertThat(result.get(i)).as("Element " + i).isEqualTo(color.get(i % 4));
            }
        }
    }

    @ParameterizedTest
    @EnumSource(value = Shape.class, names = { "IMAGE_3D", "IMAGE_2D_ARRAY" }, mode = EnumSource.Mode.EXCLUDE)
    public void imageArrayFillTest(Shape shape) {
        try (MemoryStack stack = MemoryStack.stackPush(); ImageResource resource = createImage(stack, shape)) {
            float[] color = new float[] { .125F, .25F, -.5F, 1.F };
            float[] result = new float[shape.regionElements()];
            queue.images
                    .fill(stack, resource.image, color, shape.origin(), shape.region())
                    .images
                    .read(resource.image, shape.origin(), shape.region(), 0, 0, result)
                    .execute();
            for (int i = 0; i < result.length; i++) {
                assertThat(result[i]).as("Element " + i).isEqualTo(color[i % 4]);
            }
        }
    }

    @ParameterizedTest
    @EnumSource(Shape.class)
    public void imageWriteTest(Shape shape) {
        try (MemoryStack stack = MemoryStack.stackPush(); ImageResource resource = createImage(stack, shape)) {
            FloatBuffer expected = values(stack, shape.regionElements());
            FloatBuffer result = stack.mallocFloat(shape.regionElements());
            queue.images
                    .write(stack, resource.image, shape.origin(), 0, shape.region(), 0, 0, expected, false)
                    .images
                    .read(resource.image, shape.origin(), shape.region(), 0, 0, result)
                    .execute();
            assertValues(expected, result);
        }
    }

    @ParameterizedTest
    @EnumSource(value = Shape.class, names = { "IMAGE_3D", "IMAGE_2D_ARRAY" }, mode = EnumSource.Mode.EXCLUDE)
    public void imageArrayWriteTest(Shape shape) {
        try (MemoryStack stack = MemoryStack.stackPush(); ImageResource resource = createImage(stack, shape)) {
            float[] expected = new float[shape.regionElements()];
            values(stack, expected.length).get(expected);
            float[] result = new float[expected.length];
            queue.images
                    .write(stack, resource.image, shape.origin(), 0, shape.region(), 0, 0, expected)
                    .images
                    .read(resource.image, shape.origin(), shape.region(), 0, 0, result)
                    .execute();
            assertThat(result).isEqualTo(expected);
        }
    }

    @ParameterizedTest
    @EnumSource(Shape.class)
    public void imagePixelWriteTest(Shape shape) {
        try (MemoryStack stack = MemoryStack.stackPush(); ImageResource resource = createImage(stack, shape)) {
            FloatBuffer result = stack.mallocFloat(shape.regionElements());
            FloatBuffer color = stack.floats(2.F, 3.F, 4.F, 5.F);
            Object last = shape.coordinates(1, 0, 0);
            Object pixel = shape.coordinates(1, 1, 1);
            queue.images
                    .fill(stack, resource.image, stack.floats(0.F, 0.F, 0.F, 0.F), shape.origin(), shape.region())
                    .images
                    .write(resource.image, last, pixel, 0, 0, color)
                    .images
                    .read(resource.image, shape.origin(), shape.region(), 0, 0, result)
                    .execute();
            for (int i = 0; i < result.capacity(); i++) {
                assertThat(result.get(i)).as("Element " + i).isEqualTo(i >= 4 && i < 8 ? color.get(i % 4) : 0.F);
            }
        }
    }

    @ParameterizedTest
    @EnumSource(Shape.class)
    public void imageCopyTest(Shape shape) {
        try (MemoryStack stack = MemoryStack.stackPush(); ImageResource source = createImage(stack,
                shape); ImageResource destination = createImage(stack, shape)) {
            FloatBuffer expected = values(stack, shape.regionElements());
            FloatBuffer result = stack.mallocFloat(shape.regionElements());
            queue.images
                    .write(stack, source.image, shape.origin(), 0, shape.region(), 0, 0, expected, false)
                    .images
                    .copy(source.image, destination.image, shape.origin(), shape.origin(), shape.region())
                    .images
                    .read(destination.image, shape.origin(), shape.region(), 0, 0, result)
                    .execute();
            assertValues(expected, result);
        }
    }

    @ParameterizedTest
    @EnumSource(Shape.class)
    public void imageOffsetCopyTest(Shape shape) {
        try (MemoryStack stack = MemoryStack.stackPush(); ImageResource source = createImage(stack,
                shape); ImageResource destination = createImage(stack, shape)) {
            FloatBuffer expected = values(stack, shape.regionElements());
            FloatBuffer result = stack.mallocFloat(shape.regionElements());
            CommandQueue.Event write = queue.images.write(stack, source.image, shape.origin(), 0, shape.region(), 0, 0,
                    expected, false);
            int regionWidth = 3;
            int regionHeight = shape.height > 1 ? shape.height - 1 : 1;
            int regionDepth = shape.depth > 1 ? shape.depth - 1 : 1;
            Object region = shape.coordinates(regionWidth, regionHeight, regionDepth);
            Object from = shape.coordinates(1, 0, 0);
            Object to = shape.coordinates(3, 0, 0);
            queue.images
                    .fill(stack, destination.image, stack.floats(-1.F, -1.F, -1.F, -1.F), shape.origin(),
                            shape.region())
                    .images
                    .copy(source.image, destination.image, from, to, region, write)
                    .images
                    .read(destination.image, shape.origin(), shape.region(), 0, 0, result)
                    .execute();
            int readWidth = shape.width;
            int readHeight = shape.height;
            int readDepth = shape.depth;
            for (int z = 0; z < readDepth; z++) {
                for (int y = 0; y < readHeight; y++) {
                    for (int x = 0; x < readWidth; x++) {
                        for (int c = 0; c < 4; c++) {
                            int index = ((z * readHeight + y) * readWidth + x) * 4 + c;
                            int sourceIndex = ((z * readHeight + y) * readWidth + x - 2) * 4 + c;
                            assertThat(result.get(index))
                                    .as(String.format("Element (%d;%d;%d;%d)", x, y, z, c))
                                    .isEqualTo(x >= 3 && x < 6 && y < regionHeight && z < regionDepth
                                                    ? expected.get(sourceIndex)
                                                    : -1.F);
                        }
                    }
                }
            }
        }
    }

    @ParameterizedTest
    @EnumSource(value = Shape.class, names = { "IMAGE_2D" })
    public void imagePitchedTransferTest(Shape shape) {
        try (MemoryStack stack = MemoryStack.stackPush(); ImageResource resource = createImage(stack, shape)) {
            int row = shape.width * 4 + 8;
            int rows = shape.height;
            int slices = shape == Shape.IMAGE_2D ? 1 : shape.depth;
            int slice = row * (rows + 1);
            int count = slice * rows * slices;
            FloatBuffer expected = values(stack, count);
            FloatBuffer result = stack.mallocFloat(count);
            for (int i = 0; i < count; i++) {
                result.put(i, -999.F);
            }
            long slicePitch = shape == Shape.IMAGE_2D ? 0 : (long) slice * Float.BYTES;
            queue.images
                    .write(stack, resource.image, shape.origin(), 0, shape.region(), (long) row * Float.BYTES,
                            slicePitch, expected, false)
                    .images
                    .read(resource.image, shape.origin(), shape.region(), (long) row * Float.BYTES, slicePitch, result)
                    .execute();
            boolean[] touched = new boolean[count];
            for (int z = 0; z < slices; z++) {
                for (int y = 0; y < rows; y++) {
                    for (int x = 0; x < shape.width * 4; x++) {
                        int index = z * slice + y * row + x;
                        touched[index] = true;
                    }
                }
            }
            for (int i = 0; i < count; i++) {
                assertThat(result.get(i)).as("Element " + i).isEqualTo(touched[i] ? expected.get(i) : -999.F);
            }
        }
    }

    @ParameterizedTest
    @EnumSource(value = Shape.class, names = { "IMAGE_3D", "IMAGE_2D_ARRAY" }, mode = EnumSource.Mode.EXCLUDE)
    public void imageKernelReadTest(Shape shape) {
        Kernel kernel = imageProgram().kernel("read_" + shape.suffix);
        try (MemoryStack stack = MemoryStack.stackPush(); ImageResource resource = createImage(stack,
                shape); Buffer output = new Buffer(stack, (shape.width - 1L) * 4 * Float.BYTES,
                BufferFlags.READ_WRITE)) {
            FloatBuffer expected = values(stack, shape.regionElements());
            FloatBuffer result = stack.mallocFloat((shape.width - 1) * 4);
            KernelParameterList parameters = new KernelParameterList(kernel);
            parameters.add(resource.image);
            parameters.add(output);
            queue.images
                    .write(stack, resource.image, shape.origin(), 0, shape.region(), 0, 0, expected, false)
                    .kernels
                    .dispatch(kernel, parameters, null, new long[] { shape.width - 1 })
                    .buffers
                    .read(output, result)
                    .execute();
            for (int i = 0; i < result.capacity(); i++) {
                assertThat(result.get(i)).isEqualTo(expected.get(i));
            }
        }
    }

    @ParameterizedTest
    @EnumSource(value = Shape.class, names = { "IMAGE_3D", "IMAGE_2D_ARRAY" })
    public void imageArrayKernelReadTest(Shape shape) {
        Kernel kernel = imageProgram().kernel("read_" + shape.suffix);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            FloatBuffer expected = values(stack, shape.elements());
            long requiredHostSize = shape == Shape.IMAGE_3D
                    ? (long) shape.width * 16 * shape.width * shape.height * 16
                    : (long) shape.elements() * Float.BYTES;
            ByteBuffer host = BufferUtils.createByteBuffer(Math.multiplyExact(shape.elements(), Float.BYTES));
            FloatBuffer hostValues = host.asFloatBuffer();
            for (int i = 0; i < expected.capacity(); i++) {
                hostValues.put(i, expected.get(i));
            }
            Image<?> image = shape == Shape.IMAGE_3D
                    ? new Image3D(stack, BufferFlags.READ_WRITE, shape.width, shape.height, shape.depth, 0,
                            ChannelType.FLOAT, ChannelOrder.RGBA, host)
                    : new Image2DArray(stack, BufferFlags.READ_WRITE, shape.width, shape.height, 0, shape.depth,
                            ChannelType.FLOAT, ChannelOrder.RGBA, host);
            try (ImageResource resource = new ImageResource(image, null); Buffer output = new Buffer(stack,
                    (long) shape.elements() * Float.BYTES, BufferFlags.READ_WRITE)) {
                FloatBuffer result = stack.mallocFloat(shape.elements());
                KernelParameterList parameters = new KernelParameterList(kernel);
                parameters.add(resource.image);
                parameters.add(output);
                queue.kernels
                        .dispatch(stack, kernel, parameters, null, new long[] { shape.elements() / 4 })
                        .buffers
                        .read(output, result)
                        .execute();
                assertValues(expected, result);
            }
        }
    }

    @ParameterizedTest
    @EnumSource(value = Shape.class, names = { "IMAGE_3D", "IMAGE_2D_ARRAY" }, mode = EnumSource.Mode.EXCLUDE)
    public void imageKernelWriteTest(Shape shape) {
        assumeTrue(shape != Shape.IMAGE_3D || supports3DImageWrites(), "3D image writes are not supported.");
        ComputeProgram writeProgram = imageProgram();
        if (shape == Shape.IMAGE_3D) {
            ResourceLocation location = new ResourceLocation("cleanroom", "image_3d_write_test");
            Compute.instance().registerProgram(location);
            Compute.instance().compilePrograms();
            writeProgram = Compute.instance().programs.get(location);
        }
        Kernel kernel = writeProgram.kernel("write_" + shape.suffix);
        try (MemoryStack stack = MemoryStack.stackPush(); ImageResource resource = createImage(stack, shape)) {
            FloatBuffer result = stack.mallocFloat((shape.width - 1) * 4);
            KernelParameterList parameters = new KernelParameterList(kernel);
            parameters.add(resource.image);
            queue.kernels
                    .dispatch(stack, kernel, parameters, null, new long[] { shape.width - 1 })
                    .images
                    .read(resource.image, shape.origin(), shape.coordinates(shape.width - 1, 1, 1), 0, 0, result)
                    .execute();
            for (int i = 0; i < result.capacity(); i++) {
                assertThat(result.get(i)).as("Element " + i).isEqualTo((float) i);
            }
        }
    }

    @ParameterizedTest
    @EnumSource(Shape.class)
    public void imageInteriorTransferTest(Shape shape) {
        try (MemoryStack stack = MemoryStack.stackPush(); ImageResource resource = createImage(stack, shape)) {
            Object from = shape.coordinates(1, shape.height > 1 ? 1 : 0, shape.depth > 1 ? 1 : 0);
            Object region = shape.coordinates(3, 1, 1);
            FloatBuffer expected = values(stack, 12);
            FloatBuffer result = stack.mallocFloat(12);
            queue.images
                    .write(stack, resource.image, from, 0, region, 0, 0, expected, false)
                    .images
                    .read(resource.image, from, region, 0, 0, result)
                    .execute();
            assertValues(expected, result);
        }
    }

    @ParameterizedTest
    @EnumSource(Shape.class)
    public void imageInteriorFillTest(Shape shape) {
        try (MemoryStack stack = MemoryStack.stackPush(); ImageResource resource = createImage(stack, shape)) {
            Object from = shape.coordinates(1, shape.height > 1 ? 1 : 0, shape.depth > 1 ? 1 : 0);
            Object region = shape.coordinates(3, 1, 1);
            FloatBuffer color = stack.floats(.25F, -.5F, .75F, 1.F);
            FloatBuffer result = stack.mallocFloat(12);
            queue.images
                    .fill(stack, resource.image, color, from, region)
                    .images
                    .read(resource.image, from, region, 0, 0, result)
                    .execute();
            for (int i = 0; i < result.capacity(); i++) {
                assertThat(result.get(i)).isEqualTo(color.get(i % 4));
            }
        }
    }

    @ParameterizedTest
    @EnumSource(Shape.class)
    public void imageInteriorCopyTest(Shape shape) {
        try (MemoryStack stack = MemoryStack.stackPush(); ImageResource source = createImage(stack,
                shape); ImageResource destination = createImage(stack, shape)) {
            Object region = shape.coordinates(3, 1, 1);
            Object from = shape.coordinates(1, 0, 0);
            Object to = shape.coordinates(2, 0, 0);
            FloatBuffer expected = values(stack, 12);
            FloatBuffer result = stack.mallocFloat(12);
            queue.images
                    .write(stack, source.image, from, 0, region, 0, 0, expected, false)
                    .images
                    .copy(source.image, destination.image, from, to, region)
                    .images
                    .read(destination.image, to, region, 0, 0, result)
                    .execute();
            assertValues(expected, result);
        }
    }

    protected ImageResource createImage(MemoryStack stack, Shape shape) {
        Buffer buffer = shape == Shape.IMAGE_1D_BUFFER
                ? new Buffer(stack, shape.elements() * Float.BYTES, BufferFlags.READ_WRITE)
                : null;
        try {
            Image<?> image = switch (shape) {
                case IMAGE_1D ->
                        new Image1D(stack, BufferFlags.READ_WRITE, shape.width, 0, ChannelType.FLOAT, ChannelOrder.RGBA,
                                null);
                case IMAGE_2D ->
                        new Image2D(stack, BufferFlags.READ_WRITE, shape.width, shape.height, 0, ChannelType.FLOAT,
                                ChannelOrder.RGBA, null);
                case IMAGE_3D ->
                        new Image3D(stack, BufferFlags.READ_WRITE, shape.width, shape.height, shape.depth, 0,
                                ChannelType.FLOAT, ChannelOrder.RGBA, null);
                case IMAGE_1D_BUFFER ->
                        new Image1DBuffer(stack, BufferFlags.READ_WRITE, shape.width, buffer, ChannelType.FLOAT,
                                ChannelOrder.RGBA);
                case IMAGE_1D_ARRAY ->
                        new Image1DArray(stack, BufferFlags.READ_WRITE, shape.width, 0, shape.height, ChannelType.FLOAT,
                                ChannelOrder.RGBA, null);
                case IMAGE_2D_ARRAY ->
                        new Image2DArray(stack, BufferFlags.READ_WRITE, shape.width, shape.height, 0, shape.depth,
                                ChannelType.FLOAT, ChannelOrder.RGBA, null);
            };
            return new ImageResource(image, buffer);
        } catch (Throwable e) {
            if (buffer != null) {
                buffer.close();
            }
            throw e;
        }
    }

    public enum Shape {

        IMAGE_1D(7, 1, 1, "1d"),
        IMAGE_2D(7, 5, 1, "2d"),
        IMAGE_3D(7, 5, 3, "3d"),
        IMAGE_1D_BUFFER(7, 1, 1, "1d_buffer"),
        IMAGE_1D_ARRAY(7, 3, 1, "1d_array"),
        IMAGE_2D_ARRAY(7, 5, 3, "2d_array");

        final int width;
        final int height;
        final int depth;
        final String suffix;

        Shape(int width, int height, int depth, String suffix) {
            this.width = width;
            this.height = height;
            this.depth = depth;
            this.suffix = suffix;
        }

        Object coordinates(long x, long y, long z) {
            return switch (this) {
                case IMAGE_1D, IMAGE_1D_BUFFER -> x;
                case IMAGE_2D, IMAGE_1D_ARRAY -> new Vector2L(x, y);
                case IMAGE_3D, IMAGE_2D_ARRAY ->
                        new Vector3L(Math.toIntExact(x), Math.toIntExact(y), Math.toIntExact(z));
            };
        }

        Object origin() {
            return coordinates(0, 0, 0);
        }

        Object region() {
            return coordinates(width, height, depth);
        }

        int elements() {
            return width * height * depth * 4;
        }

        int regionElements() {
            return elements();
        }

    }

    protected static class ImageResource implements AutoCloseable {

        final Image<Object> image;
        final Buffer buffer;

        @SuppressWarnings("unchecked")
        ImageResource(Image<?> image, Buffer buffer) {
            this.image = (Image<Object>) image;
            this.buffer = buffer;
        }

        @Override
        public void close() {
            try {
                image.close();
            } finally {
                if (buffer != null) {
                    buffer.close();
                }
            }
        }

    }

}
