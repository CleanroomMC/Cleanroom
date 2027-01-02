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

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonSyntaxException;
import org.jspecify.annotations.Nullable;

import net.minecraft.nbt.JsonToNBT;
import net.minecraft.nbt.NBTBase;
import net.minecraft.nbt.NBTException;
import net.minecraft.nbt.NBTPrimitive;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagDouble;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.nbt.NBTTagString;
import net.minecraft.util.JsonUtils;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.StringJoiner;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * What an item label element asks of a stack's NBT tag. Numbers compare by exact value (with decimal-form float/double
 * equivalence so JSON {@code 0.1} matches {@code 0.1f}).
 * {@snippet lang = java:
 * NbtTest healing = NbtTest.contains(healingTag).without(brokenTag);
 * if (healing.test(stack.getTagCompound())) { ... }
 * }
 */
public final class NbtTest implements Predicate<@Nullable NBTTagCompound> {

    static final NbtTest ANY = new NbtTest(null, null, List.of());

    private static final Pattern PLAIN_KEY = Pattern.compile("[A-Za-z0-9._+-]+");
    private static final Set<String> SPECIAL_KEYS = Set.of("display", "ench", "Damage");

    private final @Nullable NBTTagCompound contains;
    private final @Nullable NBTTagCompound equals;
    private final List<NBTTagCompound> excludes;
    private final String text;
    private final boolean specialKeys;

    private NbtTest(@Nullable NBTTagCompound contains, @Nullable NBTTagCompound equals, List<NBTTagCompound> excludes) {
        this.contains = contains;
        this.equals = equals;
        this.excludes = excludes;
        this.text = format(contains, equals, excludes);
        this.specialKeys = hasSpecial(contains) || hasSpecial(equals) || anySpecial(excludes);
    }

    /**
     * Matches stacks whose tag contains everything in {@code tag}, whatever else it holds.
     *
     * @throws IllegalArgumentException for an empty tag
     */
    public static NbtTest contains(NBTTagCompound tag) {
        return new NbtTest(nonEmpty(tag), null, List.of());
    }

    /**
     * Matches stacks whose tag equals {@code tag} exactly. An empty tag matches stacks without a tag.
     */
    public static NbtTest exact(NBTTagCompound tag) {
        return new NbtTest(null, tag.copy(), List.of());
    }

    /**
     * Matches stacks whose tag holds none of {@code tags} whole. A stack without a tag passes.
     *
     * @throws IllegalArgumentException for no tag or an empty one
     */
    public static NbtTest excluding(NBTTagCompound... tags) {
        if (tags.length == 0) {
            throw new IllegalArgumentException("Expected at least one tag to exclude");
        }
        List<NBTTagCompound> list = new ArrayList<>(tags.length);
        for (NBTTagCompound tag : tags) {
            list.add(nonEmpty(tag));
        }
        return Objects.requireNonNull(of(null, list));
    }

    /**
     * Matches stacks without a tag or with an empty one.
     */
    public static NbtTest untagged() {
        return exact(new NBTTagCompound());
    }

    static @Nullable NbtTest of(@Nullable NBTTagCompound contains, List<NBTTagCompound> excludes) {
        List<NBTTagCompound> kept = new ArrayList<>(excludes.size());
        for (NBTTagCompound exclude : excludes) {
            if (contains != null && holds(exclude, contains)) {
                return null;
            }
            if ((contains == null || merge(contains, exclude) != null)
                    && kept.stream().noneMatch(wider -> holds(wider, exclude))) {
                kept.removeIf(narrower -> holds(exclude, narrower));
                kept.add(exclude);
            }
        }
        kept.sort(Comparator.comparing(NbtTest::name));
        return new NbtTest(contains, null, List.copyOf(kept));
    }

