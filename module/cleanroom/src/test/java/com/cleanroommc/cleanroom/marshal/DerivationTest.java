/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.marshal;

import com.cleanroommc.cleanroom.util.BytesWriter;
import com.cleanroommc.vectra.api.bimap.objs.Obj2LongBiMap;
import com.cleanroommc.vectra.api.collection.ints.IntCollection;
import com.cleanroommc.vectra.api.function.HashStrategy;
import com.cleanroommc.vectra.api.list.booleans.BooleanList;
import com.cleanroommc.vectra.api.list.ints.IntList;
import com.cleanroommc.vectra.api.list.objs.ObjList;
import com.cleanroommc.vectra.api.map.bytes.Byte2CharMap;
import com.cleanroommc.vectra.api.map.floats.Float2DoubleMap;
import com.cleanroommc.vectra.api.map.ints.Int2ObjOrderedMap;
import com.cleanroommc.vectra.api.map.longs.Long2ShortSortedMap;
import com.cleanroommc.vectra.api.map.objs.Obj2IntMap;
import com.cleanroommc.vectra.api.map.objs.Obj2LongMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.multimap.ints.Int2IntMultimap;
import com.cleanroommc.vectra.api.set.ints.IntSortedSet;
import com.cleanroommc.vectra.api.set.objs.ObjOrderedSet;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.NavigableSet;
import java.util.Optional;
import java.util.SequencedMap;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DerivationTest {

    private static int lookupInitializers;

    private static <T> T roundTrip(Marshal<T> marshal, T value) {
        return marshal.fromBytes(marshal.toBytes(value));
    }

    @Test
    void recursiveRecordsCanBeDerivedConcurrently() throws Exception {
        Tree value = new Tree("root", List.of(new Tree("leaf", List.of())));
        CyclicBarrier start = new CyclicBarrier(2);
        Callable<Marshal<Tree>> derive = () -> {
            start.await();
            Marshal<Tree> marshal = Marshal.record(Tree.class);
            assertThat(roundTrip(marshal, value)).isEqualTo(value);
            return marshal;
        };

        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(derive);
            var second = pool.submit(derive);
            assertThat(first.get()).isSameAs(second.get());
        }
    }

    @Test
    void collectionsKeepTheirShape() {
        Containers value = new Containers(List.of("a", "b"), Set.of("c"), EnumSet.of(Shade.LIGHT), Map.of("k", 1),
                new TreeMap<>(Map.of("z", 1, "a", 2)), new EnumMap<>(Map.of(Shade.DARK, "d")), Optional.of(3),
                Optional.empty());

        Containers back = roundTrip(Marshal.record(Containers.class), value);

        assertThat(back).isEqualTo(value);
        assertThat(back.sorted()).isInstanceOf(NavigableMap.class);
        assertThat(back.shades()).isInstanceOf(EnumSet.class);
        assertThat(back.byShade()).isInstanceOf(EnumMap.class);

        Ordered ordered = new Ordered(new TreeSet<>(Set.of("b", "a")),
                Collections.unmodifiableSortedSet(new TreeSet<>(Set.of("c"))), new LinkedHashMap<>(Map.of("z", 1)));

        Ordered orderedBack = roundTrip(Marshal.record(Ordered.class), ordered);

        assertThat(orderedBack).isEqualTo(ordered);
        assertThat(orderedBack.sorted()).isInstanceOf(NavigableSet.class).containsExactly("a", "b");
        assertThat(orderedBack.ordered()).isInstanceOf(SequencedMap.class);
    }

    @Test
    void vectraContainersResolveOnlyTheirObjectArguments() {
        record Values(IntCollection numbers,
                ObjOrderedSet<String> names,
                Int2ObjOrderedMap<ObjList<String>> groups,
                Obj2IntMap<String> counts,
                Obj2ObjMap<String, IntList> indices) { }

        Values value = new Values(IntList.of(2, 2, -1), ObjOrderedSet.of("b", "a"), Int2ObjOrderedMap.of(7,
                        ObjList.of("x"), -4, ObjList.of("y", "z")),
                Obj2IntMap.of("a", -1), Obj2ObjMap.of("b", IntList.of(1, 2)));
        Marshal<Values> marshal = Marshal.record(Values.class);
        Values back = roundTrip(marshal, value);

        assertThat(back.numbers().iterator().nextInt()).isEqualTo(2);
        assertThat(back.names().first()).isEqualTo("b");
        assertThat(back.groups().firstKey()).isEqualTo(7);
        assertThat(back.groups().get(-4)).isEqualTo(ObjList.of("y", "z"));
        assertThat(back.counts().get("a")).isEqualTo(-1);
        assertThat(back.indices().get("b")).isEqualTo(IntList.of(1, 2));

        Values empty = marshal.fromBytes(new byte[] { 0 });
        assertThat(empty.numbers().isEmpty()).isTrue();
        assertThat(empty.groups().isEmpty()).isTrue();
    }

    @Test
    void vectraMultimapsKeepListOrderAndSetSemantics() {
        Marshal<Int2IntMultimap> marshal = Marshal.of(Int2IntMultimap.class);
        Int2IntMultimap list = Int2IntMultimap.builder().put(1, 3).put(2, 5).put(1, 4).put(1, 3).build();
        Int2IntMultimap back = roundTrip(marshal, list);

        assertThat(back.get(1).toIntArray()).containsExactly(3, 4, 3);
        assertThat(back.containsEntry(2, 5)).isTrue();
        assertThatThrownBy(() -> back.put(1, 9)).isInstanceOf(UnsupportedOperationException.class);

        Int2IntMultimap set = Int2IntMultimap.set();
        set.put(1, 3);
        assertThat(roundTrip(marshal, set).put(1, 3)).isFalse();
        assertThat(roundTrip(marshal, Int2IntMultimap.copyOf(set)).hasDistinctValues()).isTrue();
        assertThat(roundTrip(marshal, Int2IntMultimap.copyOf(Int2IntMultimap.set())).hasDistinctValues()).isTrue();
        assertThat(back.hasDistinctValues()).isFalse();

        byte[] oversized = new BytesWriter().booleanValue(false).booleanValue(false).varUnsignedInt(100000).toArray();
        assertThatThrownBy(() -> marshal.fromBytes(oversized))
                .isInstanceOf(MarshalException.class)
                .hasStackTraceContaining("entries");
    }

    @Test
    void primitiveVectraContainersUseTheScalarWireFormat() {
        record Values(BooleanList flags, Byte2CharMap letters, Long2ShortSortedMap counts, Float2DoubleMap weights) { }

        Values value = new Values(BooleanList.of(true, false), Byte2CharMap.of((byte) -1, 'é'), Long2ShortSortedMap.of(
                        Long.MIN_VALUE, (short) -300),
                Float2DoubleMap.of(1.5F, -2.25));
        byte[] expected = new BytesWriter()
                .varUnsignedInt(4)
                .varUnsignedInt(2)
                .booleanValue(true)
                .booleanValue(false)
                .varUnsignedInt(1)
                .byteValue((byte) -1)
                .charValue('é')
                .varUnsignedInt(1)
                .longValue(Long.MIN_VALUE)
                .shortValue((short) -300)
                .varUnsignedInt(1)
                .floatValue(1.5F)
                .doubleValue(-2.25)
                .toArray();
        Marshal<Values> marshal = Marshal.record(Values.class);

        assertThat(marshal.toBytes(value)).isEqualTo(expected);
        assertThat(marshal.fromBytes(expected)).isEqualTo(value);
        assertThat(roundTrip(Marshal.of(IntList.class), IntList.of(3, -1, 3))).isEqualTo(IntList.of(3, -1, 3));
    }

    @Test
    void vectraContainersWithSpecialEqualityNeedAnExplicitMarshal() {
        record Names(ObjOrderedSet<String> names) { }
        ObjSet<String> names = ObjSet.identity();
        names.add("a");
        names.add(new String("a"));
        assertThatThrownBy(() -> Marshal.record(Names.class).toBytes(new Names(ObjOrderedSet.copyOf(names))))
                .isInstanceOf(MarshalException.class)
                .hasStackTraceContaining("identity equality");

        Obj2ObjMap<String, Integer> scores = Obj2ObjMap.custom(new HashStrategy<String>() {

            @Override
            public int hashCode(String key) {
                return key.length();
            }

            @Override
            public boolean equals(String a, String b) {
                return a.length() == b.length();
            }

        });
        scores.put("abc", 1);
        record Scores(Obj2ObjMap<String, Integer> values) { }
        assertThatThrownBy(() -> Marshal.record(Scores.class).toBytes(new Scores(scores)))
                .isInstanceOf(MarshalException.class)
                .hasStackTraceContaining("custom hash strategy");

        record Ids(Obj2LongBiMap<String> values) { }
        Obj2LongMap<String> identity = Obj2LongMap.identity();
        identity.put("abc", 1L);
        assertThatThrownBy(() -> Marshal.record(Ids.class).toBytes(new Ids(Obj2LongBiMap.copyOf(identity))))
                .isInstanceOf(MarshalException.class)
                .hasStackTraceContaining("identity equality");
    }

    @Test
    void vectraContainersRespectComparatorAndEntryLimits() {
        record Sorted(IntSortedSet values) { }

        IntSortedSet reverse = IntSortedSet.create((a, b) -> Integer.compare(b, a));
        assertThatThrownBy(() -> Marshal.record(Sorted.class).toBytes(new Sorted(reverse)))
                .isInstanceOf(MarshalException.class)
                .hasStackTraceContaining("Sorted.values");
        assertThatThrownBy(() -> Marshal.of(IntCollection.class).toBytes(reverse))
                .isInstanceOf(MarshalException.class)
                .hasMessageContaining("explicit marshal");
        byte[] oversized = new BytesWriter().varUnsignedInt(100000).toArray();
        assertThatThrownBy(() -> Marshal.of(IntList.class).fromBytes(oversized))
                .isInstanceOf(MarshalException.class)
                .hasStackTraceContaining("entries");
    }

    @Test
    void aSortedCollectionWithAComparatorNeedsItsOwnMarshal() {
        TreeSet<String> set = new TreeSet<>(Comparator.reverseOrder());
        set.add("a");
        TreeMap<String, Integer> map = new TreeMap<>(Comparator.reverseOrder());
        map.put("a", 1);

        assertThatThrownBy(() -> Marshal.record(Ordered.class).toBytes(new Ordered(set, null, new LinkedHashMap<>())))
                .isInstanceOf(MarshalException.class)
                .hasStackTraceContaining("Ordered.sorted is sorted by");
        assertThatThrownBy(() -> Marshal.record(Ordered.class)
                .toBytes(new Ordered(new TreeSet<>(), set, new LinkedHashMap<>())))
                .isInstanceOf(MarshalException.class)
                .hasStackTraceContaining("Ordered.maybe is sorted by");
        assertThatThrownBy(() -> Marshal.record(Table.class).toBytes(new Table(map)))
                .isInstanceOf(MarshalException.class)
                .hasStackTraceContaining("Table.rows is sorted by");
    }

    @Test
    void primitivesAndStringsKeepTheirMarshalsEncoding() {
        Wire value = new Wire(true, (byte) -2, (short) -300, 'é', -70000, Long.MIN_VALUE, 1.5F, -2.25, "text", "here",
                null);
        byte[] expected = new BytesWriter()
                .varUnsignedInt(11)
                .booleanValue(true)
                .int8(-2)
                .varSignedInt(-300)
                .varUnsignedInt('é')
                .varSignedInt(-70000)
                .varSignedLong(Long.MIN_VALUE)
                .float32(1.5F)
                .float64(-2.25)
                .text("text")
                .booleanValue(true)
                .text("here")
                .booleanValue(false)
                .toArray();
        Marshal<Wire> marshal = Marshal.record(Wire.class);

        assertThat(marshal.toBytes(value)).isEqualTo(expected);
        assertThat(marshal.fromBytes(expected)).isEqualTo(value);
    }

    @Test
    void nullableElementsDontShareTheirTypesMarshal() {
        Marshal.record(Containers.class);
        Marshal<String[]> strings = Marshal.of(String[].class);
        Marshal<NullableElements> marshal = Marshal.record(NullableElements.class);
        NullableElements value = new NullableElements(Arrays.asList("a", null), new String[] { null, "b" },
                Collections.singletonMap("k", null), Map.of("nested", Arrays.asList(null, "c")));

        assertThat(roundTrip(marshal, value)).usingRecursiveComparison().isEqualTo(value);
        assertThat(Marshal.of(String[].class)).isSameAs(strings);
        assertThatThrownBy(() -> Marshal.record(Containers.class)
                .toBytes(new Containers(Arrays.asList("a", null), Set.of(), EnumSet.noneOf(Shade.class), Map.of(),
                        new TreeMap<>(), new EnumMap<>(Shade.class), Optional.empty(),
                        Optional.empty()))).isInstanceOf(MarshalException.class);
    }

    @Test
    void enumsPackIntoTheirOrdinals() {
        Marshal<Flags> marshal = Marshal.record(Flags.class);
        Flags value = new Flags(EnumSet.of(Shade.LIGHT, Shade.DARK), EnumSet.noneOf(Wide.class), null,
                Optional.of(Shade.DARK));
        Flags wide = new Flags(EnumSet.noneOf(Shade.class), EnumSet.of(Wide.W0, Wide.W69), Shade.LIGHT,
                Optional.empty());

        assertThat(marshal.toBytes(value)).containsExactly(4, 1, 0b11, 0, 0, 2);
        assertThat(roundTrip(marshal, value)).isEqualTo(value);
        assertThat(roundTrip(marshal, wide)).isEqualTo(wide);
        assertThatThrownBy(() -> marshal.fromBytes(new byte[] {
                        4, 1, 0b100, 0, 0, 0
                })).isInstanceOf(MarshalException.class);
        assertThatThrownBy(() -> marshal.fromBytes(new byte[] { 4, 0, 0, 3, 0 })).isInstanceOf(MarshalException.class);
    }

    @Test
    void lookingUpMarshalsLeavesTargetClassesUninitialized() {
        Marshal.record(LookupRecord.class);
        Marshal.of(LookupEnum.class);
        assertThatThrownBy(() -> Marshal.of(LookupUnsupported.class)).isInstanceOf(MarshalException.class);
        assertThatThrownBy(() -> Marshal.record(LookupComponent.class).fromBytes(new byte[] { 1 }))
                .isInstanceOf(MarshalException.class)
                .hasMessageContaining("LookupComponent.value");
        assertThat(lookupInitializers).isZero();

        new LookupRecord();
        assertThat(LookupEnum.values()).containsExactly(LookupEnum.VALUE);
        new LookupUnsupported();
        assertThat(lookupInitializers).isEqualTo(3);
    }

    @Test
    void registeringAfterResolvingIsRejected() {
        Marshal.record(Late.class);

        assertThatThrownBy(() -> Marshals.REGISTRY.register(Late.class, Marshals.INT.xmap(Late::new,
                        Late::value))).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void componentCountsPast2To31AreRefused() {
        byte[] negative = new BytesWriter().varUnsignedInt(-1).toArray();

        assertThatThrownBy(() -> Marshal.record(Late.class).fromBytes(negative)).isInstanceOf(MarshalException.class);
    }

    @Test
    void appendedComponentsReadOlderBytes() {
        byte[] older = Marshal.record(Before.class).toBytes(new Before(3, "a"));

        After after = Marshal.record(After.class).fromBytes(older);

        assertThat(after.id()).isEqualTo(3);
        assertThat(after.name()).isEqualTo("a");
        assertThat(after.weight()).isZero();
        assertThat(after.tags()).isEmpty();
        assertThat(after.byShade()).isInstanceOf(EnumMap.class).isEmpty();
        assertThat(after.shades()).isInstanceOf(EnumSet.class).isEmpty();
        assertThat(after.values()).isEmpty();
        assertThat(after.maybe()).isEmpty();
        assertThat(after.label()).isEqualTo("unlabelled");

        OrderedAfter ordered = Marshal.record(OrderedAfter.class).fromBytes(older);

        assertThat(ordered.sorted()).isInstanceOf(NavigableSet.class).isEmpty();
        assertThat(ordered.ordered()).isInstanceOf(SequencedMap.class).isEmpty();
    }

    @Test
    void bytesFromANewerLayoutAreRefused() {
        byte[] newer = Marshal.record(After.class)
                .toBytes(new After(1, "a", 2, List.of(), new EnumMap<>(Shade.class), EnumSet.noneOf(Shade.class),
                        new int[0], Optional.empty(), "b"));

        assertThatThrownBy(() -> Marshal.record(Before.class).fromBytes(newer))
                .isInstanceOf(MarshalException.class)
                .hasMessageContaining(Before.class.getName());
    }

    private enum Shade {

        LIGHT,
        DARK

    }

    private enum Wide {

        W0,
        W1,
        W2,
        W3,
        W4,
        W5,
        W6,
        W7,
        W8,
        W9,
        W10,
        W11,
        W12,
        W13,
        W14,
        W15,
        W16,
        W17,
        W18,
        W19,
        W20,
        W21,
        W22,
        W23,
        W24,
        W25,
        W26,
        W27,
        W28,
        W29,
        W30,
        W31,
        W32,
        W33,
        W34,
        W35,
        W36,
        W37,
        W38,
        W39,
        W40,
        W41,
        W42,
        W43,
        W44,
        W45,
        W46,
        W47,
        W48,
        W49,
        W50,
        W51,
        W52,
        W53,
        W54,
        W55,
        W56,
        W57,
        W58,
        W59,
        W60,
        W61,
        W62,
        W63,
        W64,
        W65,
        W66,
        W67,
        W68,
        W69

    }

    private enum LookupEnum {

        VALUE;

        static {
            lookupInitializers++;
        }

    }

    private sealed interface Shape permits Circle, Square {

        Marshal<Circle> CIRCLE = Marshal.record(Circle.class);
        Marshal<Square> SQUARE = Marshal.record(Square.class);
        Marshal<Shape> MARSHAL = Marshals.REGISTRY.register(Shape.class, Marshal.of((out, shape) -> {
                            switch (shape) {
                                case Circle circle -> out.varUnsignedInt(0).write(circle, CIRCLE);
                                case Square square -> out.varUnsignedInt(1).write(square, SQUARE);
                            }
                        },
                        in -> switch (in.varUnsignedInt()) {
                            case 0 -> in.read(CIRCLE);
                            case 1 -> in.read(SQUARE);
                            default -> throw new MarshalException("unknown shape");
                        }));

    }

    private sealed interface Unmarked permits Marked { }

    private record Tree(String name, List<Tree> children) { }

    private record Wire(boolean z,
            byte b,
            short s,
            char c,
            int i,
            long l,
            float f,
            double d,
            String text,
            @Nullable String present,
            @Nullable String absent) { }

    private record Containers(List<String> list,
            Set<String> set,
            EnumSet<Shade> shades,
            Map<String, Integer> map,
            NavigableMap<String, Integer> sorted,
            EnumMap<Shade, String> byShade,
            Optional<Integer> present,
            Optional<Integer> absent) { }

    private record NullableElements(List<@Nullable String> list,
            @Nullable String[] array,
            Map<String, @Nullable Integer> map,
            Map<String, List<@Nullable String>> nested) { }

    private record Circle(int radius) implements Shape { }

    private record Square(int side, Shade shade) implements Shape { }

    private record Marked() implements Unmarked { }

    private record LookupRecord() {

        static {
            lookupInitializers++;
        }

    }

    private static final class LookupUnsupported {

        static {
            lookupInitializers++;
        }

    }

    private record LookupComponent(LookupUnsupported value) { }

    private record Late(int value) { }

    private record Flags(EnumSet<Shade> shades, EnumSet<Wide> wide, @Nullable Shade maybe, Optional<Shade> optional) { }

    private record Before(int id, String name) { }

    private record After(int id,
            String name,
            long weight,
            List<String> tags,
            EnumMap<Shade, String> byShade,
            EnumSet<Shade> shades,
            int[] values,
            Optional<String> maybe,
            @Nullable String label) {

        After {
            if (label == null) {
                label = "unlabelled";
            }
        }

    }

    private record Ordered(SortedSet<String> sorted,
            @Nullable SortedSet<String> maybe,
            SequencedMap<String, Integer> ordered) { }

    private record OrderedAfter(int id,
            String name,
            NavigableSet<String> sorted,
            SequencedMap<String, Integer> ordered) { }

    private record Table(SortedMap<String, Integer> rows) { }

}
