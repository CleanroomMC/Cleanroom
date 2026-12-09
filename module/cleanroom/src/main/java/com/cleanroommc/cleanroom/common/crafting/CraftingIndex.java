/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.common.crafting;

import com.cleanroommc.cleanroom.label.Labels;
import com.cleanroommc.cleanroom.util.Mapping;
import com.cleanroommc.vectra.api.list.ints.IntList;
import com.cleanroommc.vectra.api.list.longs.LongList;
import com.cleanroommc.vectra.api.map.ints.Int2IntMap;
import com.cleanroommc.vectra.api.map.ints.Int2ObjMap;
import com.cleanroommc.vectra.api.map.longs.Long2IntMap;
import com.cleanroommc.vectra.api.map.longs.Long2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2IntMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import zone.rong.imaginebreaker.Index;

import org.jspecify.annotations.Nullable;

import net.minecraft.inventory.InventoryCrafting;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.IRecipe;
import net.minecraft.item.crafting.Ingredient;
import net.minecraft.item.crafting.RecipesMapExtending;
import net.minecraft.item.crafting.ShapedRecipes;
import net.minecraft.item.crafting.ShapelessRecipes;
import net.minecraft.world.World;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Arrays;
import java.util.Collection;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;

/**
 * Finds the recipes a crafting grid could match, in the order of the recipes it was built from.
 * A lookup tries a handful of recipes rather than all with {@link IRecipe#matches} still deciding each one.
 * <p>
 * One index serves grids of every size. A shaped recipe is filed under the box its item cells span.
 * A grid is read by the box its stacks span; a 2x2 recipe is a candidate at any position in a larger grid.
 * Each cell of the box is keyed by item and meta, and a lookup reads the cell with the fewest recipes.
 * A shapeless recipe is filed under its input count and every item its inputs accept.
 * <p>
 * Recipes it can't describe are tried on every lookup.
 * It describes {@code ShapedRecipes}, {@code ShapelessRecipes}, {@link PatternRecipe}s
 * and subclasses that inherit their {@code matches}.
 * <p>
 * The index is immutable, any thread can read it.
 */
public final class CraftingIndex {

    // A key packs [slot 19 bits][item ordinal 28 bits][meta 17 bits]
    private static final int ITEM_SHIFT = 17;
    private static final int SLOT_SHIFT = 45;
    private static final int MAX_SLOTS = 1 << 19;
    private static final int WILD = 1 << 16;
    // Item ordinals of an empty slot and of an item no recipe names
    private static final int EMPTY = 0;
    private static final int UNSEEN = -1;
    private static final int[] NONE = {};
    private static final MethodHandles.Lookup LOOKUP = Index.get().trustedLookup();
    private static final MethodType MATCHES = MethodType.methodType(boolean.class, InventoryCrafting.class,
            World.class);
    private static final String MATCHES_NAME = Mapping.name("matches", "func_77569_a");
    private static final MethodType CHECK_MATCH = MethodType.methodType(boolean.class, InventoryCrafting.class,
            int.class, int.class, boolean.class);
    private static final MethodType PATTERN = MethodType.methodType(CraftingPattern.class);
    private static final MethodType APPLY = MethodType.methodType(boolean.class, ItemStack.class);
    private static final MethodType KEYS = MethodType.methodType(boolean.class, KeyedIngredient.Keys.class);
    private static final MethodType PACKED = MethodType.methodType(it.unimi.dsi.fastutil.ints.IntList.class);
    // A simple shapeless recipe matches by these ids rather than apply
    private static final String PACKED_NAME = Mapping.name("getValidItemStacksPacked", "func_194139_b");
    private static final ClassValue<Boolean> PATTERNS = new ClassValue<>() {

        @Override
        protected Boolean computeValue(Class<?> type) {
            Class<?> describer = declarer(type, "pattern", PATTERN);
            // ShapedOreRecipe's matches hands each placement to checkMatch, which subclasses can override
            return describer != null
                    && decides(type, describer, MATCHES_NAME, MATCHES)
                    && decides(type, describer, "checkMatch", CHECK_MATCH);
        }

    };
    private static final ClassValue<Boolean> VANILLA = new ClassValue<>() {

        @Override
        protected Boolean computeValue(Class<?> type) {
            Class<?> decider = declarer(type, MATCHES_NAME, MATCHES);
            // RecipesMapExtending checks the map only after ShapedRecipes' match passed
            return decider == ShapedRecipes.class
                    || decider == ShapelessRecipes.class
                    || decider == RecipesMapExtending.class;
        }

    };
    private static final ClassValue<Boolean> INGREDIENTS = new ClassValue<>() {

        @Override
        protected Boolean computeValue(Class<?> type) {
            Class<?> describer = declarer(type, "keys", KEYS);
            return describer != null
                    && decides(type, describer, "apply", APPLY)
                    && decides(type, describer, PACKED_NAME, PACKED);
        }

    };

