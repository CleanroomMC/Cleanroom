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

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.FaceBakery;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.client.renderer.vertex.VertexFormat;
import net.minecraft.client.renderer.vertex.VertexFormatElement;
import net.minecraft.client.renderer.vertex.VertexFormatElement.EnumType;
import net.minecraft.client.renderer.vertex.VertexFormatElement.EnumUsage;
import net.minecraft.util.EnumFacing;
import net.minecraftforge.client.model.ItemLayerModel;
import net.minecraftforge.client.model.pipeline.LightUtil;
import net.minecraftforge.client.model.pipeline.UnpackedBakedQuad;

import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.constantpool.MemberRefEntry;
import java.lang.classfile.constantpool.PoolEntry;
import java.lang.classfile.instruction.NewObjectInstruction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class QuadsTest {

    private static final String QUAD = "net/minecraft/client/renderer/block/model/BakedQuad";
    private static final Set<String> QUAD_MEMBERS = Set.of("<init>", "getVertexData", "hasTintIndex", "getTintIndex",
            "getFace", "getSprite", "getFormat", "shouldApplyDiffuseLighting", "pipe");
    private static final Map<String, Set<String>> STOCK = Map.of(QUAD, QUAD_MEMBERS,
            "net/minecraft/client/renderer/block/model/BakedQuadRetextured", QUAD_MEMBERS,
            "net/minecraftforge/client/model/pipeline/UnpackedBakedQuad", QUAD_MEMBERS,
            "net/minecraftforge/client/model/pipeline/UnpackedBakedQuad$Builder", Set.of("<init>", "getVertexFormat",
                    "setContractUVs", "setQuadTint", "setQuadOrientation", "setTexture", "setApplyDiffuseLighting",
                    "put", "build"));
    private static final TextureAtlasSprite SPRITE = new TextureAtlasSprite("test") { };

    private static BakedQuad quad(int seed, int tint) {
        int[] data = new int[28];
        data[0] = seed;
        return new BakedQuad(data, tint, EnumFacing.UP, SPRITE, true, DefaultVertexFormats.ITEM);
    }

    private static int[] row(int... alphas) {
        return Arrays.stream(alphas).map(alpha -> alpha << 24).toArray();
    }

    private static void assertSides(int width, int height, List<int[]> frames) {
        TextureAtlasSprite sprite = new TextureAtlasSprite("test") { };
        sprite.setIconWidth(width);
        sprite.setIconHeight(height);
        sprite.setFramesTextureData(frames.stream().map(pixels -> new int[][] { pixels }).toList());
        List<String> found = new ArrayList<>();
        SpriteEdges.forEach(sprite, (facing, u, v, size) -> found.add(facing + " " + u + " " + v + " " + size));
        assertThat(found).as("%dx%d", width, height).isEqualTo(sides(frames, width, height));
    }

    private static List<String> sides(List<int[]> frames, int width, int height) {
        boolean translucent = frames.stream()
                .flatMapToInt(Arrays::stream)
                .anyMatch(pixel -> pixel >>> 24 > 25 && pixel >>> 24 < 255);
        List<String> sides = new ArrayList<>();
        for (EnumFacing facing : List.of(EnumFacing.UP, EnumFacing.DOWN, EnumFacing.WEST, EnumFacing.EAST)) {
            boolean column = facing.getAxis() == EnumFacing.Axis.X;
            // The neighbour a face of this side looks at
            int du = facing == EnumFacing.WEST ? -1 : facing == EnumFacing.EAST ? 1 : 0;
            int dv = facing == EnumFacing.UP ? -1 : facing == EnumFacing.DOWN ? 1 : 0;
            int past = facing == EnumFacing.DOWN || facing == EnumFacing.EAST ? 1 : 0;
            boolean[] faces = new boolean[height * height + width];
            for (int[] pixels : frames) {
                for (int v = 0; v < height; v++) {
                    for (int u = 0; u < width; u++) {
                        faces[v * height + u] |= solid(pixels, width, height, u, v)
                                && !solid(pixels, width, height, u + du, v + dv);
                    }
                }
            }
            for (int line = 0; line < (column ? width : height); line++) {
                List<int[]> runs = new ArrayList<>();
                for (int at = 0; at < (column ? height : width); at++) {
                    if (faces[column ? at * height + line : line * height + at]) {
                        if (!runs.isEmpty() && (runs.getLast()[1] == at || !translucent)) {
                            runs.getLast()[1] = at + 1;
                        } else {
                            runs.add(new int[] { at, at + 1 });
                        }
                    }
                }
                for (int[] run : runs) {
                    sides.add(facing + " " + (column ? line + past : run[0]) + " " + (column ? run[0] : line + past)
                                    + " " + (run[1] - run[0]));
                }
            }
        }
        return sides;
    }

    private static boolean solid(int[] pixels, int width, int height, int u, int v) {
        return u >= 0 && u < width && v >= 0 && v < height && pixels[(height - 1 - v) * width + u] >>> 24 > 25;
    }

    @BeforeEach
    void enable() {
        System.setProperty("cleanroom.strata.quadPool", "true");
    }

    @AfterEach
    void close() {
        System.clearProperty("cleanroom.strata.quadPool");
        QuadPool.close();
    }

    @Test
    void anOpenPoolSharesEqualQuadsAndVertices() {
        QuadPool.open();
        BakedQuad first = QuadPool.intern(quad(1, -1));
        assertThat(QuadPool.intern(quad(1, -1))).isSameAs(first);
        BakedQuad tinted = QuadPool.intern(quad(1, 0));
        assertThat(tinted).isNotSameAs(first);
        assertThat(tinted.getVertexData()).isSameAs(first.getVertexData());
        assertThat(QuadPool.intern(quad(2, -1)).getVertexData()).isNotSameAs(first.getVertexData());
        assertThat(QuadPool.share(quad(1, -1).getVertexData())).isSameAs(first.getVertexData());
    }

    /**
     * Mods write to the vertices of quads, which reaches every model that shares them.
     */
    @Test
    void nothingIsSharedOutsideABakeOrUnlessAsked() {
        assertThat(QuadPool.intern(quad(1, -1))).isNotSameAs(QuadPool.intern(quad(1, -1)));
        System.clearProperty("cleanroom.strata.quadPool");
        QuadPool.open();
        assertThat(QuadPool.intern(quad(1, -1)).getVertexData()).isNotSameAs(QuadPool.intern(quad(1, -1))
                        .getVertexData());
    }

    @Test
    void theUnpackerReadsEveryFormatAsLightUtilDoes() {
        VertexFormat unaligned = new VertexFormat();
        EnumType[] types = EnumType.values();
        unaligned.addElement(new VertexFormatElement(0, EnumType.UBYTE, EnumUsage.PADDING, 1));
        for (int i = 0; i < types.length; i++) {
            unaligned.addElement(new VertexFormatElement(0, types[i], EnumUsage.GENERIC, i % 4 + 1));
        }
        Random random = new Random(1);
        for (VertexFormat format : List.of(DefaultVertexFormats.BLOCK, DefaultVertexFormats.ITEM,
                DefaultVertexFormats.OLDMODEL_POSITION_TEX_NORMAL, DefaultVertexFormats.POSITION_TEX_COLOR_NORMAL,
                unaligned)) {
            VertexUnpacker unpacker = new VertexUnpacker(format);
            for (int round = 0; round < 64; round++) {
                int[] data = random.ints(format.getSize() + 2).toArray();
                for (int i = 0; i < 4 * format.getElementCount(); i++) {
                    float[] expected = new float[4];
                    float[] actual = new float[4];
                    LightUtil.unpack(data, expected, format, i / format.getElementCount(),
                            i % format.getElementCount());
                    unpacker.unpack(data, actual, i / format.getElementCount(), i % format.getElementCount());
                    assertThat(actual).as("%s element %d", format, i).isEqualTo(expected);
                }
            }
        }
    }

    @Test
    void aPlainQuadKeepsWhatTheBuilderSet() {
        VertexFormat format = DefaultVertexFormats.ITEM;
        UnpackedBakedQuad.Builder builder = new UnpackedBakedQuad.Builder(format);
        builder.setQuadTint(3);
        builder.setQuadOrientation(EnumFacing.WEST);
        builder.setTexture(SPRITE);
        builder.setApplyDiffuseLighting(false);
        for (int i = 0; i < 4 * format.getElementCount(); i++) {
            builder.put(i % format.getElementCount(), i % 3 / 2F, i / 32F, i % 5 / 8F, 1);
        }
        UnpackedBakedQuad built = builder.build();
        BakedQuad plain = FaceBakery.plainQuad(built);
        assertThat(plain.getClass()).isEqualTo(BakedQuad.class);
        assertThat(plain.getVertexData()).isEqualTo(built.getVertexData()).isNotEqualTo(new int[format.getSize()]);
        assertThat(plain)
                .returns(3, BakedQuad::getTintIndex)
                .returns(EnumFacing.WEST, BakedQuad::getFace)
                .returns(SPRITE, BakedQuad::getSprite)
                .returns(false, BakedQuad::shouldApplyDiffuseLighting)
                .returns(format, BakedQuad::getFormat);
    }

    @Test
    void itemSidesFollowTheSpriteEdgesInEveryFrame() {
        // Translucency in an early frame only, an alpha too faint to draw, and a line with empty words
        assertSides(3, 1, List.of(row(128, 0, 128), row(255, 0, 255)));
        assertSides(3, 1, List.of(row(255, 10, 255)));
        int[] dots = new int[200 * 200];
        dots[0] = dots[199] = 0xFF000000;
        assertSides(200, 200, List.of(dots));
        int[][] sizes = { { 1, 1 }, { 16, 16 }, { 3, 70 }, { 130, 130 }, { 70, 16 } };
        int[] alphas = { 0, 25, 26, 254, 255 };
        Random random = new Random(1);
        for (int round = 0; round < 200; round++) {
            int width = sizes[round % sizes.length][0];
            int height = sizes[round % sizes.length][1];
            // A sprite without translucent pixels gets one face across the gaps of each line
            boolean translucent = random.nextBoolean();
            List<int[]> frames = Stream.generate(() -> random.ints(width * height, 0, alphas.length)
                    .map(i -> alphas[translucent ? i : i < 2 ? 0 : 4] << 24)
                    .toArray())
                    .limit(1 + round % 3)
                    .toList();
            assertSides(width, height, frames);
        }
    }

    /**
     * Mods replace the quad classes with their own, so the game may only link members Forge has, and one place builds
     * the plain quad.
     */
    @Test
    void theGameUsesQuadsOnlyThroughStockMembers() throws Exception {
        Set<String> builders = new TreeSet<>();
        Set<String> added = new TreeSet<>();
        Path classes = Path.of(ItemLayerModel.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        try (Stream<Path> files = Files.walk(classes)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".class")).toList()) {
                byte[] bytes = Files.readAllBytes(file);
                if (!new String(bytes, StandardCharsets.ISO_8859_1).contains("BakedQuad")) {
                    continue;
                }
                ClassModel model = ClassFile.of().parse(bytes);
                String owner = model.thisClass().asInternalName();
                if (model.methods()
                        .stream()
                        .flatMap(method -> method.code().stream())
                        .flatMap(code -> code.elementStream())
                        .anyMatch(element -> element instanceof NewObjectInstruction made
                                && made.className().asInternalName().equals(QUAD))) {
                    builders.add(owner);
                }
                for (PoolEntry entry : model.constantPool()) {
                    if (entry instanceof MemberRefEntry member && !STOCK.containsKey(owner)) {
                        Set<String> stock = STOCK.get(member.owner().asInternalName());
                        if (stock != null && !stock.contains(member.name().stringValue())) {
                            added.add(owner + " " + member.name().stringValue());
                        }
                    }
                }
            }
        }
        assertThat(builders).containsExactly("net/minecraft/client/renderer/block/model/FaceBakery");
        assertThat(added).isEmpty();
    }

}
