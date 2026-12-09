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

import com.cleanroommc.cleanroom.marshal.Marshal;
import com.cleanroommc.cleanroom.strata.VanillaRecipes.Recipe;
import com.cleanroommc.cleanroom.strata.VanillaRecipes.Recipes;
import com.cleanroommc.cleanroom.strata.sync.SyncSchema;
import com.cleanroommc.cleanroom.util.BytesReader;
import com.cleanroommc.cleanroom.util.BytesWriter;
import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.cleanroom.util.Namespaced;
import com.cleanroommc.vectra.api.map.objs.Obj2IntMap;
import com.cleanroommc.vectra.api.map.objs.Obj2IntOrderedMap;
import com.cleanroommc.vectra.api.set.ints.IntSet;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Recipes on the wire, one column per field, with namespaces and {@code _constants.json} files written once.
 */
final class RecipeSync {

    static final SyncSchema<Recipes> SCHEMA = SyncSchema.version(5, Marshal.of(RecipeSync::write, RecipeSync::read))
            .whole();

    // Every row has a numeric ID, namespace index, constants index, path length and JSON length
    private static final int MIN_ROW_BYTES = 5;

    private RecipeSync() { }

    static void write(BytesWriter out, Recipes recipes) {
        List<Recipe> entries = recipes.entries();
        int count = entries.size();
        Obj2IntOrderedMap<ByteBuffer> constants = Obj2IntMap.linked();
        Obj2IntMap<byte[]> constantsByRef = Obj2IntMap.identity();
        Obj2IntOrderedMap<String> namespaces = Obj2IntMap.linked();
        BytesWriter numbers = new BytesWriter(count);
        BytesWriter namespaceIndexes = new BytesWriter(count);
        BytesWriter constantIndexes = new BytesWriter(count);
        BytesWriter paths = new BytesWriter(count * 24);
        BytesWriter lengths = new BytesWriter(count * 2);
        int previous = 0;
        int json = 0;
        for (Recipe recipe : entries) {
            Namespaced id = recipe.id();
            int number = recipes.numericIds().getOrDefault(id, 0);
            numbers.varSignedInt(number - previous);
            previous = number;
            namespaceIndexes.varUnsignedInt(namespaces.computeIfAbsent(id.namespace(), _ -> namespaces.size()));
            constantIndexes.varUnsignedInt(recipe.constantsBytes() == null
                            ? 0
                            : constantsByRef.computeIfAbsent(recipe.constantsBytes(),
                                    bytes -> constants.computeIfAbsent(ByteBuffer.wrap(bytes),
                                            _ -> constants.size() + 1)));
            paths.text(id.path());
            // 0 stands for a recipe built in code
            lengths.varUnsignedInt(recipe.jsonBytes() == null ? 0 : recipe.jsonBytes().length + 1);
            json += recipe.jsonBytes() == null ? 0 : recipe.jsonBytes().length;
        }
        out.varUnsignedInt(constants.size());
        constants.forEach((bytes, _) -> out.bytes(bytes.array()));
        out.varUnsignedInt(count);
        if (count == 0) {
            return;
        }
        out.append(numbers).varUnsignedInt(namespaces.size());
        namespaces.forEach((namespace, _) -> out.text(namespace));
        out.append(namespaceIndexes).append(constantIndexes).append(paths).append(lengths).varUnsignedInt(json);
        for (Recipe recipe : entries) {
            if (recipe.jsonBytes() != null) {
                out.raw(recipe.jsonBytes());
            }
        }
    }

    static Recipes read(BytesReader in) {
        byte[][] constants = new byte[count(in, 1, "constants")][];
        for (int i = 0; i < constants.length; i++) {
            constants[i] = in.bytes();
        }
        int count = count(in, MIN_ROW_BYTES, "recipe");
        if (count == 0) {
            return Recipes.EMPTY;
        }
        int[] numbers = new int[count];
        IntSet seen = IntSet.create(count);
        int previous = 0;
        for (int i = 0; i < count; i++) {
            previous += in.varSignedInt();
            if (previous < 0 || !seen.add(previous)) {
                throw new IllegalArgumentException("Invalid or duplicate numeric recipe id " + previous);
            }
            numbers[i] = previous;
        }
        String[] namespaces = new String[count(in, 1, "namespace")];
        for (int i = 0; i < namespaces.length; i++) {
            namespaces[i] = in.text();
        }
        int[] namespaceIndexes = indexes(in, count, namespaces.length - 1, "namespace");
        int[] constantIndexes = indexes(in, count, constants.length, "constants");
        Namespaced[] ids = new Namespaced[count];
        Obj2IntMap<Namespaced> numericIds = Obj2IntMap.create(count);
        for (int i = 0; i < count; i++) {
            ids[i] = new Identifier(namespaces[namespaceIndexes[i]], in.text());
            numericIds.put(ids[i], numbers[i]);
        }
        int[] lengths = new int[count];
        long expected = 0;
        for (int i = 0; i < count; i++) {
            lengths[i] = in.varUnsignedInt() - 1;
            if (lengths[i] < -1) {
                throw new IllegalArgumentException("Invalid recipe json length " + lengths[i]);
            }
            expected += Math.max(lengths[i], 0);
        }
        int json = in.varUnsignedInt();
        if (json != expected || json > in.remaining()) {
            throw new IllegalArgumentException("Recipe json length mismatch: declared " + json + ", expected "
                            + expected);
        }
        List<Recipe> entries = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            if (lengths[i] < 0) {
                entries.add(Recipe.code(ids[i], null));
                continue;
            }
            byte[] bytes = new byte[lengths[i]];
            in.read(bytes, 0, bytes.length);
            entries.add(new Recipe(ids[i], bytes, constantIndexes[i] == 0 ? null : constants[constantIndexes[i] - 1],
                    null));
        }
        return new Recipes(entries, numericIds);
    }

    private static int count(BytesReader in, int minBytes, String what) {
        int count = in.varUnsignedInt();
        if (count < 0 || count > in.remaining() / minBytes) {
            throw new IllegalArgumentException("Invalid " + what + " count " + count);
        }
        return count;
    }

    private static int[] indexes(BytesReader in, int count, int max, String what) {
        int[] indexes = new int[count];
        for (int i = 0; i < count; i++) {
            indexes[i] = in.varUnsignedInt();
            if (indexes[i] < 0 || indexes[i] > max) {
                throw new IllegalArgumentException("Recipe " + what + " index out of bounds: " + indexes[i]);
            }
        }
        return indexes;
    }

}
