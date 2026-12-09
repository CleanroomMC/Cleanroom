/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.label;

import com.cleanroommc.cleanroom.util.Named;
import com.cleanroommc.vectra.api.list.ints.IntList;
import com.cleanroommc.vectra.api.map.ints.Int2ObjMap;
import com.cleanroommc.vectra.api.map.longs.Long2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;

import com.google.common.base.Optional;
import com.google.gson.JsonSyntaxException;
import org.jspecify.annotations.Nullable;

import net.minecraft.block.Block;
import net.minecraft.block.properties.IProperty;
import net.minecraft.block.state.BlockStateContainer;
import net.minecraft.block.state.IBlockState;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTBase;
import net.minecraft.nbt.NBTPrimitive;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagString;
import net.minecraftforge.fml.common.registry.ForgeRegistries;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Parses, names and matches items and blocks for labels. Keeps item-specific logic out of the generic
 * {@link LabelableImpl} and {@link LabelResolver}.
 */
final class ItemSupport {

    private ItemSupport() { }

    static boolean isTested(String name) {
        return testStart(name) < name.length();
    }

    static boolean tagged(@Nullable Object element) {
        return element instanceof ItemStack stack && stack.hasTagCompound();
    }

    /**
     * Index where an NBT test suffix begins, or {@code value.length()} when absent.
     */
    static int testStart(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '{' || c == '=' || c == '!') {
                return i;
            }
        }
        return value.length();
    }

    /**
     * Every-meta parent name for {@code ns:path:meta}, or null if bare or NBT-tested.
     */
    static @Nullable String everyMeta(String name) {
        int end = testStart(name);
        if (end < name.length()) {
            return null;
        }
        int first = name.indexOf(':');
        int last = name.lastIndexOf(':', end - 1);
        return first >= 0 && last > first ? name.substring(0, last) : null;
    }

    static String itemName(ItemStack stack) {
        String name = String.valueOf(stack.getItem().getRegistryName());
        int meta = stack.getMetadata();
        return meta == Labels.WILDCARD ? name : name + ':' + meta;
    }

    static String testSuffix(ItemStack stack, String fullName) {
        return fullName.substring(itemName(stack).length());
    }

    static List<ItemStack> items(String value) {
        int end = testStart(value);
        if (end == value.length()) {
            return plainItems(value);
        }
        NbtTest test = NbtTest.parse(value.substring(end));
        List<ItemStack> out = plainItems(value.substring(0, end));
        for (ItemStack stack : out) {
            stack.setTagCompound(test.example());
        }
        return out;
    }

    static List<IBlockState> states(String value) {
        int bracket = value.indexOf('[');
        Block block = LabelableImpl.registryEntry(ForgeRegistries.BLOCKS, bracket < 0
                        ? value
                        : value.substring(0, bracket));
        if (block == null) {
            return List.of();
        }
        BlockStateContainer container = block.getBlockState();
        if (bracket < 0) {
            return container.getValidStates();
        }
        if (!value.endsWith("]")) {
            throw new JsonSyntaxException("Expected ']' at the end of '" + value + "'");
        }
        Obj2ObjMap<IProperty<?>, Comparable<?>> wanted = Obj2ObjMap.create();
        String body = value.substring(bracket + 1, value.length() - 1);
        for (String pair : body.split(",")) {
            if (pair.isBlank()) {
                continue;
            }
            int equals = pair.indexOf('=');
            IProperty<?> property = equals < 0 ? null : container.getProperty(pair.substring(0, equals).trim());
            if (property == null) {
                throw new JsonSyntaxException("Unknown property in '" + value + "': " + pair);
            }
            Optional<?> parsed = property.parseValue(pair.substring(equals + 1).trim());
            if (!parsed.isPresent()) {
                throw new JsonSyntaxException("Unknown value in '" + value + "': " + pair);
            }
            wanted.put(property, (Comparable<?>) parsed.get());
        }
        if (wanted.size() == container.getProperties().size()) {
            IBlockState state = container.getBaseState();
            for (IProperty<?> property : container.getProperties()) {
                state = state.withProperty((IProperty) property, (Comparable) wanted.get(property));
            }
            return List.of(state);
        }
        List<IBlockState> out = new ArrayList<>();
        for (IBlockState state : container.getValidStates()) {
            if (wanted.forEachWhile((prop, val) -> val.equals(state.getValue((IProperty) prop)))) {
                out.add(state);
            }
        }
        return out;
    }

    static String stateName(IBlockState state) {
        String name = String.valueOf(state.getBlock().getRegistryName());
        if (state.getProperties().isEmpty()) {
            return name;
        }
        List<IProperty<?>> properties = new ArrayList<>(state.getProperties().keySet());
        properties.sort(Comparator.comparing(IProperty::getName));
        StringBuilder out = new StringBuilder(name).append('[');
        for (int i = 0; i < properties.size(); i++) {
            if (i > 0) {
                out.append(',');
            }
            IProperty<?> property = properties.get(i);
            out.append(property.getName()).append('=').append(valueName(property, state.getValue(property)));
        }
        return out.append(']').toString();
    }

    private static List<ItemStack> plainItems(String value) {
        String name = value;
        int from = Labels.WILDCARD;
        int to = Labels.WILDCARD;
        int first = value.indexOf(':');
        int last = value.lastIndexOf(':');
        if (first >= 0 && last > first) {
            String metas = value.substring(last + 1);
            int dash = metas.indexOf('-', 1);
            try {
                from = Integer.parseInt(dash < 0 ? metas : metas.substring(0, dash));
                to = dash < 0 ? from : Integer.parseInt(metas.substring(dash + 1));
            } catch (NumberFormatException e) {
                return List.of();
            }
            if (from < 0 || to < from || to > Labels.WILDCARD) {
                throw new JsonSyntaxException("Bad meta range in '" + value + "'");
            }
            name = value.substring(0, last);
        }
        Item item = LabelableImpl.registryEntry(ForgeRegistries.ITEMS, name);
        if (item == null) {
            return List.of();
        }
        List<ItemStack> out = new ArrayList<>(to - from + 1);
        for (int meta = from; meta <= to; meta++) {
            out.add(new ItemStack(item, 1, meta));
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static <V extends Comparable<V>> String valueName(IProperty<V> property, Comparable<?> value) {
        return property.getName((V) value);
    }

    record Element(String item, int meta, NbtTest test) implements Named {

        static Element parse(String name) {
            int end = testStart(name);
            NbtTest test = end == name.length() ? NbtTest.ANY : NbtTest.parse(name.substring(end));
            int first = name.indexOf(':');
            int last = name.lastIndexOf(':', end - 1);
            return last > first
                    ? new Element(name.substring(0, last), Integer.parseInt(name.substring(last + 1, end)), test)
                    : new Element(name.substring(0, end), Labels.WILDCARD, test);
        }

        @Override
        public String name() {
            return (meta == Labels.WILDCARD ? item : item + ':' + meta) + test;
        }

        boolean covers(Element narrower) {
            return item.equals(narrower.item)
                    && (meta == Labels.WILDCARD || meta == narrower.meta)
                    && test.covers(narrower.test);
        }

        @Nullable
        Element join(Element other) {
            if (!item.equals(other.item)
                    || meta != other.meta && meta != Labels.WILDCARD && other.meta != Labels.WILDCARD) {
                return null;
            }
            NbtTest joined = test.join(other.test);
            return joined == null ? null : new Element(item, Math.min(meta, other.meta), joined);
        }

        Element without(Element other) {
            if (other.meta != Labels.WILDCARD && other.meta != meta) {
                return this;
            }
            NbtTest left = test.without(other.test);
            return left == test ? this : new Element(item, meta, left);
        }

    }

    /**
     * Looks up a stack's labels by item, then metadata, then NBT. Exact tags use a hash map, {@code contains} tests are
     * grouped by their first scalar entry, and the remaining tests are checked in turn.
     */
    static final class ItemLayout implements LabelableImpl.Layout<ItemStack> {

        private final Obj2ObjMap<Item, Int2ObjMap<IntList>> ordinals = Obj2ObjMap.identity();
        private final Obj2ObjMap<Item, Map<String, IntList>> tested = Obj2ObjMap.identity();

        private static @Nullable TestIndex compileTests(@Nullable Map<String, IntList> names,
                OrdinalSet.Interner<ItemStack> sets) {
            if (names == null || names.isEmpty()) {
                return null;
            }
            Obj2ObjMap<String, List<Test>> exactMap = null;
            Obj2ObjMap<String, BucketBuilder> keyed = null;
            List<Test> fallback = null;
            for (Map.Entry<String, IntList> entry : names.entrySet()) {
                String name = entry.getKey();
                Element parsed = Element.parse(name);
                NbtTest nbt = parsed.test();
                Test test = new Test(name, parsed.meta(), nbt, sets.intern(entry.getValue()));
                if (nbt.isExact()) {
                    if (exactMap == null) {
                        exactMap = Obj2ObjMap.create();
                    }
                    NBTTagCompound eq = nbt.equalsTag();
                    String key = eq == null || eq.isEmpty() ? "" : NbtTest.canonicalTag(eq);
                    exactMap.computeIfAbsent(key, _ -> new ArrayList<>(1)).add(test);
                    continue;
                }
                NBTTagCompound contains = nbt.containsTag();
                String primaryKey = contains == null || contains.isEmpty() ? null : NbtTest.firstScalarKey(contains);
                if (primaryKey != null) {
                    if (keyed == null) {
                        keyed = Obj2ObjMap.create();
                    }
                    keyed.computeIfAbsent(primaryKey, _ -> new BucketBuilder()).add(contains.getTag(primaryKey), test);
                } else {
                    if (fallback == null) {
                        fallback = new ArrayList<>();
                    }
                    fallback.add(test);
                }
            }
            KeyBucket[] buckets = null;
            if (keyed != null) {
                buckets = new KeyBucket[keyed.size()];
                int i = 0;
                for (Map.Entry<String, BucketBuilder> e : keyed.asMap().entrySet()) {
                    buckets[i++] = e.getValue().build(e.getKey());
                }
            }
            Obj2ObjMap<String, Test[]> exact = null;
            if (exactMap != null) {
                exact = Obj2ObjMap.create(exactMap.size());
                Obj2ObjMap<String, Test[]> dst = exact;
                exactMap.forEach((k, list) -> dst.put(k, list.toArray(Test[]::new)));
            }
            return new TestIndex(exact == null ? null : exact.asMap(), buckets,
                    fallback == null ? null : fallback.toArray(Test[]::new));
        }

        @Override
        public void add(String name, ItemStack element, int ordinal) {
            if (element.isEmpty()) {
                return;
            }
            if (isTested(name)) {
                tested.computeIfAbsent(element.getItem(), _ -> Obj2ObjMap.<String, IntList>linked().asMap())
                        .computeIfAbsent(name, _ -> IntList.create(2))
                        .add(ordinal);
            } else {
                ordinals.computeIfAbsent(element.getItem(), _ -> Int2ObjMap.create())
                        .computeIfAbsent(element.getMetadata(), _ -> IntList.create(2))
                        .add(ordinal);
            }
        }

        @Override
        public LabelableImpl.Lookup<ItemStack> build(OrdinalSet.Interner<ItemStack> sets) {
            OrdinalSet<ItemStack> none = sets.intern(IntList.create());
            Obj2ObjMap<Item, Slot> slots = Obj2ObjMap.identity(ordinals.size() + tested.size());
            ordinals.forEach((item, metas) -> {
                IntList every = metas.remove(Labels.WILDCARD);
                OrdinalSet<ItemStack> any = every == null ? none : sets.intern(every);
                Int2ObjMap<OrdinalSet<ItemStack>> byMeta = null;
                if (!metas.isEmpty()) {
                    Int2ObjMap<OrdinalSet<ItemStack>> joinedByMeta = Int2ObjMap.create(metas.size());
                    metas.forEach((meta, list) -> {
                        IntList joined = IntList.create(list.size() + (every == null ? 0 : every.size()));
                        joined.addAll(list);
                        if (every != null) {
                            joined.addAll(every);
                        }
                        joinedByMeta.put(meta, sets.intern(joined));
                    });
                    byMeta = joinedByMeta;
                }
                slots.put(item, new Slot(any, byMeta, compileTests(tested.remove(item), sets)));
            });
            tested.forEach((item, names) -> slots.put(item, new Slot(none, null, compileTests(names, sets))));
            return new Lookup(slots, none);
        }

        private record Test(String name, int meta, NbtTest test, OrdinalSet<ItemStack> set) implements Named {

            boolean passes(int meta, @Nullable NBTTagCompound tag) {
                return (this.meta == Labels.WILDCARD || this.meta == meta) && test.test(tag);
            }

        }

        private static final class BucketBuilder {

            private @Nullable Long2ObjMap<Object> byLong;
            private @Nullable Obj2ObjMap<String, Object> byString;
            private @Nullable Obj2ObjMap<String, Object> byScalar;

            private static Object append(@Nullable Object existing, Test test) {
                if (existing == null) {
                    return test;
                }
                if (existing instanceof Test single) {
                    return new Test[] { single, test };
                }
                Test[] arr = (Test[]) existing;
                Test[] grown = java.util.Arrays.copyOf(arr, arr.length + 1);
                grown[arr.length] = test;
                return grown;
            }

            void add(NBTBase value, Test test) {
                Long key = value instanceof NBTPrimitive primitive ? NbtTest.integral(primitive) : null;
                if (key != null) {
                    if (byLong == null) {
                        byLong = Long2ObjMap.create();
                    }
                    byLong.put(key, append(byLong.get(key), test));
                } else if (value instanceof NBTTagString str) {
                    if (byString == null) {
                        byString = Obj2ObjMap.create();
                    }
                    String s = str.getString();
                    byString.put(s, append(byString.get(s), test));
                } else {
                    String scalar = NbtTest.canonicalScalar(value);
                    if (scalar != null) {
                        if (byScalar == null) {
                            byScalar = Obj2ObjMap.create();
                        }
                        byScalar.put(scalar, append(byScalar.get(scalar), test));
                    }
                }
            }

            KeyBucket build(String key) {
                return new KeyBucket(key, byLong, byString, byScalar);
            }

        }

        private record KeyBucket(String key,
                @Nullable Long2ObjMap<Object> byLong,
                @Nullable Obj2ObjMap<String, Object> byString,
                @Nullable Obj2ObjMap<String, Object> byScalar) {

            @Nullable
            Object lookup(@Nullable NBTBase value) {
                if (value instanceof NBTPrimitive primitive) {
                    if (primitive.getId() <= 4) {
                        return byLong == null ? null : byLong.get(primitive.getLong());
                    }
                    Long integral = NbtTest.integral(primitive);
                    if (integral != null) {
                        return byLong == null ? null : byLong.get(integral.longValue());
                    }
                    return byScalar == null ? null : byScalar.get(NbtTest.canonicalScalar(primitive));
                }
                if (value instanceof NBTTagString str) {
                    return byString == null ? null : byString.get(str.getString());
                }
                return null;
            }

        }

        private record TestIndex(@Nullable Map<String, Test[]> exact,
                KeyBucket @Nullable [] buckets,
                Test @Nullable [] fallback) {

            private static @Nullable String findIn(@Nullable Object entry, int meta, @Nullable NBTTagCompound tag,
                    Label<ItemStack> label) {
                if (entry == null) {
                    return null;
                }
                if (entry instanceof Test test) {
                    return test.set().has(label) && test.passes(meta, tag) ? test.name() : null;
                }
                for (Test test : (Test[]) entry) {
                    if (test.set().has(label) && test.passes(meta, tag)) {
                        return test.name();
                    }
                }
                return null;
            }

            private static OrdinalSet<ItemStack> join(OrdinalSet<ItemStack> out, @Nullable Object entry, int meta,
                    @Nullable NBTTagCompound tag) {
                if (entry instanceof Test test) {
                    return test.passes(meta, tag) ? OrdinalSet.join(out, test.set()) : out;
                }
                if (entry != null) {
                    for (Test test : (Test[]) entry) {
                        if (test.passes(meta, tag)) {
                            out = OrdinalSet.join(out, test.set());
                        }
                    }
                }
                return out;
            }

            OrdinalSet<ItemStack> joinAll(OrdinalSet<ItemStack> out, int meta, @Nullable NBTTagCompound tag) {
                boolean bare = tag == null || tag.isEmpty();
                if (exact != null) {
                    out = join(out, exact.get(bare ? "" : NbtTest.canonicalTag(tag)), meta, tag);
                }
                if (buckets != null && !bare) {
                    for (KeyBucket bucket : buckets) {
                        out = join(out, bucket.lookup(tag.getTag(bucket.key())), meta, tag);
                    }
                }
                return join(out, fallback, meta, tag);
            }

            @Nullable
            String firstMatch(int meta, @Nullable NBTTagCompound tag, Label<ItemStack> label) {
                boolean bare = tag == null || tag.isEmpty();
                if (exact != null) {
                    Test[] hit = exact.get(bare ? "" : NbtTest.canonicalTag(tag));
                    String found = findIn(hit, meta, tag, label);
                    if (found != null) {
                        return found;
                    }
                }
                if (buckets != null && !bare) {
                    for (KeyBucket bucket : buckets) {
                        String found = findIn(bucket.lookup(tag.getTag(bucket.key())), meta, tag, label);
                        if (found != null) {
                            return found;
                        }
                    }
                }
                return findIn(fallback, meta, tag, label);
            }

        }

        private record Slot(OrdinalSet<ItemStack> any,
                @Nullable Int2ObjMap<OrdinalSet<ItemStack>> metas,
                @Nullable TestIndex tests) {

            OrdinalSet<ItemStack> plain(int meta) {
                OrdinalSet<ItemStack> set = metas == null ? null : metas.get(meta);
                return set == null ? any : set;
            }

        }

        private record Lookup(Obj2ObjMap<Item, Slot> slots, OrdinalSet<ItemStack> none)
                implements LabelableImpl.Lookup<ItemStack> {

            @Override
            public OrdinalSet<ItemStack> of(ItemStack stack) {
                if (stack.isEmpty()) {
                    return none;
                }
                Slot slot = slots.get(stack.getItem());
                if (slot == null) {
                    return none;
                }
                OrdinalSet<ItemStack> out = slot.plain(stack.getMetadata());
                TestIndex tests = slot.tests();
                return tests == null ? out : tests.joinAll(out, stack.getMetadata(), stack.getTagCompound());
            }

            @Override
            public OrdinalSet<ItemStack> plain(ItemStack stack) {
                if (stack.isEmpty()) {
                    return none;
                }
                Slot slot = slots.get(stack.getItem());
                return slot == null ? none : slot.plain(stack.getMetadata());
            }

            @Override
            public boolean has(ItemStack stack, Label<ItemStack> label) {
                Slot slot = stack.isEmpty() ? null : slots.get(stack.getItem());
                if (slot == null) {
                    return false;
                }
                int meta = stack.getMetadata();
                TestIndex tests = slot.tests();
                return slot.plain(meta).has(label)
                        || tests != null && tests.firstMatch(meta, stack.getTagCompound(), label) != null;
            }

            @Override
            public @Nullable String test(ItemStack stack, Label<ItemStack> label) {
                if (stack.isEmpty()) {
                    return null;
                }
                Slot slot = slots.get(stack.getItem());
                TestIndex tests = slot == null ? null : slot.tests();
                return tests == null ? null : tests.firstMatch(stack.getMetadata(), stack.getTagCompound(), label);
            }

        }

    }

}