    private final IRecipe[] recipes;
    private final Obj2IntMap<Item> items;
    private final Long2ObjMap<int[]> postings;
    /**
     * By slot, the recipes whose ingredient there accepts any non-empty stack.
     */
    private final int[][] any;
    /**
     * By box width and height less one, the first slot of that box, or -1 when no shaped recipe spans it.
     */
    private final int[][] boxes;
    /**
     * By shapeless input count, its slot, or -1. Count zero also holds every recipe only an empty grid matches.
     */
    private final int[] counts;
    private final int[] scanned;

    private CraftingIndex(IRecipe[] recipes, Obj2IntMap<Item> items, Long2ObjMap<int[]> postings, int[][] any,
            int[][] boxes, int[] counts, int[] scanned) {
        this.recipes = recipes;
        this.items = items;
        this.postings = postings;
        this.any = any;
        this.boxes = boxes;
        this.counts = counts;
        this.scanned = scanned;
    }

    /**
     * @param recipes in the order lookups try them
     */
    public static CraftingIndex of(Collection<? extends IRecipe> recipes) {
        IRecipe[] all = recipes.toArray(new IRecipe[0]);
        Builder builder = new Builder();
        for (int ordinal = 0; ordinal < all.length; ordinal++) {
            builder.add(ordinal, all[ordinal]);
        }
        return builder.build(all);
    }

    /**
     * Reports what {@code ingredient} accepts through {@link KeyedIngredient}, for an ingredient made of others.
     *
     * @return false when {@code ingredient} can't name what it accepts
     */
    public static boolean keys(Ingredient ingredient, KeyedIngredient.Keys keys) {
        return ingredient == Ingredient.EMPTY || INGREDIENTS.get(ingredient.getClass()) && ingredient.keys(keys);
    }

    /**
     * The class declaring {@code type}'s {@code matches}, or null when it can't be linked.
     */
    public static @Nullable Class<?> matchesDeclarer(Class<?> type) {
        return declarer(type, MATCHES_NAME, MATCHES);
    }

    /**
     * The class declaring {@code type}'s {@code apply(ItemStack)}, or null when it can't be linked.
     */
    public static @Nullable Class<?> applyDeclarer(Class<?> type) {
        return declarer(type, "apply", APPLY);
    }

    private static @Nullable CraftingPattern pattern(IRecipe recipe) {
        if (recipe instanceof PatternRecipe described) {
            return PATTERNS.get(recipe.getClass()) ? described.pattern() : null;
        }
        if (recipe instanceof ShapedRecipes shaped && VANILLA.get(recipe.getClass())) {
            return new CraftingPattern.Shaped(shaped.recipeWidth, shaped.recipeHeight, shaped.recipeItems, true);
        }
        if (recipe instanceof ShapelessRecipes shapeless && VANILLA.get(recipe.getClass())) {
            return new CraftingPattern.Shapeless(shapeless.recipeItems);
        }
        return null;
    }

    /**
     * Whether the method that decides a match, when {@code type} has it, sits in {@code describer} or above it.
     */
    private static boolean decides(Class<?> type, Class<?> describer, String name, MethodType signature) {
        Class<?> decider = declarer(type, name, signature);
        return decider == null || decider.isAssignableFrom(describer);
    }

    /**
     * Resolves through the method handle, which links only this one method and never the class's other signatures,
     * some of which may name client classes on a server.
     */
    private static @Nullable Class<?> declarer(Class<?> type, String name, MethodType signature) {
        try {
            return LOOKUP.revealDirect(LOOKUP.findVirtual(type, name, signature)).getDeclaringClass();
        } catch (ReflectiveOperationException | LinkageError e) {
            return null;
        }
    }

    /**
     * {@code RecipeItemHelper} ignores the meta of an item without subtypes and keeps the low 16 bits of the rest.
     */
    private static int meta(Item item, int meta) {
        return meta == Labels.WILDCARD || !item.getHasSubtypes() ? WILD : meta & 0xFFFF;
    }

