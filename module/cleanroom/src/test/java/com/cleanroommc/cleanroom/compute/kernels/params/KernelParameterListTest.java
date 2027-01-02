package com.cleanroommc.cleanroom.compute.kernels.params;

import com.cleanroommc.cleanroom.compute.kernels.Kernel;
import com.cleanroommc.cleanroom.compute.types.OpenCLPrimitive;
import com.cleanroommc.cleanroom.compute.types.OpenCLType;

import com.google.common.collect.ImmutableMap;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import net.minecraftforge.fml.common.registry.ForgeTestRunner;

import java.util.ArrayList;
import java.util.NoSuchElementException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@ForgeTestRunner.Isolated
public class KernelParameterListTest {

    @Test
    public void emptyParameterListTest() {
        KernelParameterList parameters = new KernelParameterList(kernel(0));
        assertThat(parameters.size()).isEqualTo(0);
        assertThat(parameters.capacity()).isEqualTo(0);
        assertThat(parameters.isComplete()).isTrue();
        assertThat(parameters.iterator().hasNext()).isFalse();
        assertThatThrownBy(() -> parameters.iterator().next()).isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(() -> parameters.add(1)).isInstanceOf(IndexOutOfBoundsException.class);
    }

    @Test
    public void scalarParameterListTest() {
        KernelParameterList parameters = new KernelParameterList(kernel(6));
        assertThat(parameters.isComplete()).isFalse();
        parameters.add((byte) 1);
        parameters.add((short) 2);
        parameters.add(3);
        parameters.add(4L);
        parameters.add(5.F);
        parameters.add(6.);
        assertThat(parameters.size()).isEqualTo(6);
        assertThat(parameters.isComplete()).isTrue();
        var iterator = parameters.iterator();
        assertThat(iterator.next()).isEqualTo(new ScalarByteParameter((byte) 1));
        assertThat(iterator.next()).isEqualTo(new ScalarShortParameter((short) 2));
        assertThat(iterator.next()).isEqualTo(new ScalarIntegerParameter(3));
        assertThat(iterator.next()).isEqualTo(new ScalarLongParameter(4));
        assertThat(iterator.next()).isEqualTo(new ScalarFloatParameter(5));
        assertThat(iterator.next()).isEqualTo(new ScalarDoubleParameter(6));
        assertThat(iterator.hasNext()).isFalse();
        assertThatThrownBy(iterator::next).isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(() -> parameters.add(7)).isInstanceOf(IndexOutOfBoundsException.class);
    }

    @Test
    public void vectorParameterListTest() {
        KernelParameterList parameters = new KernelParameterList(kernel(6));
        parameters.add((byte) 1, (byte) 2, (byte) 3);
        parameters.add((short) 1, (short) 2, (short) 3);
        parameters.add(1, 2, 3);
        parameters.add(1L, 2L, 3L);
        parameters.add(new Vector3f(1, 2, 3));
        parameters.add(1., 2., 3.);
        var iterator = parameters.iterator();
        assertThat(iterator.next()).isEqualTo(new Vector4bParameter((byte) 1, (byte) 2, (byte) 3, (byte) 0));
        assertThat(iterator.next()).isEqualTo(new Vector4sParameter((short) 1, (short) 2, (short) 3, (short) 0));
        assertThat(iterator.next()).isEqualTo(new Vector4iParameter(1, 2, 3, 0));
        assertThat(iterator.next()).isEqualTo(new Vector4lParameter(1, 2, 3, 0));
        assertThat(iterator.next()).isEqualTo(new Vector4fParameter(1, 2, 3, 0));
        assertThat(iterator.next()).isEqualTo(new Vector4dParameter(1, 2, 3, 0));
    }

