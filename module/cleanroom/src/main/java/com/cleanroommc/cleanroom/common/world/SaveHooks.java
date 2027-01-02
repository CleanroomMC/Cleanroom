/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.common.world;

import com.cleanroommc.cleanroom.util.AtomicFiles;
import com.cleanroommc.cleanroom.util.CleanroomLog;

import com.google.common.hash.Hashing;
import org.jspecify.annotations.Nullable;

import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTBase;
import net.minecraft.nbt.NBTPrimitive;
import net.minecraft.nbt.NBTTagByte;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.nbt.NBTTagString;
import net.minecraft.util.text.TextComponentTranslation;
import net.minecraftforge.common.util.Constants;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Keeps every save loadable. A tag that nests too deep writes fine and fails to read back, and a string or name longer
 * than {@code writeUTF} takes fails the write. Keeping the previous file instead would undo what happened since and give
 * back items that have moved elsewhere. The part that cannot be saved is cut out and copied to a {@code removed}
 * directory for an operator.
 */
public final class SaveHooks {

    // See: NBTTagCompound.read and NBTTagList.read
    private static final int MAX_DEPTH = 512;
    // See: DataOutputStream.writeUTF
    private static final int MAX_STRING_BYTES = 65535;
    // Copies kept for each player, chunk or saved data, so that no one can fill the disk
    private static final int MAX_COPIES = 16;
    // Compounds whose entries each belong to one capability or mod
    private static final Set<String> MOD_DATA = Set.of("ForgeCaps", "ForgeData", EntityPlayer.PERSISTED_NBT_TAG);
    private static final NBTBase REMOVE = new NBTTagByte((byte) 0);

    private SaveHooks() { }

    /**
     * Called by {@code SaveHandler.writePlayerData} in place of its write.
     * Tells the player when something of theirs is newly cut.
     */
    public static void writePlayer(NBTTagCompound data, File temporary, File target, EntityPlayer player)
            throws IOException {
        boolean cut = trim(data, target.getParentFile().getParentFile(), target.getName().replace(".dat", ""));
        try (FileOutputStream out = new FileOutputStream(temporary)) {
            CompressedStreamTools.writeCompressed(data, out);
        }
        AtomicFiles.move(temporary.toPath(), target.toPath());
        if (cut) {
            player.sendMessage(new TextComponentTranslation("cleanroom.save.cut"));
        }
    }

    /**
     * Called by {@code SaveHandler.saveWorldInfoWithPlayer} before it writes, with the singleplayer host in it.
     */
    public static void trimLevel(NBTTagCompound level, File world) {
        trim(level, world, "level");
    }

    /**
     * Called by {@code MapStorage.saveData} before it writes.
     */
    public static void trimData(NBTTagCompound data, File file, String name) {
        trim(data, file.getParentFile().getParentFile(), name);
    }

    /**
     * Cuts out of {@code root} what cannot be saved. Only {@code root} itself is changed, the tags below it may belong
     * to live objects and are copied.
     *
     * @return whether a copy of a cut part was written for the first time
     */
    static boolean trim(NBTTagCompound root, File directory, String owner) {
        if (savable(root, 0)) {
            return false;
        }
        List<NBTTagCompound> pieces = new ArrayList<>();
        NBTTagCompound trimmed = (NBTTagCompound) cut("", root, 0, false, false, pieces);
        for (String key : List.copyOf(root.getKeySet())) {
            if (trimmed.hasKey(key)) {
                root.setTag(key, trimmed.getTag(key));
            } else {
                root.removeTag(key);
            }
        }
        boolean copied = false;
        for (NBTTagCompound piece : pieces) {
            copied |= setAside(piece, new File(directory, "removed"), owner);
        }
        return copied;
    }

    private static boolean savable(NBTBase tag, int depth) {
        if (tag instanceof NBTTagCompound compound) {
            if (depth > MAX_DEPTH) {
                return false;
            }
            for (String key : compound.getKeySet()) {
                if (tooLong(key) || !savable(compound.getTag(key), depth + 1)) {
                    return false;
                }
            }
        } else if (tag instanceof NBTTagList list) {
            if (depth > MAX_DEPTH) {
                return false;
            }
            for (int i = 0; i < list.tagCount(); i++) {
                if (!savable(list.get(i), depth + 1)) {
                    return false;
                }
            }
        } else if (tag instanceof NBTTagString string) {
            return !tooLong(string.getString());
        }
        return true;
    }