    static NbtTest read(JsonElement json) {
        JsonObject object = JsonUtils.getJsonObject(json, "nbt");
        for (String key : object.keySet()) {
            if (!key.equals("contains") && !key.equals("equals") && !key.equals("excludes")) {
                throw new JsonSyntaxException("Unknown NBT match '" + key + "', expected contains, equals or excludes");
            }
        }
        if (object.has("equals")) {
            if (object.size() != 1) {
                throw new JsonSyntaxException("'equals' stands alone, got " + object);
            }
            return exact(tag(object.get("equals")));
        }
        List<NBTTagCompound> excludes = new ArrayList<>();
        if (object.get("excludes") instanceof JsonArray array) {
            array.forEach(each -> excludes.add(tag(each)));
        } else if (object.has("excludes")) {
            excludes.add(tag(object.get("excludes")));
        }
        return checked(object.has("contains") ? tag(object.get("contains")) : null, excludes, object.toString());
    }

    static NbtTest parse(String text) {
        if (text.startsWith("=")) {
            return exact(parseTag(text.substring(1)));
        }
        NBTTagCompound contains = null;
        List<NBTTagCompound> excludes = new ArrayList<>();
        int at = 0;
        while (at < text.length()) {
            boolean exclude = text.charAt(at) == '!';
            if (!exclude && at > 0) {
                throw new JsonSyntaxException("Expected '!' at " + at + " in '" + text + "'");
            }
            int start = exclude ? at + 1 : at;
            at = end(text, start);
            NBTTagCompound tag = parseTag(text.substring(start, at));
            if (exclude) {
                excludes.add(tag);
            } else {
                contains = tag;
            }
        }
        return checked(contains, excludes, text);
    }

    static String name(NBTBase tag) {
        if (tag instanceof NBTTagCompound compound) {
            StringJoiner out = new StringJoiner(",", "{", "}");
            for (String key : new TreeSet<>(compound.getKeySet())) {
                out.add((PLAIN_KEY.matcher(key).matches() ? key : NBTTagString.quoteAndEscape(key)) + ':'
                                + name(compound.getTag(key)));
            }
            return out.toString();
        }
        if (tag instanceof NBTTagList list) {
            StringJoiner out = new StringJoiner(",", "[", "]");
            list.forEach(entry -> out.add(name(entry)));
            return out.toString();
        }
        return tag.toString();
    }

    /**
     * Normalized string form used for exact-tag bucketing so numeric tags compare by value.
     */
    static String canonicalTag(NBTTagCompound tag) {
        StringJoiner out = new StringJoiner(",", "{", "}");
        for (String key : new TreeSet<>(tag.getKeySet())) {
            out.add(NBTTagString.quoteAndEscape(key) + '=' + canonicalBase(tag.getTag(key)));
        }
        return out.toString();
    }

    static @Nullable String canonicalScalar(@Nullable NBTBase base) {
        if (base instanceof NBTPrimitive primitive) {
            if (primitive.getId() >= 5) {
                double d = primitive.getDouble();
                if (!Double.isFinite(d)) {
                    return primitive.getId() == 5 ? Float.toString(primitive.getFloat()) : Double.toString(d);
                }
            }
            return decimal(primitive).stripTrailingZeros().toPlainString();
        }
        if (base instanceof NBTTagString str) {
            return "s:" + str.getString();
        }
        return null;
    }

    /**
     * The value as a long, or {@code null} when it has a fraction or does not fit one.
     */
    static @Nullable Long integral(NBTPrimitive primitive) {
        if (primitive.getId() <= 4) {
            return primitive.getLong();
        }
        double value = primitive.getDouble();
        if (Math.rint(value) != value || Math.abs(value) > 0x1p63) {
            return null;
        }
        BigInteger exact = decimal(primitive).toBigInteger();
        return exact.bitLength() < Long.SIZE ? exact.longValue() : null;
    }

    static @Nullable String firstScalarKey(NBTTagCompound tag) {
        String best = null;
        for (String key : tag.getKeySet()) {
            if (best != null && key.compareTo(best) >= 0) {
                continue;
            }
            NBTBase value = tag.getTag(key);
            if (value instanceof NBTPrimitive || value instanceof NBTTagString) {
                best = key;
            }
        }
        return best;
    }

