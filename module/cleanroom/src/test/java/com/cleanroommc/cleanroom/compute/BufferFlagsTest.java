package com.cleanroommc.cleanroom.compute;

import com.cleanroommc.cleanroom.compute.buffers.BufferFlags;

import org.junit.jupiter.api.Test;

import net.minecraftforge.fml.common.registry.ForgeTestRunner;

import static org.assertj.core.api.Assertions.assertThat;

@ForgeTestRunner.Isolated
public class BufferFlagsTest {

    @Test
    public void subbufferConflictsTest() {
        assertThat(BufferFlags.READ_ONLY.isConflicting(BufferFlags.WRITE_ONLY)).isTrue();
        assertThat(BufferFlags.READ_ONLY.isConflicting(BufferFlags.READ_WRITE)).isTrue();
        assertThat(BufferFlags.WRITE_ONLY.isConflicting(BufferFlags.READ_ONLY)).isTrue();
        assertThat(BufferFlags.WRITE_ONLY.isConflicting(BufferFlags.READ_WRITE)).isTrue();
        assertThat(BufferFlags.READ_WRITE.isConflicting(BufferFlags.WRITE_ONLY)).isFalse();
        assertThat(BufferFlags.READ_WRITE.isConflicting(BufferFlags.READ_ONLY)).isFalse();
        assertThat(BufferFlags.HOST_WRITE_ONLY.isConflicting(BufferFlags.HOST_READ_ONLY)).isTrue();
        assertThat(BufferFlags.HOST_WRITE_ONLY.isConflicting(BufferFlags.NO_ACCESS)).isFalse();
        assertThat(BufferFlags.HOST_READ_ONLY.isConflicting(BufferFlags.HOST_WRITE_ONLY)).isTrue();
        assertThat(BufferFlags.HOST_READ_ONLY.isConflicting(BufferFlags.NO_ACCESS)).isFalse();
        assertThat(BufferFlags.NO_ACCESS.isConflicting(BufferFlags.HOST_WRITE_ONLY)).isTrue();
        assertThat(BufferFlags.NO_ACCESS.isConflicting(BufferFlags.HOST_READ_ONLY)).isTrue();
    }

}
