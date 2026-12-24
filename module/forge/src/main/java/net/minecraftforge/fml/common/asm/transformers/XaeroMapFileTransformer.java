/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package net.minecraftforge.fml.common.asm.transformers;

import com.cleanroommc.util.CleanroomLog;

import net.minecraft.launchwrapper.IClassTransformer;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * Xaero's World Map writes raw block state and biome ids into its map files. Those ids change with the installed
 * mods, so this routes them through {@code PersistentIds} on the way to and from the file.
 *
 * <p>All or nothing: if any of the places is not where 1.39 to 1.47 have it, the class is left alone. Half of the
 * conversion would garble the files.</p>
 */
public class XaeroMapFileTransformer implements IClassTransformer {

    private static final String TARGET = "xaero.map.file.MapSaveLoad";
    private static final String OWNER = "net/minecraftforge/registries/PersistentIds";

    @Override
    public byte[] transform(String name, String transformedName, byte[] bytes) {
        return bytes == null || !TARGET.equals(transformedName) ? bytes : convert(bytes);
    }

    static byte[] convert(byte[] bytes) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        int saves = 0;
        int loads = 0;
        for (MethodNode method : node.methods) {
            switch (method.name) {
                case "savePixel", "saveOverlay" -> saves += convertSave(method);
                case "loadPixel", "loadOverlay" -> loads += convertLoad(method);
                default -> { }
            }
        }
        // Saves: the pixel's state, its biome (read twice), the overlay's state. Loads: both states, and the biome
        // from a byte or an int
        if (saves != 4 || loads != 4) {
            CleanroomLog.get().warn(
                "Xaero's World Map saves its map in a way Cleanroom does not know ({} and {} places); its maps of " +
                    "servers may show wrong blocks after mods change", saves, loads
            );
            return bytes;
        }
        ClassWriter writer = new ClassWriter(0);
        node.accept(writer);
        return writer.toByteArray();
    }

    private static int convertSave(MethodNode method) {
        int found = 0;
        for (AbstractInsnNode insn : method.instructions.toArray()) {
            if (isCall(insn, "getState", "()I")) {
                method.instructions.insert(insn, hook("saveState"));
                found++;
            } else if (isCall(insn, "getBiome", "()I")) {
                method.instructions.insert(insn, hook("saveBiome"));
                found++;
            }
        }
        return found;
    }

    private static int convertLoad(MethodNode method) {
        int found = 0;
        int state = -1;
        int biome = -1;
        for (AbstractInsnNode insn : method.instructions.toArray()) {
            if (isCall(insn, "setState", "(I)V") && isCall(real(insn, false), "readInt", "()I")) {
                method.instructions.insertBefore(insn, hook("loadState"));
                found++;
            } else if (isCall(insn, "setBiome", "(I)V") && real(insn, false) instanceof VarInsnNode load) {
                biome = load.var;
            } else if (insn instanceof FieldInsnNode field && field.name.equals("overlayBuilder") &&
                real(insn, true) instanceof VarInsnNode load && load.getOpcode() == Opcodes.ILOAD) {
                state = load.var;
            }
        }
        for (AbstractInsnNode insn : method.instructions.toArray()) {
            if (!(insn instanceof VarInsnNode store) || store.getOpcode() != Opcodes.ISTORE) {
                continue;
            }
            AbstractInsnNode value = real(insn, false);
            boolean read = isCall(value, "readInt", "()I");
            if (store.var == state && read) {
                method.instructions.insertBefore(insn, hook("loadState"));
                found++;
            } else if (store.var == biome && (read || value.getOpcode() == Opcodes.ILOAD)) {
                method.instructions.insertBefore(insn, hook("loadBiome"));
                found++;
            }
        }
        return found;
    }

    private static MethodInsnNode hook(String name) {
        return new MethodInsnNode(Opcodes.INVOKESTATIC, OWNER, name, "(I)I", false);
    }

    private static boolean isCall(AbstractInsnNode insn, String name, String desc) {
        return insn instanceof MethodInsnNode call && call.name.equals(name) && call.desc.equals(desc);
    }

    /* The neighbouring instruction, past labels, lines and frames. */
    private static AbstractInsnNode real(AbstractInsnNode insn, boolean forward) {
        AbstractInsnNode next = insn;
        do {
            next = forward ? next.getNext() : next.getPrevious();
        } while (next != null && next.getOpcode() < 0);
        return next;
    }

}