    private static long key(int slot, int ordinal, int meta) {
        return (long) slot << SLOT_SHIFT | (long) ordinal << ITEM_SHIFT | meta;
    }

    private static int length(int @Nullable [] list) {
        return list == null ? 0 : list.length;
    }

    /**
     * The recipes that could match {@code grid}, in this index's order. It reads the grid now, so iterate it before
     * the grid changes.
     */
    public Iterable<IRecipe> candidates(InventoryCrafting grid) {
        return collect(grid);
    }

    /**
     * The first recipe that matches, as {@code CraftingManager.findMatchingRecipe} finds it.
     */
    public @Nullable IRecipe find(InventoryCrafting grid, World world) {
        int width = grid.getWidth();
        int height = grid.getHeight();
        int[] ordinals = null;
        int[] metas = null;
        // The box around the stacks, since a recipe can sit anywhere in the grid
        int minX = width;
        int minY = height;
        int maxX = -1;
        int maxY = -1;
        int count = 0;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                ItemStack stack = grid.getStackInRowAndColumn(x, y);
                if (stack.isEmpty()) {
                    continue;
                }
                if (ordinals == null) {
                    ordinals = new int[width * height];
                    metas = new int[width * height];
                }
                Item item = stack.getItem();
                int ordinal = items.get(item);
                ordinals[x + y * width] = ordinal == EMPTY ? UNSEEN : ordinal;
                metas[x + y * width] = meta(item, stack.getMetadata());
                minX = Math.min(minX, x);
                minY = Math.min(minY, y);
                maxX = Math.max(maxX, x);
                maxY = Math.max(maxY, y);
                count++;
            }
        }
        if (count == 0) {
            // Recipes without inputs, which are the only indexed ones an empty grid can match
            int[] empty = counts.length > 0 && counts[0] >= 0 ? any[counts[0]] : NONE;
            if (empty.length == 0) {
                for (int ordinal : scanned) {
                    IRecipe recipe = recipes[ordinal];
                    if (recipe.matches(grid, world)) {
                        return recipe;
                    }
                }
                return null;
            }
            if (scanned.length == 0) {
                for (int ordinal : empty) {
                    IRecipe recipe = recipes[ordinal];
                    if (recipe.matches(grid, world)) {
                        return recipe;
                    }
                }
                return null;
            }
            Candidates candidates = new Candidates();
            candidates.add(empty);
            candidates.add(scanned);
            return findIn(candidates, grid, world);
        }
        Candidates candidates = new Candidates();
        shaped(candidates, ordinals, metas, width, minX, minY, maxX - minX + 1, maxY - minY + 1);
        shapeless(candidates, ordinals, metas, count);
        candidates.add(scanned);
        return findIn(candidates, grid, world);
    }

    int size() {
        return recipes.length;
    }

    // How many recipes this cell leaves to try
    private int size(int slot, int ordinal, int meta) {
        if (ordinal == EMPTY) {
            return length(postings.get(key(slot, EMPTY, 0)));
        }
        int size = any[slot].length + length(postings.get(key(slot, ordinal, WILD)));
        return meta == WILD ? size : size + length(postings.get(key(slot, ordinal, meta)));
    }

    int scanned() {
        return scanned.length;
    }

    private @Nullable IRecipe findIn(Candidates candidates, InventoryCrafting grid, World world) {
        if (candidates.size == 0) {
            return null;
        }
        if (candidates.size == 1) {
            for (int ordinal : candidates.lists[0]) {
                IRecipe recipe = recipes[ordinal];
                if (recipe.matches(grid, world)) {
                    return recipe;
                }
            }
            return null;
        }
        for (IRecipe recipe : candidates) {
            if (recipe.matches(grid, world)) {
                return recipe;
            }
        }
        return null;
    }

    private Candidates collect(InventoryCrafting grid) {
        int width = grid.getWidth();
        int height = grid.getHeight();
        int[] ordinals = null;
        int[] metas = null;
        int minX = width;
        int minY = height;
        int maxX = -1;
        int maxY = -1;
        int count = 0;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                ItemStack stack = grid.getStackInRowAndColumn(x, y);
                if (stack.isEmpty()) {
                    continue;
                }
                if (ordinals == null) {
                    ordinals = new int[width * height];
                    metas = new int[width * height];
                }
                Item item = stack.getItem();
                int ordinal = items.get(item);
                ordinals[x + y * width] = ordinal == EMPTY ? UNSEEN : ordinal;
                metas[x + y * width] = meta(item, stack.getMetadata());
                minX = Math.min(minX, x);
                minY = Math.min(minY, y);
                maxX = Math.max(maxX, x);
                maxY = Math.max(maxY, y);
                count++;
            }
        }
        Candidates candidates = new Candidates();
        if (count == 0) {
            candidates.add(counts.length > 0 && counts[0] >= 0 ? any[counts[0]] : null);
        } else {
            shaped(candidates, ordinals, metas, width, minX, minY, maxX - minX + 1, maxY - minY + 1);
            shapeless(candidates, ordinals, metas, count);
        }
        candidates.add(scanned);
        return candidates;
    }

    private void shaped(Candidates candidates, int[] ordinals, int[] metas, int width, int minX, int minY, int boxWidth,
            int boxHeight) {
        if (boxWidth > boxes.length || boxHeight > boxes[boxWidth - 1].length) {
            return;
        }
        int base = boxes[boxWidth - 1][boxHeight - 1];
        if (base < 0) {
            return;
        }
        int best = -1;
        int bestSize = Integer.MAX_VALUE;
        int bestCell = 0;
        int unseen = -1;
        for (int y = 0; y < boxHeight; y++) {
            for (int x = 0; x < boxWidth; x++) {
                int cell = minX + x + (minY + y) * width;
                int slot = base + x + y * boxWidth;
                if (ordinals[cell] == UNSEEN) {
                    // A mod may have widened an ingredient to items no recipe names, so another cell keys better
                    if (unseen < 0 || any[slot].length < any[unseen].length) {
                        unseen = slot;
                    }
                    continue;
                }
                int size = size(slot, ordinals[cell], metas[cell]);
                if (size < bestSize) {
                    // No recipe of this size takes this cell, so none can match
                    if (size == 0) {
                        return;
                    }
                    best = slot;
                    bestSize = size;
                    bestCell = cell;
                }
            }
        }
        if (best >= 0) {
            add(candidates, best, ordinals[bestCell], metas[bestCell]);
        } else {
            candidates.add(any[unseen]);
        }
    }

    private void shapeless(Candidates candidates, int[] ordinals, int[] metas, int count) {
        int slot = count < counts.length ? counts[count] : -1;
        if (slot < 0) {
            return;
        }
        int best = -1;
        int bestSize = Integer.MAX_VALUE;
        for (int cell = 0; cell < ordinals.length; cell++) {
            if (ordinals[cell] == EMPTY || ordinals[cell] == UNSEEN) {
                continue;
            }
            int size = size(slot, ordinals[cell], metas[cell]);
            if (size < bestSize) {
                if (size == 0) {
                    return;
                }
                best = cell;
                bestSize = size;
            }
        }
        if (best >= 0) {
            add(candidates, slot, ordinals[best], metas[best]);
        } else {
            candidates.add(any[slot]);
        }
    }

    private void add(Candidates candidates, int slot, int ordinal, int meta) {
        if (ordinal == EMPTY) {
            candidates.add(postings.get(key(slot, EMPTY, 0)));
            return;
        }
        candidates.add(any[slot]);
        candidates.add(postings.get(key(slot, ordinal, WILD)));
        if (meta != WILD) {
            candidates.add(postings.get(key(slot, ordinal, meta)));
        }
    }

    /**
     * What an ingredient accepts.
     *
     * @param keys  item ordinal and meta without a slot, or null for any non-empty stack
     * @param empty whether it also accepts an empty stack
     */
    private record Accepts(long @Nullable [] keys, boolean empty) { }

    private static final class Builder {

        private final Obj2IntMap<Item> items = Obj2IntMap.identity();
        private final Obj2ObjMap<Ingredient, Accepts> accepted = Obj2ObjMap.identity();
        private final Long2ObjMap<IntList> postings = Long2ObjMap.create();
        private final Int2ObjMap<IntList> any = Int2ObjMap.create();
        private final Long2IntMap boxes = Long2IntMap.create();
        private final Int2IntMap counts = Int2IntMap.create();
        private final IntList scanned = IntList.create();

        private int slots;

        // Recipes are added in order, so a repeat is always the last entry
        private static void add(IntList list, int ordinal) {
            if (list.isEmpty() || list.lastInt() != ordinal) {
                list.add(ordinal);
            }
        }

        // A recipe that mirrors to itself is filed only once
        private static boolean symmetric(List<Ingredient> cells, int width, int minX, int maxX, int minY, int maxY) {
            for (int y = minY; y <= maxY; y++) {
                for (int x = minX, mirrored = maxX; x < mirrored; x++,mirrored--) {
                    if (cells.get(x + y * width) != cells.get(mirrored + y * width)) {
                        return false;
                    }
                }
            }
            return true;
        }

        private void add(int ordinal, IRecipe recipe) {
            boolean filed;
            try {
                filed = switch (pattern(recipe)) {
                    case CraftingPattern.Shaped shaped -> shaped(ordinal, shaped);
                    case CraftingPattern.Shapeless shapeless -> shapeless(ordinal, shapeless);
                    case null -> false;
                };
            } catch (RuntimeException e) {
                // Whatever it filed already only adds candidates
                filed = false;
            }
            if (!filed) {
                scanned.add(ordinal);
            }
        }

        private boolean shaped(int ordinal, CraftingPattern.Shaped shaped) {
            int width = shaped.width();
            int height = shaped.height();
            List<Ingredient> cells = shaped.cells();
            if (width <= 0 || height <= 0 || cells.size() != width * height) {
                return false;
            }
            int minX = width;
            int minY = height;
            int maxX = -1;
            int maxY = -1;
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    Ingredient cell = cells.get(x + y * width);
                    if (cell == Ingredient.EMPTY) {
                        continue;
                    }
                    // A cell that also takes an empty slot lets the grid's stacks span a smaller box than the recipe
                    if (accepts(cell).empty()) {
                        return false;
                    }
                    minX = Math.min(minX, x);
                    minY = Math.min(minY, y);
                    maxX = Math.max(maxX, x);
                    maxY = Math.max(maxY, y);
                }
            }
            if (maxX < 0) {
                return emptyGrid(ordinal);
            }
            int boxWidth = maxX - minX + 1;
            int boxHeight = maxY - minY + 1;
            int base = box(boxWidth, boxHeight);
            if (base < 0) {
                return false;
            }
            file(ordinal, cells, width, base, minX, minY, boxWidth, boxHeight, false);
            if (shaped.mirrored() && !symmetric(cells, width, minX, maxX, minY, maxY)) {
                file(ordinal, cells, width, base, minX, minY, boxWidth, boxHeight, true);
            }
            return true;
        }

        private void file(int ordinal, List<Ingredient> cells, int width, int base, int minX, int minY, int boxWidth,
                int boxHeight, boolean mirror) {
            int maxX = minX + boxWidth - 1;
            for (int y = 0; y < boxHeight; y++) {
                for (int x = 0; x < boxWidth; x++) {
                    Ingredient cell = cells.get((mirror ? maxX - x : minX + x) + (minY + y) * width);
                    int slot = base + x + y * boxWidth;
                    if (cell == Ingredient.EMPTY) {
                        post(key(slot, EMPTY, 0), ordinal);
                    } else {
                        file(slot, accepts(cell), ordinal);
                    }
                }
            }
        }

        private void file(int slot, Accepts accepts, int ordinal) {
            long[] keys = accepts.keys();
            if (keys == null) {
                add(any.computeIfAbsent(slot, _ -> IntList.create()), ordinal);
                return;
            }
            for (long key : keys) {
                post((long) slot << SLOT_SHIFT | key, ordinal);
            }
        }

        private boolean shapeless(int ordinal, CraftingPattern.Shapeless shapeless) {
            List<Ingredient> inputs = shapeless.inputs();
            if (inputs.isEmpty()) {
                return emptyGrid(ordinal);
            }
            int slot = count(inputs.size());
            if (slot < 0) {
                return false;
            }
            for (Ingredient input : inputs) {
                // An empty input never pairs with a stack, so it names nothing
                if (input != Ingredient.EMPTY) {
                    file(slot, accepts(input), ordinal);
                }
            }
            return true;
        }

        private boolean emptyGrid(int ordinal) {
            int slot = count(0);
            if (slot < 0) {
                return false;
            }
            add(any.computeIfAbsent(slot, _ -> IntList.create()), ordinal);
            return true;
        }

        private void post(long key, int ordinal) {
            IntList list = postings.get(key);
            if (list == null) {
                list = IntList.create(2);
                postings.put(key, list);
            }
            add(list, ordinal);
        }

        private Accepts accepts(Ingredient ingredient) {
            Accepts known = accepted.get(ingredient);
            if (known != null) {
                return known;
            }
            boolean empty;
            try {
                empty = ingredient.apply(ItemStack.EMPTY);
            } catch (RuntimeException e) {
                empty = true;
            }
            LongList named = LongList.create();
            boolean complete = keys(ingredient, (item, meta) -> named.add((long) ordinal(item) << ITEM_SHIFT | meta(
                                            item, meta)));
            Accepts accepts = new Accepts(complete ? named.toLongArray() : null, empty);
            accepted.put(ingredient, accepts);
            return accepts;
        }

        private int ordinal(Item item) {
            int ordinal = items.get(item);
            if (ordinal == EMPTY) {
                ordinal = items.size() + 1;
                items.put(item, ordinal);
            }
            return ordinal;
        }

        private int box(int width, int height) {
            long box = (long) width << 32 | height;
            int base = boxes.getOrDefault(box, -1);
            if (base < 0) {
                if ((long) width * height > MAX_SLOTS - slots) {
                    return -1;
                }
                // One slot for each cell of the box
                base = slots;
                slots += width * height;
                boxes.put(box, base);
            }
            return base;
        }

        private int count(int inputs) {
            int slot = counts.getOrDefault(inputs, -1);
            if (slot < 0) {
                if (inputs >= MAX_SLOTS || slots == MAX_SLOTS) {
                    return -1;
                }
                slot = slots++;
                counts.put(inputs, slot);
            }
            return slot;
        }

        private CraftingIndex build(IRecipe[] recipes) {
            Long2ObjMap<int[]> lists = Long2ObjMap.create(postings.size());
            postings.forEach((key, list) -> lists.put(key, list.toIntArray()));
            int[][] anyLists = new int[slots][];
            Arrays.fill(anyLists, NONE);
            any.forEach((slot, list) -> anyLists[slot] = list.toIntArray());
            int maxWidth = boxes.keyStream().mapToInt(box -> (int) (box >>> 32)).max().orElse(0);
            int[][] boxArray = new int[maxWidth][];
            Arrays.fill(boxArray, NONE);
            boxes.forEach((box, base) -> {
                int width = (int) (box >>> 32);
                int height = (int) box;
                int[] row = boxArray[width - 1];
                if (row.length < height) {
                    int previous = row.length;
                    row = Arrays.copyOf(row, height);
                    Arrays.fill(row, previous, height, -1);
                    boxArray[width - 1] = row;
                }
                row[height - 1] = base;
            });
            int maxCount = counts.keyStream().max().orElse(-1);
            int[] countArray = new int[maxCount + 1];
            Arrays.fill(countArray, -1);
            counts.forEach((count, slot) -> countArray[count] = slot);
            return new CraftingIndex(recipes, items, lists, anyLists, boxArray, countArray, scanned.toIntArray());
        }

    }

    /**
     * Merges up to seven sorted lists of recipe ordinals: a shaped cell's exact, any-meta and any-item lists, the same
     * for a shapeless stack, and the scanned recipes.
     */
    private final class Candidates implements Iterable<IRecipe>, Iterator<IRecipe> {

        private final int[][] lists = new int[7][];
        private final int[] at = new int[7];

        private int size;
        private int next = -1;

        @Override
        public Iterator<IRecipe> iterator() {
            Arrays.fill(at, 0);
            next = advance();
            return this;
        }

        @Override
        public boolean hasNext() {
            return next >= 0;
        }

        @Override
        public IRecipe next() {
            if (next < 0) {
                throw new NoSuchElementException();
            }
            IRecipe recipe = recipes[next];
            next = advance();
            return recipe;
        }

        private void add(int @Nullable [] list) {
            if (list != null && list.length > 0) {
                lists[size++] = list;
            }
        }

        private int advance() {
            int min = Integer.MAX_VALUE;
            for (int i = 0; i < size; i++) {
                if (at[i] < lists[i].length) {
                    min = Math.min(min, lists[i][at[i]]);
                }
            }
            if (min == Integer.MAX_VALUE) {
                return -1;
            }
            for (int i = 0; i < size; i++) {
                // Moves every list that holds it, so no recipe comes up twice
                if (at[i] < lists[i].length && lists[i][at[i]] == min) {
                    at[i]++;
                }
            }
            return min;
        }

    }

}
