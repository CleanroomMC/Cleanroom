/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.unify;

import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;

import org.jspecify.annotations.Nullable;

import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;

/**
 * What unification put into other mods' objects, each with the original it took the place of. Unification only owns
 * the instances it put there. A slot that holds anything else belongs to the mods, so what it holds now is its
 * original, whether unification never changed the slot or another mod wrote to it since. Instances are kept weakly, so
 * one that a mod overwrote is forgotten.
 */
final class OriginalSnapshot {

    private final Obj2ObjMap<Object, Owned> owned = Obj2ObjMap.weakIdentity();
    // Given up after the pass, because several slots can hold one instance
    private final List<Object> replaced = new ArrayList<>();

    /**
     * What {@code current} took the place of, or {@code current} itself when unification didn't put it there or
     * another mod changed the stack since.
     */
    @Nullable
    Object original(@Nullable Object current) {
        Owned held = current == null ? null : owned.get(current);
        if (held == null) {
            return current;
        }
        if (current instanceof ItemStack stack && !ItemStack.areItemStacksEqual(stack, held.copy())) {
            // Given up for good, so a later change back to the same contents stays the mod's too
            replaced.add(current);
            return current;
        }
        return held.original();
    }

    /**
     * What a slot that holds {@code current} should hold. {@code main} returns its argument when the original stays.
     */
    @SuppressWarnings("unchecked")
    <T> @Nullable T swap(@Nullable T current, UnaryOperator<@Nullable T> main) {
        T original = (T) original(current);
        T next = main.apply(original);
        if (current != original
                && next != original
                && current instanceof ItemStack held
                && next instanceof ItemStack stack
                && ItemStack.areItemStacksEqual(held, stack)) {
            return current;
        }
        replaced(original, current, next);
        return next;
    }

    /**
     * Records that {@code next} took the place of {@code current}, itself the original or a stand-in for it.
     */
    void replaced(@Nullable Object original, @Nullable Object current, @Nullable Object next) {
        if (next != null && next != original) {
            owned.put(next, new Owned(original, next instanceof ItemStack stack ? stack.copy() : null));
        }
        if (current != null && current != original) {
            replaced.add(current);
        }
    }

    /**
     * Ends a pass over every slot, which gives up the instances it replaced.
     */
    void settle() {
        replaced.forEach(owned::remove);
        replaced.clear();
    }

    boolean isEmpty() {
        return owned.isEmpty();
    }

    /**
     * @param copy the stack as unification put it in, which tells when another mod changes it in place
     */
    private record Owned(@Nullable Object original, @Nullable ItemStack copy) { }

}
