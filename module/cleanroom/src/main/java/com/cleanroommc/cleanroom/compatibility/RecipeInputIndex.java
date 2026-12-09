/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.compatibility;

import com.cleanroommc.vectra.api.list.ints.IntList;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Recipes by the keys of their inputs, for machines that take inputs in any slot order. A lookup returns the recipes
 * that hold every key given, in the order they were added, and callers still match each one against their inputs.
 * <p>
 * Each key keeps the ascending ids of its recipes, so memory grows with the keys a recipe names, not with the orders
 * they can be put in.
 */
public final class RecipeInputIndex {

    private final Object empty;
    private final List<Object> recipes = new ArrayList<>();
    private final Obj2ObjMap<Object, IntList> postings = Obj2ObjMap.identity();

    /**
     * @param empty the key of an empty slot, skipped like {@code null}
     */
    public RecipeInputIndex(Object empty) {
        this.empty = empty;
    }

    private static boolean contains(IntList ascending, int id) {
        int low = 0;
        int high = ascending.size() - 1;
        while (low <= high) {
            int middle = (low + high) >>> 1;
            int value = ascending.get(middle);
            if (value < id) {
                low = middle + 1;
            } else if (value > id) {
                high = middle - 1;
            } else {
                return true;
            }
        }
        return false;
    }

    /**
     * Callers add every key of one recipe before the next recipe, so a recipe that is the last one added is the same
     * recipe.
     */
    public void add(Object recipe, Object first, Object second, Object third) {
        int id = recipes.size() - 1;
        if (id < 0 || recipes.get(id) != recipe) {
            recipes.add(recipe);
            id++;
        }
        post(first, id);
        post(second, id);
        post(third, id);
    }

    public List<Object> get(Object first, Object second, Object third) {
        IntList[] lists = new IntList[3];
        int count = 0;
        for (Object key : new Object[] { first, second, third }) {
            if (key == null || key == empty) {
                continue;
            }
            IntList ids = postings.get(key);
            if (ids == null) {
                return List.of();
            }
            lists[count++] = ids;
        }
        if (count == 0) {
            return List.of();
        }
        int smallest = 0;
        for (int i = 1; i < count; i++) {
            if (lists[i].size() < lists[smallest].size()) {
                smallest = i;
            }
        }
        IntList candidates = lists[smallest];
        List<Object> found = new ArrayList<>(count == 1 ? candidates.size() : 4);
        next:
        for (int i = 0; i < candidates.size(); i++) {
            int id = candidates.get(i);
            for (int j = 0; j < count; j++) {
                if (j != smallest && !contains(lists[j], id)) {
                    continue next;
                }
            }
            found.add(recipes.get(id));
        }
        return found;
    }

    public List<Object> all() {
        return Collections.unmodifiableList(recipes);
    }

    private void post(Object key, int id) {
        if (key == null || key == empty) {
            return;
        }
        IntList ids = postings.computeIfAbsent(key, _ -> IntList.create(4));
        if (ids.isEmpty() || ids.lastInt() != id) {
            ids.add(id);
        }
    }

}