    @Test
    public void parameterIterationTest() {
        KernelParameterList parameters = new KernelParameterList(kernel(3));
        parameters.add(1);
        parameters.add(2);
        var expected = new ArrayList<KernelParameter>();
        expected.add(new ScalarIntegerParameter(1));
        expected.add(new ScalarIntegerParameter(2));
        var actual = new ArrayList<KernelParameter>();
        parameters.forEach(actual::add);
        assertThat(actual).isEqualTo(expected);
        actual.clear();
        assertThat(parameters.spliterator().estimateSize()).isEqualTo(2);
        parameters.spliterator().forEachRemaining(actual::add);
        assertThat(actual).isEqualTo(expected);
        assertThatThrownBy(() -> parameters.forEach(null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    public void byteVectorParametersTest() {
        KernelParameterList parameters = new KernelParameterList(kernel(2));
        parameters.add((byte) 1, (byte) 2);
        parameters.add((byte) 1, (byte) 2, (byte) 3, (byte) 4);
        var iterator = parameters.iterator();
        assertThat(iterator.next()).isEqualTo(new Vector2bParameter((byte) 1, (byte) 2));
        assertThat(iterator.next()).isEqualTo(new Vector4bParameter((byte) 1, (byte) 2, (byte) 3, (byte) 4));
        assertThat(parameters.isComplete()).isTrue();
    }

    @Test
    public void shortVectorParametersTest() {
        KernelParameterList parameters = new KernelParameterList(kernel(2));
        parameters.add((short) 1, (short) 2);
        parameters.add((short) 1, (short) 2, (short) 3, (short) 4);
        var iterator = parameters.iterator();
        assertThat(iterator.next()).isEqualTo(new Vector2sParameter((short) 1, (short) 2));
        assertThat(iterator.next()).isEqualTo(new Vector4sParameter((short) 1, (short) 2, (short) 3, (short) 4));
        assertThat(parameters.isComplete()).isTrue();
    }

    @Test
    public void intVectorParametersTest() {
        KernelParameterList parameters = new KernelParameterList(kernel(2));
        parameters.add(1, 2);
        parameters.add(1, 2, 3, 4);
        var iterator = parameters.iterator();
        assertThat(iterator.next()).isEqualTo(new Vector2iParameter(1, 2));
        assertThat(iterator.next()).isEqualTo(new Vector4iParameter(1, 2, 3, 4));
        assertThat(parameters.isComplete()).isTrue();
    }

    @Test
    public void longVectorParametersTest() {
        KernelParameterList parameters = new KernelParameterList(kernel(2));
        parameters.add(1L, 2L);
        parameters.add(1L, 2L, 3L, 4L);
        var iterator = parameters.iterator();
        assertThat(iterator.next()).isEqualTo(new Vector2lParameter(1L, 2L));
        assertThat(iterator.next()).isEqualTo(new Vector4lParameter(1L, 2L, 3L, 4L));
        assertThat(parameters.isComplete()).isTrue();
    }

    @Test
    public void floatVectorParametersTest() {
        KernelParameterList parameters = new KernelParameterList(kernel(2));
        parameters.add(1.F, 2.F);
        parameters.add(1.F, 2.F, 3.F, 4.F);
        var iterator = parameters.iterator();
        assertThat(iterator.next()).isEqualTo(new Vector2fParameter(1.F, 2.F));
        assertThat(iterator.next()).isEqualTo(new Vector4fParameter(1.F, 2.F, 3.F, 4.F));
        assertThat(parameters.isComplete()).isTrue();
    }

    @Test
    public void doubleVectorParametersTest() {
        KernelParameterList parameters = new KernelParameterList(kernel(2));
        parameters.add(1., 2.);
        parameters.add(1., 2., 3., 4.);
        var iterator = parameters.iterator();
        assertThat(iterator.next()).isEqualTo(new Vector2dParameter(1., 2.));
        assertThat(iterator.next()).isEqualTo(new Vector4dParameter(1., 2., 3., 4.));
        assertThat(parameters.isComplete()).isTrue();
    }

    @Test
    public void shortArrayParameterTest() {
        KernelParameterList parameters = new KernelParameterList(kernel(1));
        short[] values = new short[] { 1, 2, 3, 4 };
        parameters.add(values);
        assertThat(parameters.iterator().next()).isEqualTo(new ArrayShortParameter(values));
        assertThat(parameters.isComplete()).isTrue();
    }

    @Test
    public void intArrayParameterTest() {
        KernelParameterList parameters = new KernelParameterList(kernel(1));
        int[] values = new int[] { 1, 2, 3, 4 };
        parameters.add(values);
        assertThat(parameters.iterator().next()).isEqualTo(new ArrayIntParameter(values));
        assertThat(parameters.isComplete()).isTrue();
    }

    @Test
    public void longArrayParameterTest() {
        KernelParameterList parameters = new KernelParameterList(kernel(1));
        long[] values = new long[] { 1, 2, 3, 4 };
        parameters.add(values);
        assertThat(parameters.iterator().next()).isEqualTo(new ArrayLongParameter(values));
        assertThat(parameters.isComplete()).isTrue();
    }

    @Test
    public void floatArrayParameterTest() {
        KernelParameterList parameters = new KernelParameterList(kernel(1));
        float[] values = new float[] { 1, 2, 3, 4 };
        parameters.add(values);
        assertThat(parameters.iterator().next()).isEqualTo(new ArrayFloatParameter(values));
        assertThat(parameters.isComplete()).isTrue();
    }

    @Test
    public void doubleArrayParameterTest() {
        KernelParameterList parameters = new KernelParameterList(kernel(1));
        double[] values = new double[] { 1, 2, 3, 4 };
        parameters.add(values);
        assertThat(parameters.iterator().next()).isEqualTo(new ArrayDoubleParameter(values));
        assertThat(parameters.isComplete()).isTrue();
    }

    @Test
    public void incompleteParametersTest() {
        Kernel kernel = kernel(2);
        KernelParameterList parameters = new KernelParameterList(kernel);
        parameters.add(1);
        assertThatThrownBy(() -> parameters.bindAllParameters(kernel)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new KernelParameterList(null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> parameters.bindAllParameters(null)).isInstanceOf(NullPointerException.class);
    }

    private Kernel kernel(int count) {
        ImmutableMap.Builder<String, OpenCLType> arguments = ImmutableMap.builder();
        for (int i = 0; i < count; i++) {
            arguments.put("arg" + i, OpenCLPrimitive.INT);
        }
        ImmutableMap<String, OpenCLType> types = arguments.build();
        return new Kernel(0, types.size(), types, 1, false, false, false);
    }

}