    private static boolean tooLong(String text) {
        // No char takes more than three bytes
        if (text.length() <= MAX_STRING_BYTES / 3) {
            return false;
        }
        long bytes = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            bytes += c >= 1 && c <= 0x7F ? 1 : c <= 0x7FF ? 2 : 3;
        }
        return bytes > MAX_STRING_BYTES;
    }

    /**
     * @param name   the tag's key, or its list's key
     * @param held   whether the tag sits in an item or mod entry that can be cut as a whole
     * @param inItem whether the tag sits in an item
     * @return the tag, a copy of it without what cannot be saved, or {@code null} when it has to be cut as a whole
     */
    private static @Nullable NBTBase cut(String name, NBTBase tag, int depth, boolean held, boolean inItem,
            List<NBTTagCompound> pieces) {
        if (tag instanceof NBTTagString string) {
            return tooLong(string.getString()) ? null : tag;
        }
        if (tag instanceof NBTTagList list) {
            if (depth > MAX_DEPTH) {
                return null;
            }
            NBTTagList copy = null;
            int removed = 0;
            for (int i = 0; i < list.tagCount(); i++) {
                NBTBase child = list.get(i);
                NBTBase kept = keep(name, child, depth + 1, held, inItem, false, pieces);
                if (kept == null) {
                    return null;
                }
                if (kept == child) {
                    continue;
                }
                if (copy == null) {
                    copy = new NBTTagList();
                    for (NBTBase element : list) {
                        copy.appendTag(element);
                    }
                }
                if (kept == REMOVE) {
                    copy.removeTag(i - removed++);
                } else {
                    copy.set(i - removed, kept);
                }
            }
            return copy == null ? list : copy;
        }
        if (tag instanceof NBTTagCompound compound) {
            if (depth > MAX_DEPTH) {
                return null;
            }
            boolean modData = !inItem && MOD_DATA.contains(name);
            NBTTagCompound copy = null;
            for (String key : compound.getKeySet()) {
                NBTBase child = compound.getTag(key);
                NBTBase kept = keep(key, child, depth + 1, held, inItem, modData, pieces);
                if (kept == null) {
                    return null;
                }
                if (kept == child) {
                    continue;
                }
                if (copy == null) {
                    copy = new NBTTagCompound();
                    for (String other : compound.getKeySet()) {
                        copy.setTag(other, compound.getTag(other));
                    }
                }
                if (kept == REMOVE) {
                    copy.removeTag(key);
                } else {
                    copy.setTag(key, kept);
                }
            }
            return copy == null ? compound : copy;
        }
        return tag;
    }

    /**
     * Decides what takes a child's place. The innermost item stack around the fault is cut. Outside any item it is the
     * innermost entry of one capability or mod, and outside those only the tag at fault.
     *
     * @return the child or its replacement, {@link #REMOVE}, or {@code null} to cut what holds the child
     */
    private static @Nullable NBTBase keep(String name, NBTBase child, int depth, boolean held, boolean inItem,
            boolean modEntry, List<NBTTagCompound> pieces) {
        boolean longName = tooLong(name);
        // An emptied item past the depth limit would still not load
        boolean item = depth <= MAX_DEPTH
                && child instanceof NBTTagCompound stack
                && stack.hasKey("id", Constants.NBT.TAG_STRING)
                && stack.hasKey("Count", Constants.NBT.TAG_BYTE);
        boolean whole = item || modEntry;
        int found = pieces.size();
        NBTBase kept = longName ? null : cut(name, child, depth, held || whole, inItem || item, pieces);
        if (kept != null || held && !whole) {
            return kept;
        }
        // The parts found inside go with this one
        pieces.subList(found, pieces.size()).clear();
        NBTTagCompound piece = new NBTTagCompound();
        piece.setTag(name, child);
        pieces.add(piece);
        if (longName) {
            return REMOVE;
        }
        if (item) {
            // The numbers stay, so that a mod's slot index still puts the empty stack where the item was
            NBTTagCompound stack = (NBTTagCompound) child;
            NBTTagCompound empty = new NBTTagCompound();
            for (String key : stack.getKeySet()) {
                if (stack.getTag(key) instanceof NBTPrimitive number && !tooLong(key)) {
                    empty.setTag(key, number);
                }
            }
            return empty;
        }
        return child instanceof NBTTagString ? new NBTTagString("") : REMOVE;
    }

    /**
     * @return whether the piece was written now
     */
    private static boolean setAside(NBTTagCompound piece, File directory, String owner) {
        try {
            // Text has no limit on depth or string length
            String text = piece.toString();
            File file = new File(directory, owner + "." + Hashing.sha256().hashUnencodedChars(text) + ".snbt");
            if (file.exists()) {
                return false;
            }
            String[] copies = directory.list((_, name) -> name.startsWith(owner + "."));
            if (copies != null && copies.length >= MAX_COPIES) {
                CleanroomLog.chunkStorage()
                        .error("Cut a part of {} that cannot be saved, without a copy as {} holds {} already", owner,
                                directory, copies.length);
                return false;
            }
            Files.createDirectories(directory.toPath());
            Files.writeString(file.toPath(), text);
            CleanroomLog.chunkStorage().error("Cut a part of {} that cannot be saved, a copy is at {}", owner, file);
            return true;
        } catch (IOException | StackOverflowError e) {
            // Printing recurses through the whole piece, and the save has to go on
            CleanroomLog.chunkStorage()
                    .error("Cut a part of {} that cannot be saved, and could not copy it to {}", owner, directory, e);
            return false;
        }
    }

}
