package com.cleanroommc.cleanroom.compute.kernels.params;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ArrayParameterPaddingTest {

    @Test
    void threeComponentsHaveFourComponentStorage() {
        assertThat(new ArrayIntParameter(1, 2, 3).values()).isEqualTo(new int[] { 1, 2, 3, 0 });
        assertThat(new ArrayShortParameter((short) 1, (short) 2, (short) 3).values()).isEqualTo(new short[] {
                        1, 2, 3, 0
                });
        assertThat(new ArrayLongParameter(1, 2, 3).values()).isEqualTo(new long[] { 1, 2, 3, 0 });
        assertThat(new ArrayFloatParameter(1, 2, 3).values()).isEqualTo(new float[] { 1, 2, 3, 0 });
        assertThat(new ArrayDoubleParameter(1, 2, 3).values()).isEqualTo(new double[] { 1, 2, 3, 0 });
    }

    @Test
    void paddingDoesNotModifyTheInput() {
        int[] original = { 1, 2, 3 };
        new ArrayIntParameter(original);
        assertThat(original).isEqualTo(new int[] { 1, 2, 3 });
        assertThat(new ArrayIntParameter(1, 2).values().length).isEqualTo(2);
        assertThat(new ArrayIntParameter(1, 2, 3, 4).values().length).isEqualTo(4);
        assertThatThrownBy(() -> new ArrayIntParameter(new int[5])).isInstanceOf(IllegalArgumentException.class);
    }

}
