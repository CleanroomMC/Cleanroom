/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package net.minecraftforge.registries;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.world.biome.Biome;
import net.minecraftforge.fml.common.asm.transformers.XaeroMapFileTransformer;
import net.minecraftforge.fml.common.registry.ForgeTestRunner;
import net.minecraftforge.fml.common.registry.MinecraftTestHarness;
import testmods.xaeromap.MapFileFixture;
import testmods.xaeromap.MapFileFixture.Pixel;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.InputStream;

import static org.assertj.core.api.Assertions.assertThat;

/** {@link XaeroMapFileTransformer} on a class that saves pixels the way Xaero's World Map does. */
@ForgeTestRunner.Isolated
public class XaeroMapFileTransformerTest {

    private static final String TARGET = "xaero.map.file.MapSaveLoad";

    @BeforeAll
    public static void setup() {
        MinecraftTestHarness.bootstrap();
        GameData.freezeData();
    }

    private static byte[] bytes(Class<?> type) throws Exception {
        try (InputStream in = type.getResourceAsStream("/" + type.getName().replace('.', '/') + ".class")) {
            return in.readAllBytes();
        }
    }

    private static Class<?> transformed() throws Exception {
        byte[] bytes = new XaeroMapFileTransformer().transform(TARGET, TARGET, bytes(MapFileFixture.class));
        return new ClassLoader(XaeroMapFileTransformerTest.class.getClassLoader()) {

            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                return name.equals(MapFileFixture.class.getName())
                    ? defineClass(name, bytes, 0, bytes.length)
                    : super.loadClass(name, resolve);
            }

        }.loadClass(MapFileFixture.class.getName());
    }

    private static byte[] save(Class<?> type, Pixel pixel) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        type.getMethod("savePixel", Pixel.class, DataOutputStream.class)
            .invoke(type.getConstructor().newInstance(), pixel, new DataOutputStream(out));
        return out.toByteArray();
    }

    private static Pixel load(Class<?> type, byte[] saved) throws Exception {
        Pixel pixel = new Pixel();
        type.getMethod("loadPixel", Pixel.class, DataInputStream.class, int.class).invoke(
            type.getConstructor().newInstance(), pixel, new DataInputStream(new ByteArrayInputStream(saved)), 1
        );
        return pixel;
    }

    @Test
    public void mapsStayRightWhenModsChange() throws Exception {
        IBlockState ground = PersistentIdsTest.install("map_ground").getDefaultState();
        IBlockState glass = PersistentIdsTest.install("map_glass").getDefaultState();
        Biome biome = PersistentIdsTest.installBiome("map_biome");
        Pixel pixel = new Pixel();
        pixel.state = Block.getStateId(ground);
        pixel.overlay = Block.getStateId(glass);
        pixel.biome = Biome.getIdForBiome(biome);
        Class<?> patched = transformed();
        byte[] saved = save(patched, pixel);
        byte[] raw = save(MapFileFixture.class, pixel);
        PersistentIdsTest.install("a_new_mod");
        PersistentIdsTest.installBiome("a_new_biome");

        Pixel loaded = load(patched, saved);
        assertThat(Block.getStateById(loaded.state)).isSameAs(ground);
        assertThat(Block.getStateById(loaded.overlay)).isSameAs(glass);
        assertThat(Biome.getBiome(loaded.biome)).isSameAs(biome);
        assertThat(save(patched, loaded)).isEqualTo(saved);
        // Without the transformer the same file shows another block
        assertThat(Block.getStateById(load(MapFileFixture.class, raw).state)).isNotSameAs(ground);
    }

    @Test
    public void otherClassesAndUnknownVersionsAreLeftAlone() throws Exception {
        byte[] fixture = bytes(MapFileFixture.class);
        assertThat(new XaeroMapFileTransformer().transform("a.B", "a.B", fixture)).isSameAs(fixture);
        byte[] unknown = bytes(Pixel.class);
        assertThat(new XaeroMapFileTransformer().transform(TARGET, TARGET, unknown)).isSameAs(unknown);
    }

}
