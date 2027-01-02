/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata.client;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.awt.image.BufferedImage;
import java.awt.image.ComponentSampleModel;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Random;
import javax.imageio.ImageIO;

import static org.assertj.core.api.Assertions.assertThat;

class StandaloneTexturesTest {

    private static void compare(BufferedImage image) {
        Random random = new Random(1);
        for (int y = 0; y < 5; y++) {
            for (int x = 0; x < 7; x++) {
                image.setRGB(x, y, random.nextInt());
            }
        }
        for (BufferedImage each : new BufferedImage[] { image, image.getSubimage(2, 1, 4, 4) }) {
            int width = each.getWidth();
            int[] out = new int[width * 3];
            StandaloneTextures.argb(each, 1, 3, out);
            assertThat(out).isEqualTo(each.getRGB(0, 1, width, 3, null, 0, width));
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {
                    BufferedImage.TYPE_3BYTE_BGR, BufferedImage.TYPE_4BYTE_ABGR_PRE, BufferedImage.TYPE_BYTE_INDEXED
            })
    void readsTheSamePixelsAsGetRgb(int type) {
        compare(new BufferedImage(7, 5, type));
    }

    @Test
    void readsTheLayoutImageIoGivesAnRgbaPng() throws IOException {
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(7, 5, BufferedImage.TYPE_4BYTE_ABGR), "png", png);
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(png.toByteArray()));
        assertThat(image.getRaster().getSampleModel()).isInstanceOf(ComponentSampleModel.class);
        compare(image);
    }

}
