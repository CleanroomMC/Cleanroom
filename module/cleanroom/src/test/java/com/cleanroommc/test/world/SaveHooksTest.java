/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.test.world;

import com.cleanroommc.cleanroom.common.world.SaveHooks;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.nbt.NBTTagString;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.file.Files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

public class SaveHooksTest {

    private final EntityPlayer player = mock(EntityPlayer.class);

    @TempDir File dir;

    /**
     * A compound with {@code levels} compounds nested below it.
     */
    private static NBTTagCompound chain(int levels) {
        NBTTagCompound root = new NBTTagCompound();
        NBTTagCompound tag = root;
        for (int i = 0; i < levels; i++) {
            NBTTagCompound child = new NBTTagCompound();
            tag.setTag("c", child);
            tag = child;
        }
        return root;
    }

    private static NBTTagCompound item(String id, int slot) {
        NBTTagCompound item = new NBTTagCompound();
        item.setString("id", id);
        item.setByte("Count", (byte) 1);
        item.setByte("Slot", (byte) slot);
        return item;
    }

    private static NBTTagList list(NBTTagCompound... elements) {
        NBTTagList list = new NBTTagList();
        for (NBTTagCompound element : elements) {
            list.appendTag(element);
        }
        return list;
    }

    @Test
    void onlyTheInnermostItemAroundTheFaultIsCut() throws IOException {
        NBTTagList pages = new NBTTagList();
        pages.appendTag(new NBTTagString("x".repeat(70_000)));
        NBTTagCompound book = item("minecraft:written_book", 1);
        book.setTag("tag", new NBTTagCompound());
        book.getCompoundTag("tag").setTag("pages", pages);
        NBTTagCompound box = item("minecraft:white_shulker_box", 0);
        box.setTag("tag", new NBTTagCompound());
        box.getCompoundTag("tag").setTag("Items", list(item("minecraft:apple", 0), book));
        NBTTagCompound data = new NBTTagCompound();
        data.setTag("Inventory", list(box));
        NBTTagCompound live = box.copy();

        NBTTagList kept = savePlayer(data.copy())
                .getTagList("Inventory", 10)
                .getCompoundTagAt(0)
                .getCompoundTag("tag")
                .getTagList("Items", 10);
        assertThat(kept.getCompoundTagAt(0).getString("id")).isEqualTo("minecraft:apple");
        assertThat(kept.getCompoundTagAt(1).getKeySet()).containsExactlyInAnyOrder("Slot", "Count");

        savePlayer(data);
        assertThat(box).isEqualTo(live);
        assertThat(new File(dir, "removed").listFiles())
                .singleElement()
                .satisfies(copy -> assertThat(Files.readString(copy.toPath())).contains("minecraft:written_book"));
        verify(player, times(1)).sendMessage(any());
    }

    @Test
    void outsideItemsOnlyTheEntryOfOneModIsCut() throws IOException {
        NBTTagCompound persisted = new NBTTagCompound();
        persisted.setBoolean("kit", true);
        persisted.setTag("deep", chain(520));
        NBTTagCompound forgeData = new NBTTagCompound();
        forgeData.setTag("PlayerPersisted", persisted);
        forgeData.setTag("fine", chain(3));
        NBTTagCompound data = new NBTTagCompound();
        data.setTag("ForgeData", forgeData);

        NBTTagCompound saved = savePlayer(data).getCompoundTag("ForgeData");
        assertThat(saved.getKeySet()).containsExactlyInAnyOrder("PlayerPersisted", "fine");
        assertThat(saved.getCompoundTag("PlayerPersisted").getKeySet()).containsExactly("kit");
    }

    @Test
    void savedDataIsCutOnlyPastWhatLoads() throws IOException {
        File file = new File(dir, "data/x.dat");
        NBTTagCompound fits = new NBTTagCompound();
        fits.setTag("data", chain(511));
        fits.setString("text", "x".repeat(65_535));
        NBTTagCompound copy = fits.copy();
        SaveHooks.trimData(fits, file, "x");
        assertThat(fits).isEqualTo(copy);

        NBTTagCompound deep = new NBTTagCompound();
        deep.setTag("data", chain(512));
        SaveHooks.trimData(deep, file, "x");
        assertThat(deep.getTag("data")).isEqualTo(chain(511));
        Files.createDirectories(file.getParentFile().toPath());
        CompressedStreamTools.safeWrite(deep, file);
        assertThat(CompressedStreamTools.read(file)).isEqualTo(deep);
    }

    @Test
    void differentPartsWithEqualHashesEachKeepACopy() {
        File file = new File(dir, "data/x.dat");
        String text = "x".repeat(70_000);
        for (String end : new String[] { "Aa", "BB", "BB" }) {
            NBTTagCompound data = new NBTTagCompound();
            data.setString("text", text + end);
            SaveHooks.trimData(data, file, "x");
        }
        assertThat(new File(dir, "removed").listFiles()).hasSize(2);
    }

    private NBTTagCompound savePlayer(NBTTagCompound data) throws IOException {
        File target = new File(dir, "playerdata/p.dat");
        Files.createDirectories(target.getParentFile().toPath());
        SaveHooks.writePlayer(data, new File(dir, "playerdata/p.dat.tmp"), target, player);
        return CompressedStreamTools.readCompressed(new FileInputStream(target));
    }

}
