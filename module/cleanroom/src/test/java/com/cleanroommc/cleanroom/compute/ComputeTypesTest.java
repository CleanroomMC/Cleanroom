package com.cleanroommc.cleanroom.compute;

import com.cleanroommc.cleanroom.compute.images.ChannelOrder;
import com.cleanroommc.cleanroom.compute.images.ChannelType;
import com.cleanroommc.cleanroom.compute.types.BufferType;
import com.cleanroommc.cleanroom.compute.types.ImageType;
import com.cleanroommc.cleanroom.compute.types.OpenCLPrimitive;
import com.cleanroommc.cleanroom.compute.types.OpenCLType;
import com.cleanroommc.cleanroom.compute.types.OpenCLTypeDeserializer;
import com.cleanroommc.cleanroom.compute.types.PipeType;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public class ComputeTypesTest {

    private final Gson gson = new GsonBuilder()
            .registerTypeAdapter(OpenCLType.class, new OpenCLTypeDeserializer())
            .create();

    @ParameterizedTest
    @EnumSource(OpenCLPrimitive.class)
    public void primitiveRoundTripTest(OpenCLPrimitive primitive) {
        assertThat(parse(primitive.toString())).isSameAs(primitive);
    }

    @ParameterizedTest
    @CsvSource({
                    "char2, 2", "char3, 4", "char4, 4", "char8, 8", "char16, 16", "short2, 4", "short3, 8", "short4, 8",
                    "short8, 16", "short16, 32", "int2, 8", "int3, 16", "int4, 16", "int8, 32", "int16, 64",
                    "long2, 16", "long3, 32", "long4, 32", "long8, 64", "long16, 128", "half2, 4", "half3, 8",
                    "half4, 8", "half8, 16", "half16, 32", "float2, 8", "float3, 16", "float4, 16", "float8, 32",
                    "float16, 64", "double2, 16", "double3, 32", "double4, 32", "double8, 64", "double16, 128"
            })
    public void vectorSizeTest(String name, int bytes) {
        OpenCLType vector = parse(name);
        assertThat(vector.sizeof()).isEqualTo(bytes);
        assertThat(vector.toString()).isEqualTo(name);
        assertThat(parse(vector.toString())).isEqualTo(vector);
    }

    @ParameterizedTest
    @ValueSource(strings = {
                    "image1d_t", "image2d_t", "image3d_t", "image1d_buffer_t", "image1d_array_t", "image2d_array_t",
                    "image2d_depth_t", "image2d_array_depth_t", "image2d_msaa_t", "image2d_array_msaa_t"
            })
    public void imageTypeRoundTripTest(String name) {
        ImageType image = (ImageType) parse(name);
        assertThat(image.toString()).isEqualTo(name);
        assertThat(parse(image.toString())).isEqualTo(image);
        assertThat(image.sizeof()).isEqualTo(8);
    }

    @Test
    public void imageTypeFlagsTest() {
        assertThat(parse("image1d_buffer_t")).isEqualTo(new ImageType(1, true, false, false, false));
        assertThat(parse("image2d_array_msaa_depth_t")).isEqualTo(new ImageType(2, false, true, true, true));
        assertThatThrownBy(() -> new ImageType(0, false, false, false,
                false)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ImageType(4, false, false, false,
                false)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ImageType(3, false, true, false,
                false)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ImageType(2, true, false, false,
                false)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ImageType(1, false, false, true,
                false)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ImageType(3, false, false, false,
                true)).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = { "float*", "int4*", "uchar*", "double2*" })
    public void bufferTypeRoundTripTest(String name) {
        BufferType buffer = (BufferType) parse(name);
        assertThat(buffer.sizeof()).isEqualTo(8);
        assertThat(buffer.toString()).isEqualTo(name);
        assertThat(parse(buffer.toString())).isEqualTo(buffer);
    }

    @Test
    public void pipeTypeTest() {
        PipeType pipe = new PipeType(OpenCLPrimitive.INT);
        assertThat(pipe.toString()).isEqualTo("pipe int");
        assertThat(pipe.sizeof()).isEqualTo(8);
        assertThat(parse("pipe int")).isEqualTo(pipe);
    }

    @ParameterizedTest
    @ValueSource(strings = {
                    "", "unknown", "float1", "float5", "float32", "bool4", "sampler_t2", "image4d_t", "int**"
            })
    public void invalidTypeTest(String name) {
        assertThatThrownBy(() -> parse(name)).isInstanceOf(JsonParseException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = { "1", "true", "[]", "{}" })
    public void invalidJsonTest(String json) {
        assertThatThrownBy(() -> gson.fromJson(json, OpenCLType.class)).isInstanceOf(JsonParseException.class);
    }

    @ParameterizedTest
    @EnumSource(ChannelOrder.class)
    public void channelOrderRoundTripTest(ChannelOrder order) {
        assertThat(ChannelOrder.findFromOpenCL(order.order)).isSameAs(order);
    }

    @ParameterizedTest
    @EnumSource(ChannelType.class)
    public void channelTypeRoundTripTest(ChannelType type) {
        assertThat(ChannelType.findFromOpenCL(type.type)).isSameAs(type);
    }

    @Test
    public void channelSizeTest() {
        assertThat(ChannelType.UNORM_INT8.sizeof(ChannelOrder.RGBA)).isEqualTo(4);
        assertThat(ChannelType.HALF_FLOAT.sizeof(ChannelOrder.RGBA)).isEqualTo(8);
        assertThat(ChannelType.FLOAT.sizeof(ChannelOrder.RGBA)).isEqualTo(16);
        assertThat(ChannelType.UNORM_SHORT_565.sizeof(ChannelOrder.RGB)).isEqualTo(2);
        assertThat(ChannelType.UNORM_SHORT_555.sizeof(ChannelOrder.RGBx)).isEqualTo(2);
        assertThat(ChannelType.UNORM_INT_101010.sizeof(ChannelOrder.RGB)).isEqualTo(4);
        assertThat(ChannelType.UNORM_INT_101010_2.sizeof(ChannelOrder.RGBA)).isEqualTo(4);
        assertThatThrownBy(() -> ChannelType.UNORM_SHORT_565.sizeof(ChannelOrder.RGBA)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ChannelType.UNORM_INT_101010_2.sizeof(ChannelOrder.RGB)).isInstanceOf(IllegalArgumentException.class);
    }

    private OpenCLType parse(String type) {
        return gson.fromJson(gson.toJson(type), OpenCLType.class);
    }

}