    private static String canonicalBase(NBTBase base) {
        if (base instanceof NBTTagCompound compound) {
            return canonicalTag(compound);
        }
        if (base instanceof NBTTagList list) {
            StringJoiner out = new StringJoiner(",", "[", "]");
            for (int i = 0; i < list.tagCount(); i++) {
                out.add(canonicalBase(list.get(i)));
            }
            return out.toString();
        }
        String scalar = canonicalScalar(base);
        return scalar != null ? scalar : base.toString();
    }

    private static NBTTagCompound nonEmpty(NBTTagCompound tag) {
        if (tag.isEmpty()) {
            throw new IllegalArgumentException("Every stack holds an empty tag, so it tests nothing");
        }
        return tag.copy();
    }

    private static boolean hasSpecial(@Nullable NBTTagCompound tag) {
        if (tag == null) {
            return false;
        }
        for (String key : SPECIAL_KEYS) {
            if (tag.hasKey(key)) {
                return true;
            }
        }
        return false;
    }

    private static boolean anySpecial(List<NBTTagCompound> tags) {
        for (NBTTagCompound tag : tags) {
            if (hasSpecial(tag)) {
                return true;
            }
        }
        return false;
    }

    private static String format(@Nullable NBTTagCompound contains, @Nullable NBTTagCompound equals,
            List<NBTTagCompound> excludes) {
        if (equals != null) {
            return "=" + name(equals);
        }
        StringBuilder out = new StringBuilder(contains == null ? "" : name(contains));
        for (NBTTagCompound exclude : excludes) {
            out.append('!').append(name(exclude));
        }
        return out.toString();
    }

    private static NbtTest checked(@Nullable NBTTagCompound contains, List<NBTTagCompound> excludes, String text) {
        if (contains == null && excludes.isEmpty()
                || contains != null && contains.isEmpty()
                || excludes.stream().anyMatch(NBTTagCompound::isEmpty)) {
            throw new JsonSyntaxException("The NBT test " + text + " asks for nothing");
        }
        NbtTest test = of(contains, excludes);
        if (test == null) {
            throw new JsonSyntaxException("The NBT test " + text + " excludes what it asks for, so nothing passes");
        }
        return test;
    }

