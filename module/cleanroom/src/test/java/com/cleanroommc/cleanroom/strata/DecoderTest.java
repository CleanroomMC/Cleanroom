/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata;

import org.junit.jupiter.api.Test;

import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.ResourceLocation;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIOException;

class DecoderTest {

    private static final ResourceLocation ID = new ResourceLocation("ns:a");
    private static final String BOM = "\uFEFF";

    private static byte[] nbt(Consumer<NBTTagCompound> fill) throws IOException {
        NBTTagCompound tag = new NBTTagCompound();
        fill.accept(tag);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        CompressedStreamTools.write(tag, new DataOutputStream(out));
        return out.toByteArray();
    }

    @Test
    void textDropsOneBomAndSplitsEveryLineEnding() throws Exception {
        Decoder<List<String>> text = Decoder.text(".txt", lines -> lines);
        byte[] file = (BOM + BOM + "say a\r\nsay b\n\nsay c\r").getBytes(UTF_8);
        assertThat(text.decode(ID, file, null)).containsExactly(BOM + "say a", "say b", "", "say c");
        assertThat(text.decode(ID, new byte[0], null)).isEmpty();
    }

    @Test
    void nbtReadsPlainAndGzip() throws IOException {
        byte[] plain = nbt(tag -> tag.setInteger("i", 7));
        ByteArrayOutputStream gzip = new ByteArrayOutputStream();
        CompressedStreamTools.writeCompressed(Decoder.readNbt(plain), gzip);
        assertThat(Decoder.readNbt(gzip.toByteArray()).getInteger("i")).isEqualTo(7);
    }

    @Test
    void nbtRefusesWhatItCannotTrust() throws IOException {
        byte[] plain = nbt(tag -> tag.setInteger("i", 7));
        byte[] deep = nbt(root -> {
            for (int i = 0; i < 600; i++) {
                NBTTagCompound child = new NBTTagCompound();
                root.setTag("c", child);
                root = child;
            }
        });
        // A named root string, then an int array that declares two billion entries
        byte[] string = { 8, 0, 0, 0, 1, 'a' };
        byte[] array = { 10, 0, 0, 7, 0, 1, 'a', 127, -1, -1, -1 };
        for (byte[] bytes : List.of(new byte[0], Arrays.copyOf(plain, plain.length - 3), deep, string, array)) {
            assertThatIOException().isThrownBy(() -> Decoder.readNbt(bytes));
        }
    }

}
