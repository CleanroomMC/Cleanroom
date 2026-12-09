/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.common.item;

import zone.rong.imaginebreaker.Index;

import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraftforge.common.capabilities.ICapabilityProvider;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/**
 * Tells which items build a stack's capabilities with the stack. An item's {@code initCapabilities} may write to the
 * stack, such as a default tag, and code that reads the tag expects it from the start.
 */
public final class StackCapabilities {

    private static final MethodHandles.Lookup LOOKUP = Index.get().trustedLookup();
    private static final MethodType INIT = MethodType.methodType(ICapabilityProvider.class, ItemStack.class,
            NBTTagCompound.class);
    private static final ClassValue<Boolean> EAGER = new ClassValue<>() {

        @Override
        protected Boolean computeValue(Class<?> type) {
            try {
                // Links this one method and never the class's others, which may name client classes on a server
                return LOOKUP.revealDirect(LOOKUP.findVirtual(type, "initCapabilities", INIT)).getDeclaringClass()
                        != Item.class;
            } catch (ReflectiveOperationException | LinkageError e) {
                return true;
            }
        }

    };

    private StackCapabilities() { }

    /**
     * Whether {@code item} has an {@code initCapabilities} other than {@link Item}'s.
     */
    public static boolean eager(Class<? extends Item> item) {
        return EAGER.get(item);
    }

}
