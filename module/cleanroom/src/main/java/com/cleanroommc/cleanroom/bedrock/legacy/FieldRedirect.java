/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.bedrock.legacy;

import com.cleanroommc.cleanroom.util.Mapping;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.util.List;
import java.util.ListIterator;

/**
 * Sends each read of a class's holder field outside the bypass method through its getter, so a delegate can replace the holder.
 * The call has the read's stack effect, so max stack and frames don't change.
 *
 * @param target the class, as an internal name
 * @param type   the holder field's descriptor
 * @param holder the holder field's name
 * @param getter the name of the method that returns the holder
 * @param bypass the method that still reads the field
 */
record FieldRedirect(String target, String type, String holder, String getter, String bypass) {

    static final List<FieldRedirect> FORGE = List.of(new FieldRedirect("net/minecraft/item/ItemStack",
                    "Lnet/minecraft/item/Item;", Mapping.name("item", "field_151002_e"), Mapping.name("getItem",
                            "func_77973_b"),
                    "getItemRaw"),
            new FieldRedirect("net/minecraft/item/ItemBlock", "Lnet/minecraft/block/Block;", Mapping.name("block",
                            "field_150939_a"),
                    Mapping.name("getBlock", "func_179223_d"), "getBlockRaw"),
            // Forge adds this getBlock, so it has no SRG name
            new FieldRedirect("net/minecraft/item/ItemBlockSpecial", "Lnet/minecraft/block/Block;", Mapping.name(
                            "block", "field_150935_a"),
                    "getBlock", "getBlockRaw"),
            new FieldRedirect("net/minecraft/potion/PotionEffect", "Lnet/minecraft/potion/Potion;", Mapping.name(
                            "potion", "field_188420_b"),
                    Mapping.name("getPotion", "func_188419_a"), "getPotionRaw"));

    public void redirect(ClassNode classNode) {
        String getterDescriptor = "()" + type;
        if (classNode.fields.stream().noneMatch(field -> field.name.equals(holder) && field.desc.equals(type))) {
            throw new IllegalStateException("Error processing " + target + ", no holder field declared");
        }
        if (classNode.methods
                .stream()
                .noneMatch(method -> method.name.equals(getter) && method.desc.equals(getterDescriptor))) {
            throw new IllegalStateException("Error processing " + target + ", no getter found");
        }
        for (MethodNode method : classNode.methods) {
            if (method.name.equals(bypass)) {
                continue;
            }
            for (ListIterator<AbstractInsnNode> it = method.instructions.iterator(); it.hasNext();) {
                if (it.next() instanceof FieldInsnNode read
                        && read.getOpcode() == Opcodes.GETFIELD
                        && classNode.name.equals(read.owner)
                        && holder.equals(read.name)
                        && type.equals(read.desc)) {
                    it.remove();
                    it.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, classNode.name, getter, getterDescriptor, false));
                }
            }
        }
    }

}