    private static int end(String text, int start) {
        int depth = 0;
        boolean quoted = false;
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quoted) {
                if (c == '\\') {
                    i++;
                } else if (c == '"') {
                    quoted = false;
                }
            } else if (c == '"') {
                quoted = true;
            } else if (c == '{') {
                depth++;
            } else if (c == '}' && --depth == 0) {
                return i + 1;
            }
        }
        return text.length();
    }

    private static NBTTagCompound tag(JsonElement json) {
        return parseTag(json.isJsonObject() ? json.toString() : JsonUtils.getString(json, "nbt"));
    }

    private static NBTTagCompound parseTag(String text) {
        try {
            return JsonToNBT.getTagFromJson(text);
        } catch (NBTException e) {
            throw new JsonSyntaxException("Bad NBT: " + e.getMessage());
        }
    }

    private static boolean holds(NBTBase want, NBTBase have) {
        if (want instanceof NBTTagCompound wanted) {
            if (!(have instanceof NBTTagCompound held)) {
                return false;
            }
            for (String key : wanted.getKeySet()) {
                NBTBase value = held.getTag(key);
                if (value == null || !holds(wanted.getTag(key), value)) {
                    return false;
                }
            }
            return true;
        }
        if (want instanceof NBTTagList wanted && have instanceof NBTTagList held) {
            if (wanted.isEmpty()) {
                return held.isEmpty();
            }
            for (int i = 0; i < wanted.tagCount(); i++) {
                if (!anyHolds(wanted.get(i), held)) {
                    return false;
                }
            }
            return true;
        }
        return sameValue(want, have);
    }

    private static boolean anyHolds(NBTBase want, NBTTagList have) {
        for (int i = 0; i < have.tagCount(); i++) {
            if (holds(want, have.get(i))) {
                return true;
            }
        }
        return false;
    }

    private static boolean same(NBTBase a, NBTBase b) {
        if (a instanceof NBTTagCompound left && b instanceof NBTTagCompound right) {
            if (left.getSize() != right.getSize()) {
                return false;
            }
            for (String key : left.getKeySet()) {
                NBTBase value = right.getTag(key);
                if (value == null || !same(left.getTag(key), value)) {
                    return false;
                }
            }
            return true;
        }
        if (a instanceof NBTTagList left && b instanceof NBTTagList right) {
            if (left.tagCount() != right.tagCount()) {
                return false;
            }
            for (int i = 0; i < left.tagCount(); i++) {
                if (!same(left.get(i), right.get(i))) {
                    return false;
                }
            }
            return true;
        }
        return sameValue(a, b);
    }

    private static boolean sameValue(NBTBase a, NBTBase b) {
        if (!(a instanceof NBTPrimitive left) || !(b instanceof NBTPrimitive right)) {
            return a.equals(b);
        }
        int lid = left.getId();
        int rid = right.getId();
        if (lid <= 4 && rid <= 4) {
            return left.getLong() == right.getLong();
        }
        if (lid == rid) {
            return lid == 5 ? left.getFloat() == right.getFloat() : left.getDouble() == right.getDouble();
        }
        double ld = left.getDouble();
        double rd = right.getDouble();
        if (!Double.isFinite(ld) || !Double.isFinite(rd)) {
            return ld == rd;
        }
        return decimal(left).compareTo(decimal(right)) == 0;
    }

    private static BigDecimal decimal(NBTPrimitive number) {
        return switch (number.getId()) {
            case 1, 2, 3, 4 -> BigDecimal.valueOf(number.getLong());
            case 5 -> new BigDecimal(Float.toString(number.getFloat()));
            default -> new BigDecimal(Double.toString(number.getDouble()));
        };
    }

    private static @Nullable NBTBase merge(NBTBase a, NBTBase b) {
        if (a instanceof NBTTagCompound left && b instanceof NBTTagCompound right) {
            NBTTagCompound out = left.copy();
            for (String key : right.getKeySet()) {
                NBTBase own = left.getTag(key);
                NBTBase merged = own == null ? right.getTag(key).copy() : merge(own, right.getTag(key));
                if (merged == null) {
                    return null;
                }
                out.setTag(key, merged);
            }
            return out;
        }
        if (a instanceof NBTTagList left && b instanceof NBTTagList right) {
            return mergeLists(left, right);
        }
        return sameValue(a, b) ? a : null;
    }

    private static @Nullable NBTTagList mergeLists(NBTTagList a, NBTTagList b) {
        if (a.isEmpty() || b.isEmpty()) {
            return a.isEmpty() && b.isEmpty() ? a : null;
        }
        boolean mixed = a.getTagType() != b.getTagType();
        if (mixed && !(a.get(0) instanceof NBTPrimitive && b.get(0) instanceof NBTPrimitive)) {
            return null;
        }
        List<NBTBase> combined = new ArrayList<>(a.tagCount() + b.tagCount());
        for (int i = 0; i < a.tagCount(); i++) {
            combined.add(a.get(i));
        }
        for (int i = 0; i < b.tagCount(); i++) {
            combined.add(b.get(i));
        }
        combined.sort(Comparator.comparing(NbtTest::name));
        List<NBTBase> kept = new ArrayList<>(combined.size());
        for (int i = 0; i < combined.size(); i++) {
            NBTBase candidate = combined.get(i);
            boolean subsumed = false;
            for (int j = 0; j < combined.size(); j++) {
                if (i == j) {
                    continue;
                }
                NBTBase other = combined.get(j);
                if (holds(candidate, other) && (!holds(other, candidate) || j < i)) {
                    subsumed = true;
                    break;
                }
            }
            if (!subsumed) {
                kept.add(candidate);
            }
        }
        NBTTagList out = new NBTTagList();
        for (NBTBase entry : kept) {
            out.appendTag(mixed ? new NBTTagDouble(((NBTPrimitive) entry).getDouble()) : entry.copy());
        }
        return out;
    }

    /**
     * Adds an exclusion on top of a {@code contains} or {@code excludes} test.
     *
     * @throws IllegalArgumentException for an empty tag, or on an {@code exact} test
     * @throws IllegalStateException    if the exclusion contradicts what this test asks for
     */
    public NbtTest without(NBTTagCompound tag) {
        if (equals != null) {
            throw new IllegalArgumentException("Cannot combine without() with an exact() NBT test");
        }
        List<NBTTagCompound> next = new ArrayList<>(excludes.size() + 1);
        next.addAll(excludes);
        next.add(nonEmpty(tag));
        NbtTest combined = of(contains, next);
        if (combined == null) {
            throw new IllegalStateException("Exclusion " + name(tag) + " contradicts " + this);
        }
        return combined;
    }

    NbtTest without(NbtTest other) {
        if (equals != null || other.equals != null) {
            return this;
        }
        NbtTest opposite = null;
        int conditions = 0;
        if (other.contains != null && (contains == null || !holds(other.contains, contains))) {
            opposite = new NbtTest(null, null, List.of(other.contains));
            conditions++;
        }
        for (NBTTagCompound exclude : other.excludes) {
            if (!rulesOut(exclude)) {
                opposite = new NbtTest(exclude, null, List.of());
                conditions++;
            }
        }
        NbtTest left = conditions == 1 ? join(opposite) : null;
        return left == null ? this : left;
    }

    /**
     * Whether {@code tag} satisfies this test.
     */
    @Override
    public boolean test(@Nullable NBTTagCompound tag) {
        boolean bare = tag == null || tag.isEmpty();
        if (equals != null) {
            return bare ? equals.isEmpty() : same(equals, tag);
        }
        if (contains != null && (bare || !holds(contains, tag))) {
            return false;
        }
        for (int i = 0; !bare && i < excludes.size(); i++) {
            if (holds(excludes.get(i), tag)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Canonical suffix appended to an item name, empty when unconstrained.
     */
    @Override
    public String toString() {
        return text;
    }

    @Override
    public boolean equals(Object other) {
        return this == other || other instanceof NbtTest that && text.equals(that.text);
    }

    @Override
    public int hashCode() {
        return text.hashCode();
    }

    @Nullable
    NBTTagCompound containsTag() {
        return contains;
    }

    @Nullable
    NBTTagCompound equalsTag() {
        return equals;
    }

    boolean isExact() {
        return equals != null;
    }

    boolean isAny() {
        return contains == null && equals == null && excludes.isEmpty();
    }

    boolean checksSpecialKeys() {
        return specialKeys;
    }

    boolean covers(NbtTest narrower) {
        if (narrower.equals != null) {
            return test(narrower.equals);
        }
        return equals == null
                && (contains == null || narrower.contains != null && holds(contains, narrower.contains))
                && excludes.stream().allMatch(narrower::rulesOut);
    }

    @Nullable
    NbtTest join(NbtTest other) {
        if (equals != null) {
            return other.test(equals) ? this : null;
        }
        if (other.equals != null) {
            return other.join(this);
        }
        NBTTagCompound joined = contains == null ? other.contains : contains;
        if (contains != null && other.contains != null) {
            joined = (NBTTagCompound) merge(contains, other.contains);
            if (joined == null) {
                return null;
            }
        }
        List<NBTTagCompound> excluded = new ArrayList<>(excludes.size() + other.excludes.size());
        excluded.addAll(excludes);
        excluded.addAll(other.excludes);
        return of(joined, excluded);
    }

    @Nullable
    NBTTagCompound example() {
        NBTTagCompound tag = equals != null ? equals : contains;
        return tag == null || tag.isEmpty() ? null : tag.copy();
    }

    private boolean rulesOut(NBTTagCompound tag) {
        return contains != null && merge(contains, tag) == null
                || excludes.stream().anyMatch(exclude -> holds(exclude, tag));
    }

}
