package com.cleanroommc.cleanroom.compute;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DeviceOrderingTest {

    @Test
    void distantHandlesRemainDistinct() {
        Device first = device(1);
        Device second = device(0x1_0000_0001L);
        assertThat(first.compareTo(second) < 0).isTrue();
        assertThat(second.compareTo(first) > 0).isTrue();
        assertThat(first.compareTo(device(1))).isEqualTo(0);
        assertThat(device(Long.MIN_VALUE).compareTo(device(Long.MAX_VALUE)) < 0).isTrue();
    }

    private Device device(long handle) {
        return new Device(handle, null, new long[0], 0, false, false, false, 0, 0);
    }

}
