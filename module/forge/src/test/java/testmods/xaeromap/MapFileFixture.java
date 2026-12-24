/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package testmods.xaeromap;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/** The shape of Xaero's World Map's pixel saving, written for this test: raw ids to and from a stream. */
public class MapFileFixture {

    private final Builder overlayBuilder = new Builder();

    public void savePixel(Pixel pixel, DataOutputStream out) throws IOException {
        out.writeInt(pixel.getState());
        saveOverlay(new Overlay(pixel.overlay), out);
        int biome = pixel.getBiome();
        out.writeBoolean(biome != -1);
        if (biome != -1) {
            if (biome < 255) {
                out.write(pixel.getBiome());
            } else {
                out.write(255);
                out.writeInt(biome);
            }
        }
    }

    public void loadPixel(Pixel pixel, DataInputStream in, int overlays) throws IOException {
        pixel.setState(in.readInt());
        overlayBuilder.startBuilding();
        for (int i = 0; i < overlays; i++) {
            loadOverlay(in);
        }
        overlayBuilder.finishBuilding(pixel);
        int biome = -1;
        if (in.readBoolean()) {
            int first = in.read();
            if (first < 255) {
                biome = first;
            } else {
                biome = in.readInt();
            }
        }
        pixel.setBiome(biome);
    }

    private void saveOverlay(Overlay overlay, DataOutputStream out) throws IOException {
        out.writeInt(overlay.getState());
        out.writeInt(3);
    }

    private void loadOverlay(DataInputStream in) throws IOException {
        int state = in.readInt();
        int opacity = in.readInt() - 3;
        overlayBuilder.build(state, opacity);
    }

    public static class Pixel {

        public int state;
        public int biome = -1;
        public int overlay;

        public int getState() {
            return state;
        }

        public void setState(int state) {
            this.state = state;
        }

        public int getBiome() {
            return biome;
        }

        public void setBiome(int biome) {
            this.biome = biome;
        }

    }

    public static class Overlay {

        private final int state;

        public Overlay(int state) {
            this.state = state;
        }

        public int getState() {
            return state;
        }

    }

    public static class Builder {

        private int state;

        public void startBuilding() {
            state = 0;
        }

        public void build(int state, int opacity) {
            this.state = state + opacity;
        }

        public void finishBuilding(Pixel pixel) {
            pixel.overlay = state;
        }

    }

}
