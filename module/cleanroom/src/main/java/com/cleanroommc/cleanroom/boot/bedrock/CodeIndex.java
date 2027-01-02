/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.bedrock;

import com.cleanroommc.cleanroom.boot.util.RawClassReader;
import com.cleanroommc.cleanroom.util.BytesReader;
import com.cleanroommc.cleanroom.util.BytesWriter;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.vectra.api.list.ints.IntList;
import com.cleanroommc.vectra.api.map.longs.Long2IntMap;
import com.cleanroommc.vectra.api.map.objs.Obj2IntMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;
import com.cleanroommc.vectra.api.set.ints.IntSet;
import com.cleanroommc.vectra.api.set.objs.ObjSet;
import com.cleanroommc.vectra.internal.Hashing;

import com.google.common.base.Suppliers;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntPredicate;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * One source's classes, read once during the scan. Every class records its {@link ClassInfo.Header}, and the
 * {@link IndexPart}s the scan was configured with decide the rest. {@link SourceIndex} queries every source at once.
 * <p>
 * Headers are {@code int} tables, so hierarchy lookups build no objects. Everything else is a varint stream, decoded into
 * a {@link ClassInfo} or {@link ClassUses} only when asked for. The lookups that return a {@link BitSet} of class
 * indices compare ids and decode nothing. Tables and streams hold ids in the order the scan met each string. Names
 * resolve through a {@link NamePool}, and descriptors are tokens over name ids, so a class name inside a descriptor is
 * stored once. Until freeze the ids resolve through the source's own pools, and after it through the merged ones.
 */
public final class CodeIndex {

    static final CodeIndex EMPTY = new Builder(Set.of(), NamePool.EMPTY, new ClassBytesScanner()).build();

    private static final int HEADER = 5;
    private static final int UNREAD = -1;
    /**
     * Set in the access flags of a class or member with a {@code Deprecated} attribute, past the class file's 16 bits
     */
    private static final int DEPRECATED = 0x20000;
    private static final int ACCESS = 0xFFFF;
    /**
     * Owner name, name and descriptor
     */
    private static final int MEMBER = 3;
    private static final String PRIMITIVES = "BCDFIJSZV[()";
    private static final List<String> ANNOTATION_ATTRIBUTES = List.of("RuntimeVisibleAnnotations",
            "RuntimeInvisibleAnnotations", "RuntimeVisibleParameterAnnotations", "RuntimeInvisibleParameterAnnotations",
            "RuntimeVisibleTypeAnnotations", "RuntimeInvisibleTypeAnnotations");
    private static final int TYPE_ANNOTATION_ATTRIBUTES = 4;

    private final Set<IndexPart> parts;
    private final NamePool classes;
    /**
     * Per class: access or {@link #UNREAD}, minor << 16 | major, superclass id + 1, interfaces start, interfaces count
     */
    private final int[] headers;
    private final int[] interfaces;
    /**
     * Per class, and one past the last: where its body starts in {@link #data}
     */
    private final int[] bodies;
    private final byte[] data;
    private final Obj2ObjMap<String, int[]> annotated;
    private final Uses uses;
    private final Supplier<Local> local;
    private final @Nullable NamePool names;
    private final int @Nullable [] nameIds;
    private final @Nullable Descriptors descriptors;
    /**
     * {@code null} while descriptor ids resolve through the source's own descriptors
     */
    private final int @Nullable [] descriptorIds;

    private CodeIndex(Set<IndexPart> parts, NamePool classes, int[] headers, int[] interfaces, int[] bodies,
            byte[] data, Obj2ObjMap<String, int[]> annotated, Uses uses, Supplier<Local> local,
            @Nullable NamePool names, int @Nullable [] nameIds, @Nullable Descriptors descriptors,
            int @Nullable [] descriptorIds) {
        this.parts = parts;
        this.classes = classes;
        this.headers = headers;
        this.interfaces = interfaces;
        this.bodies = bodies;
        this.data = data;
        this.annotated = annotated;
        this.uses = uses;
        this.local = local;
        this.names = names;
        this.nameIds = nameIds;
        this.descriptors = descriptors;
        this.descriptorIds = descriptorIds;
    }

    /**
     * Reads every class of {@code content} once, without building its model. Each reader whose
     * {@link SourceDigestService#classStrings()} or {@link SourceDigestService#classSubstrings()} the constant pool names
     * gets the class, and annotations are only walked in classes whose pool names an annotation attribute. A malformed
     * class is reported and left unread.
     */
    static CodeIndex read(Content content, Set<IndexPart> parts, List<SourceDigestService> readers) throws IOException {
        List<SourceDigestService> classReaders = readers.stream()
                .filter(reader -> !reader.classStrings().isEmpty() || !reader.classSubstrings().isEmpty())
                .toList();
        List<byte[]> needles = new ArrayList<>();
        ANNOTATION_ATTRIBUTES.forEach(name -> needles.add(name.getBytes(StandardCharsets.UTF_8)));
        IntList owners = IntList.create();
        for (int i = 0; i < classReaders.size(); i++) {
            for (String string : classReaders.get(i).classStrings()) {
                needles.add(string.getBytes(StandardCharsets.UTF_8));
                owners.add(i);
            }
        }
        int exact = needles.size();
        for (int i = 0; i < classReaders.size(); i++) {
            for (String string : classReaders.get(i).classSubstrings()) {
                needles.add(string.getBytes(StandardCharsets.UTF_8));
                owners.add(i);
            }
        }
        byte[][] wanted = needles.toArray(byte[][]::new);
        boolean[] found = new boolean[wanted.length];
        boolean[] selected = new boolean[classReaders.size()];
        NamePool classes = content.scan().classes();
        ClassBytesScanner in = new ClassBytesScanner();
        Builder builder = new Builder(parts, classes, in);
        boolean outside = readers.contains(BuiltinReader.OUTSIDE_USES) && content.has(ModDescriptor.MOD_FILE);
        int i = -1;
        for (String name : classes) {
            i++;
            try {
                if (!content.readClass(name, in)) {
                    continue;
                }
            } catch (IllegalStateException e) {
                // A class its binary patch doesn't fit fails when it loads, not at the scan
                CleanroomLog.bedrock().warn("Leaving {} out of the code index: {}", name, e.getMessage());
                continue;
            }
            Arrays.fill(found, false);
            try {
                in.parse(wanted, exact, found);
                boolean annotations = false;
                boolean typeAnnotations = false;
                for (int attribute = 0; attribute < ANNOTATION_ATTRIBUTES.size(); attribute++) {
                    annotations |= found[attribute];
                    typeAnnotations |= found[attribute] && attribute >= TYPE_ANNOTATION_ATTRIBUTES;
                }
                builder.add(i, annotations, typeAnnotations);
            } catch (IllegalArgumentException e) {
                CleanroomLog.bedrock()
                        .warn("Leaving {} in {} out of the code index, because it is not a readable class: {}", name,
                                content.scan().source(), e.getMessage());
                continue;
            }
            Arrays.fill(selected, false);
            for (int needle = ANNOTATION_ATTRIBUTES.size(); needle < wanted.length; needle++) {
                selected[owners.get(needle - ANNOTATION_ATTRIBUTES.size())] |= found[needle];
            }
            ClassModel[] model = new ClassModel[1];
            for (int reader = 0; reader < classReaders.size(); reader++) {
                if (selected[reader]) {
                    SourceDigestService asked = classReaders.get(reader);
                    content.run(asked, name, () -> {
                        if (asked instanceof BuiltinReader builtin) {
                            builtin.readBytes(in.data, in.length, content);
                            return;
                        }
                        if (model[0] == null) {
                            model[0] = ClassFile.of().parse(Arrays.copyOf(in.data, in.length));
                        }
                        asked.readClass(model[0], content);
                    });
                }
            }
            if (outside) {
                outside = content.collectOutside(i, in);
            }
        }
        return builder.build();
    }

    /**
     * Unresolved until {@link Frozen#bind}.
     */
    static CodeIndex read(BytesReader in, NamePool classes, Supplier<Local> local) {
        Set<IndexPart> parts = Collections.unmodifiableSet(in.constants(IndexPart.class));
        int[] headers = in.ints();
        int[] interfaces = in.ints();
        int[] bodies = in.ints();
        byte[] data = in.bytes();
        Obj2ObjMap<String, int[]> annotated = Obj2ObjMap.create();
        annotated.putAll(in.map(BytesReader::text, BytesReader::ints));
        return new CodeIndex(parts, classes, headers, interfaces, bodies, data, annotated, Uses.read(in),
                Suppliers.memoize(local::get), null, null, null, null);
    }

    /**
     * Indexes classes that no source lists, such as those binary patches add. The result resolves its own names.
     *
     * @param classes by internal name
     */
    static CodeIndex of(Set<IndexPart> parts, Map<String, byte[]> classes) {
        List<String> sorted = new ArrayList<>(classes.keySet());
        Collections.sort(sorted);
        ClassBytesScanner in = new ClassBytesScanner();
        Builder builder = new Builder(parts, NamePool.of(sorted), in);
        for (int i = 0; i < sorted.size(); i++) {
            in.load(classes.get(sorted.get(i)));
            in.parse(new byte[0][], 0, new boolean[0]);
            builder.add(i, true, true);
        }
        return builder.build();
    }

    /**
     * Merges every index's names into one pool and its descriptors into one table.
     *
     * @return the merged pools, with ids in the order of {@code codes}
     */
    static Frozen freeze(List<CodeIndex> codes) {
        List<Local> locals = codes.stream().map(code -> code.local.get()).toList();
        int[][] maps = new int[codes.size()][];
        NamePool names = NamePool.merge(locals.stream().map(Local::names).toList(), maps);
        BytesWriter tokens = new BytesWriter();
        BytesWriter scratch = new BytesWriter();
        int[] offsets = new int[1024];
        Obj2IntMap<ByteBuffer> seen = Obj2IntMap.create();
        int[][] nameIds = new int[codes.size()][];
        int[][] descriptorIds = new int[codes.size()][];
        for (int i = 0; i < codes.size(); i++) {
            Local local = locals.get(i);
            nameIds[i] = new int[local.rank.length];
            for (int id = 0; id < local.rank.length; id++) {
                nameIds[i][id] = maps[i][local.rank[id]];
            }
            Descriptors own = local.descriptors;
            descriptorIds[i] = new int[own.size()];
            for (int id = 0; id < own.size(); id++) {
                scratch.reset();
                own.rewrite(id, nameIds[i], scratch);
                ByteBuffer key = ByteBuffer.wrap(scratch.toArray());
                int global = seen.getOrDefault(key, -1);
                if (global < 0) {
                    global = seen.size();
                    seen.put(key, global);
                    if (global + 1 >= offsets.length) {
                        offsets = Arrays.copyOf(offsets, offsets.length * 2);
                    }
                    tokens.raw(key.array(), 0, key.capacity());
                    offsets[global + 1] = tokens.size();
                }
                descriptorIds[i][id] = global;
            }
        }
        Descriptors descriptors = new Descriptors(tokens.toArray(), Arrays.copyOf(offsets, seen.size() + 1), names,
                null);
        List<Ids> ids = new ArrayList<>(codes.size());
        for (int i = 0; i < codes.size(); i++) {
            ids.add(new Ids(nameIds[i], descriptorIds[i]));
        }
        return new Frozen(new Pools(names, descriptors), ids);
    }

    public Set<IndexPart> parts() {
        return parts;
    }

    /**
     * Sorted internal names, as the source's {@link SourceScan#classes()}.
     */
    public NamePool classes() {
        return classes;
    }

    /**
     * @return -1 when the source has no such class
     */
    public int indexOf(String className) {
        return classes.indexOf(className);
    }

    /**
     * @return null when the source has no such class, or it could not be read
     */
    public ClassInfo.@Nullable Header header(String className) {
        int at = indexOf(className);
        return at < 0 ? null : header(at);
    }

    public ClassInfo.@Nullable Header header(int index) {
        int base = index * HEADER;
        if (headers[base] == UNREAD) {
            return null;
        }
        String superName = string(headers[base + 2] - 1);
        List<String> out = new ArrayList<>(headers[base + 4]);
        for (int i = 0; i < headers[base + 4]; i++) {
            out.add(name(interfaces[headers[base + 3] + i]));
        }
        int version = headers[base + 1];
        return new ClassInfo.Header(classes.get(index), headers[base] & ACCESS, version & 0xFFFF, version >>> 16,
                superName, Collections.unmodifiableList(out));
    }

    public @Nullable ClassInfo info(String className) {
        int at = indexOf(className);
        return at < 0 ? null : info(at);
    }

    public @Nullable ClassInfo info(int index) {
        ClassInfo.Header header = header(index);
        if (header == null) {
            return null;
        }
        if (bodies[index] == bodies[index + 1]) {
            return new ClassInfo(header, null, null, null, null, List.of(), null, List.of(), List.of(), List.of(),
                    List.of(), List.of(), List.of(), List.of(), false);
        }
        return new Decoder(bodies[index]).info(header, (headers[index * HEADER] & DEPRECATED) != 0);
    }

    /**
     * What the class's code uses, as far as this index recorded it. {@link SourceIndex#uses(String)} can read the class
     * again to fill in what was left out.
     *
     * @return null when the source has no such class
     */
    public @Nullable ClassUses uses(String className) {
        int at = indexOf(className);
        return at < 0 ? null : uses(at);
    }

    ClassUses uses(int index) {
        List<String> types = strings(uses.types.get(index));
        int[] members = uses.members.get(index);
        List<String> strings = strings(uses.strings.get(index));
        if (types.isEmpty() && members.length == 0 && strings.isEmpty()) {
            return ClassUses.NONE;
        }
        List<ClassUses.MemberUse> out = new ArrayList<>(members.length);
        for (int member : members) {
            int at = member * MEMBER;
            out.add(new ClassUses.MemberUse(name(uses.table[at]), name(uses.table[at + 1]),
                    descriptor(uses.table[at + 2])));
        }
        return new ClassUses(types, Collections.unmodifiableList(out), strings);
    }

    /**
     * Whether {@code className} carries the annotation, as {@link #annotated} counts it.
     *
     * @param descriptor such as {@code Lnet/minecraftforge/fml/common/Mod;}
     */
    public boolean hasAnnotation(String className, String descriptor) {
        int[] found = annotated.get(descriptor);
        if (found == null) {
            return false;
        }
        int at = classes.indexOf(className);
        return at >= 0 && Arrays.binarySearch(found, at) >= 0;
    }

    /**
     * Whether the class at {@code index} carries the annotation, as {@link #annotated} counts it.
     *
     * @param descriptor such as {@code Lnet/minecraftforge/fml/common/Mod;}
     */
    boolean hasAnnotation(int index, String descriptor) {
        int[] found = annotated.get(descriptor);
        return found != null && Arrays.binarySearch(found, index) >= 0;
    }

    /**
     * Classes carrying the annotation on themselves, a member, a parameter, a record component or a type use, or nested
     * in an annotation there, in index order.
     *
     * @param descriptor such as {@code Lnet/minecraftforge/fml/common/Mod;}
     */
    public List<String> annotated(String descriptor) {
        int[] found = annotated.get(descriptor);
        if (found == null) {
            return List.of();
        }
        List<String> out = new ArrayList<>(found.length);
        for (int index : found) {
            out.add(classes.get(index));
        }
        return out;
    }

    /**
     * The indices of the classes {@link #annotated} names under any descriptor.
     */
    public BitSet annotatedClasses() {
        BitSet out = new BitSet(classes.size());
        annotated.valueStream().flatMapToInt(Arrays::stream).forEach(out::set);
        return out;
    }

    /**
     * Every annotation descriptor {@link #annotated} answers for.
     */
    public Set<String> annotations() {
        return Collections.unmodifiableSet(annotated.asMap().keySet());
    }

    /**
     * The indices {@link #annotated} names.
     */
    public BitSet annotatedBy(String descriptor) {
        BitSet out = new BitSet(classes.size());
        for (int index : annotated.getOrDefault(descriptor, Builder.NONE)) {
            out.set(index);
        }
        return out;
    }

    /**
     * The classes whose superclass or a direct interface is one of {@code types}, by internal name.
     */
    public BitSet extending(Collection<String> types) {
        return extending(nameIds(types));
    }

    /**
     * @param wanted from {@link #nameIds} of an index that shares this one's names
     */
    BitSet extending(IntSet wanted) {
        BitSet out = new BitSet(classes.size());
        if (wanted.isEmpty()) {
            return out;
        }
        for (int index = 0; index < classes.size(); index++) {
            int base = index * HEADER;
            if (headers[base] == UNREAD) {
                continue;
            }
            boolean found = headers[base + 2] != 0 && wanted.contains(nameIds[headers[base + 2] - 1]);
            for (int i = 0; !found && i < headers[base + 4]; i++) {
                found = wanted.contains(nameIds[interfaces[headers[base + 3] + i]]);
            }
            out.set(index, found);
        }
        return out;
    }

    /**
     * The classes whose {@link ClassUses#types} name {@code type}.
     */
    BitSet referencing(String type) {
        int id = local(type);
        return id < 0 ? new BitSet() : uses.types.holding(found -> found == id, classes.size());
    }

    /**
     * The classes whose {@link ClassUses#members} name the member.
     *
     * @param owner      the internal name of the class the code names, which can inherit the member
     * @param name       null for every member of the owner
     * @param descriptor null for every descriptor
     */
    BitSet using(String owner, @Nullable String name, @Nullable String descriptor) {
        int ownerId = local(owner);
        int nameId = name == null ? -1 : local(name);
        if (ownerId < 0 || name != null && nameId < 0) {
            return new BitSet();
        }
        BitSet wanted = new BitSet();
        for (int member = 0, at = 0; at < uses.table.length; member++,at += MEMBER) {
            if (uses.table[at] == ownerId
                    && (name == null || uses.table[at + 1] == nameId)
                    && (descriptor == null || descriptor(uses.table[at + 2]).equals(descriptor))) {
                wanted.set(member);
            }
        }
        return wanted.isEmpty() ? new BitSet() : uses.members.holding(wanted::get, classes.size());
    }

    /**
     * The classes with {@code text} as a whole string literal.
     */
    BitSet mentioning(String text) {
        int id = local(text);
        return id < 0 ? new BitSet() : uses.strings.holding(found -> found == id, classes.size());
    }

    /**
     * Whether the class at {@code index} had both its header and body read.
     */
    boolean isRead(int index) {
        return headers[index * HEADER] != UNREAD && bodies[index] < bodies[index + 1];
    }

    /**
     * The places of {@code types} in the pool this index resolves names through, which {@link #sharesNames} tells apart.
     */
    IntSet nameIds(Collection<String> types) {
        IntSet out = IntSet.create();
        for (String type : types) {
            int id = names.indexOf(type);
            if (id >= 0) {
                out.add(id);
            }
        }
        return out;
    }

    boolean sharesNames(CodeIndex other) {
        return names == other.names;
    }

    Local local() {
        return local.get();
    }

    /**
     * @return this source's id of the name, or -1
     */
    private int local(String name) {
        int id = names.indexOf(name);
        for (int i = 0; id >= 0 && i < nameIds.length; i++) {
            if (nameIds[i] == id) {
                return i;
            }
        }
        return -1;
    }

    boolean bound() {
        return names != null;
    }

    /**
     * The tables and streams, without the pools they resolve through.
     */
    void write(BytesWriter out) {
        out.constants(parts, IndexPart.class)
                .ints(headers)
                .ints(interfaces)
                .ints(bodies)
                .bytes(data)
                .map(annotated.asMap(), BytesWriter::text, BytesWriter::ints);
        uses.write(out);
    }

    /**
     * @return the names of {@code ids}, sorted
     */
    private List<String> strings(int[] ids) {
        String[] out = new String[ids.length];
        for (int i = 0; i < ids.length; i++) {
            out[i] = name(ids[i]);
        }
        Arrays.sort(out);
        return List.of(out);
    }

    private String name(int id) {
        return names.get(nameIds[id]);
    }

    private String descriptor(int id) {
        return descriptors.get(descriptorIds == null ? id : descriptorIds[id]);
    }

    private @Nullable String string(int id) {
        return id < 0 ? null : name(id);
    }

    /**
     * The merged pools of the sources freeze saw, and each source's ids into them, in freeze order.
     * The pack stores the ids with each source, so {@link #write} and {@link #read} hold the pools alone.
     */
    record Frozen(Pools pools, List<Ids> ids) {

        /**
         * A bound index drops its own pools, which the game would otherwise keep beside the merged ones.
         */
        CodeIndex bind(int source, CodeIndex code) {
            Ids own = ids.get(source);
            return new CodeIndex(code.parts, code.classes, code.headers, code.interfaces, code.bodies, code.data,
                    code.annotated, code.uses,
                    () -> {
                        throw new IllegalStateException("A frozen code index can't be frozen again");
                    },
                    pools.names, own.names, pools.descriptors, own.descriptors);
        }

    }

    /**
     * What each class's code uses.
     *
     * @param types   name ids
     * @param members places in {@code table}
     * @param strings name ids
     * @param table   each distinct member's owner name id, name id and descriptor id
     */
    private record Uses(IdLists types, IdLists members, IdLists strings, int[] table) {

        static Uses read(BytesReader in) {
            return new Uses(IdLists.read(in), IdLists.read(in), IdLists.read(in), in.ints());
        }

        void write(BytesWriter out) {
            types.write(out);
            members.write(out);
            strings.write(out);
            out.ints(table);
        }

    }

    /**
     * An ascending list of ids per class, each stored as its distance from the one before.
     *
     * @param starts per class, and one past the last: where its list starts in {@code data}, empty when nothing recorded
     *               the lists
     */
    private record IdLists(int[] starts, byte[] data) {

        static IdLists read(BytesReader in) {
            return new IdLists(in.ints(), in.bytes());
        }

        void write(BytesWriter out) {
            out.ints(starts).bytes(data);
        }

        int[] get(int index) {
            if (starts.length == 0 || starts[index] == starts[index + 1]) {
                return Builder.NONE;
            }
            BytesReader in = new BytesReader(data, starts[index], starts[index + 1] - starts[index]);
            int[] out = new int[in.varUnsignedInt()];
            int id = 0;
            for (int i = 0; i < out.length; i++) {
                out[i] = id += in.varUnsignedInt();
            }
            return out;
        }

        BitSet holding(IntPredicate wanted, int classes) {
            BitSet out = new BitSet(classes);
            BytesReader in = new BytesReader(data);
            for (int index = 0; index < starts.length - 1; index++) {
                if (starts[index] == starts[index + 1]) {
                    continue;
                }
                int id = 0;
                for (int i = in.varUnsignedInt(); i > 0; i--) {
                    id += in.varUnsignedInt();
                    if (wanted.test(id)) {
                        out.set(index);
                    }
                }
            }
            return out;
        }

    }

    /**
     * The merged pools every source resolves through.
     */
    record Pools(NamePool names, Descriptors descriptors) {

        static Pools read(BytesReader in) {
            NamePool names = NamePool.read(in);
            return new Pools(names, Descriptors.read(in, names, null));
        }

        void write(BytesWriter out) {
            names.write(out);
            descriptors.write(out);
        }

    }

    /**
     * Maps one source's name and descriptor ids into the merged pools.
     */
    record Ids(int[] names, int[] descriptors) {

        static Ids read(BytesReader in) {
            return new Ids(in.ints(), in.ints());
        }

        void write(BytesWriter out) {
            out.ints(names).ints(descriptors);
        }

    }

    /**
     * A source's own pools, which freeze merges. Names are sorted, and {@code rank} maps each id in the order the scan met
     * it to its place in {@code names}. Descriptors are tokens over those same ids.
     */
    record Local(NamePool names, int[] rank, Descriptors descriptors) {

        static Local read(BytesReader in) {
            NamePool names = NamePool.read(in);
            int[] rank = in.ints();
            return new Local(names, rank, Descriptors.read(in, names, rank));
        }

        void write(BytesWriter out) {
            names.write(out);
            out.ints(rank);
            descriptors.write(out);
        }

    }

    /**
     * Each descriptor as tokens over name ids: {@code L} and a varint name id for a class, one byte for anything else.
     * A string that isn't a well-formed descriptor is a 0 byte and the varint name id of the whole string.
     *
     * @param nameIds maps the tokens' name ids into {@code names}, null when they index it directly
     */
    record Descriptors(byte[] tokens, int[] offsets, NamePool names, int @Nullable [] nameIds) {

        static Descriptors read(BytesReader in, NamePool names, int @Nullable [] nameIds) {
            return new Descriptors(in.bytes(), in.ints(), names, nameIds);
        }

        int size() {
            return offsets.length - 1;
        }

        String get(int id) {
            BytesReader in = tokens(id);
            StringBuilder out = new StringBuilder(in.remaining() + 32);
            while (in.hasRemaining()) {
                byte token = in.int8();
                if (token == 'L' || token == 0) {
                    int value = in.varUnsignedInt();
                    String name = names.get(nameIds == null ? value : nameIds[value]);
                    if (token == 0) {
                        return name;
                    }
                    out.append('L').append(name).append(';');
                } else {
                    out.append((char) token);
                }
            }
            return out.toString();
        }

        void rewrite(int id, int[] map, BytesWriter out) {
            BytesReader in = tokens(id);
            while (in.hasRemaining()) {
                byte token = in.int8();
                out.int8(token);
                if (token == 'L' || token == 0) {
                    out.varUnsignedInt(map[in.varUnsignedInt()]);
                }
            }
        }

        void write(BytesWriter out) {
            out.bytes(tokens).ints(offsets);
        }

        private BytesReader tokens(int id) {
            return new BytesReader(tokens, offsets[id], offsets[id + 1] - offsets[id]);
        }

    }

    private static final class Builder {

        private static final int[] NONE = new int[0];
        private static final byte[] JAVA = ".java".getBytes(StandardCharsets.US_ASCII);

        private final Set<IndexPart> parts;
        private final boolean signatures;
        private final boolean constants;
        private final boolean exceptions;
        private final boolean parameterNames;
        private final boolean deprecations;
        private final boolean visibleAnnotations;
        private final boolean typeAnnotations;
        private final boolean parameterAnnotations;
        private final NamePool classes;
        private final ClassBytesScanner in;
        private final Utf8Table utf8s = new Utf8Table();

        /**
         * Each constant's {@link Utf8Table} key plus one, for the current class
         */
        private int[] keys = new int[512];

        private final int[] classAttributes = new int[ClassBytesScanner.ATTRIBUTES];
        private final int[] memberAttributes = new int[ClassBytesScanner.ATTRIBUTES];
        private final int[] componentAttributes = new int[ClassBytesScanner.ATTRIBUTES];
        private final int[] codeAttributes = new int[ClassBytesScanner.ATTRIBUTES];
        private final Obj2IntMap<String> ids = Obj2IntMap.create();
        private final List<String> pool = new ArrayList<>();
        private final Obj2IntMap<String> descriptorIds = Obj2IntMap.create();
        private final BytesWriter tokens = new BytesWriter();
        private final BytesWriter token = new BytesWriter();

        private int[] tokenOffsets = new int[256];

        private final int[] headers;

        private int[] interfaces = new int[256];

        private final int[] bodies;
        private final BytesWriter data = new BytesWriter();
        private final BytesWriter body = new BytesWriter();
        private final Obj2ObjMap<String, IntList> annotated = Obj2ObjMap.create();
        private final ObjSet<String> seen = ObjSet.create();
        /**
         * By descriptor id, the name ids of the classes it names
         */
        private final List<int[]> descriptorTypes = new ArrayList<>();
        private final IdListsBuilder types;
        private final IdListsBuilder memberUses;
        private final IdListsBuilder strings;
        /**
         * A member's name id over its descriptor id, to {@link #signatureIds}'s size as it came
         */
        private final Long2IntMap signatureIds = Long2IntMap.create();
        /**
         * An owner's name id over a {@link #signatureIds} value, to the member's place in {@link #table}
         */
        private final Long2IntMap memberIds = Long2IntMap.create();

        private int[] table = new int[256 * MEMBER];
        private int interfaceCount;
        private int nextBody;
        /**
         * Whether the attributes past the annotations and the nest are read. A class whose only malformed attribute is one
         * of those keeps the rest.
         */
        private boolean details;
        /**
         * Whether an annotation being read is on the class, a member or a type use, and not in an element's default
         */
        private boolean carried = true;

        Builder(Set<IndexPart> parts, NamePool classes, ClassBytesScanner in) {
            this.parts = parts;
            this.signatures = parts.contains(IndexPart.SIGNATURES);
            this.constants = parts.contains(IndexPart.CONSTANTS);
            this.exceptions = parts.contains(IndexPart.EXCEPTIONS);
            this.parameterNames = parts.contains(IndexPart.PARAMETER_NAMES);
            this.deprecations = parts.contains(IndexPart.DEPRECATIONS);
            this.visibleAnnotations = parts.contains(IndexPart.ANNOTATIONS);
            this.typeAnnotations = parts.contains(IndexPart.TYPE_ANNOTATIONS);
            this.parameterAnnotations = parts.contains(IndexPart.PARAMETER_ANNOTATIONS);
            this.classes = classes;
            this.in = in;
            this.headers = new int[classes.size() * HEADER];
            Arrays.fill(headers, UNREAD);
            this.bodies = new int[classes.size() + 1];
            this.types = new IdListsBuilder(parts.contains(IndexPart.REFERENCES) ? classes.size() : -1);
            this.memberUses = new IdListsBuilder(parts.contains(IndexPart.MEMBER_REFERENCES) ? classes.size() : -1);
            this.strings = new IdListsBuilder(parts.contains(IndexPart.STRINGS) ? classes.size() : -1);
        }

        /**
         * Adds the class the scanner has parsed. The whole header is checked before anything is recorded.
         *
         * @param annotations     whether the constant pool names an annotation attribute
         * @param typePresent whether it names a type annotation attribute
         */
        void add(int index, boolean annotations, boolean typePresent) {
            int thisName = in.thisName();
            in.validate(thisName);
            int access = in.access();
            int superName = in.superName();
            if (superName != 0) {
                in.validate(superName);
            }
            int count = in.interfaces();
            for (int i = 0; i < count; i++) {
                in.validate(in.interfaceName(i));
            }
            if (in.constants() > keys.length) {
                keys = new int[Math.max(keys.length * 2, in.constants())];
            } else {
                Arrays.fill(keys, 0, in.constants(), 0);
            }
            if (interfaceCount + count > interfaces.length) {
                interfaces = Arrays.copyOf(interfaces, Math.max(interfaces.length * 2, interfaceCount + count));
            }
            for (int i = 0; i < count; i++) {
                interfaces[interfaceCount + i] = name(in.interfaceName(i));
            }
            int base = index * HEADER;
            // Version, superclass id plus one, first interface and interface count
            headers[base + 1] = in.minor() << 16 | in.major();
            headers[base + 2] = superName == 0 ? 0 : name(superName) + 1;
            headers[base + 3] = interfaceCount;
            headers[base + 4] = count;
            interfaceCount += count;
            headers[base] = access;
            boolean detailed = !Collections.disjoint(parts, IndexPart.DETAILS);
            // A malformed attribute first costs the details, then the whole body
            if (!body(base, annotations, typePresent, detailed)) {
                CleanroomLog.bedrock()
                        .debug("Recording {} without the parts its malformed attributes hold", in.string(thisName));
                if (!detailed || !body(base, annotations, typePresent, false)) {
                    CleanroomLog.bedrock()
                            .warn("Recording only the header of {}, because its attributes are malformed",
                                    in.string(thisName));
                }
            }
            try {
                uses(index, name(thisName));
            } catch (IllegalArgumentException e) {
                CleanroomLog.bedrock()
                        .debug("Leaving out what {} uses, because its constants are malformed: {}", in.string(thisName),
                                e.getMessage());
                types.size = 0;
                memberUses.size = 0;
                strings.size = 0;
            }
            fillBodies(index);
            data.append(body);
            for (String descriptor : seen) {
                annotated.computeIfAbsent(descriptor, key -> IntList.create()).add(index);
            }
        }

        /**
         * Sorts the names, so the source's pool can be front-coded and merged at freeze.
         */
        CodeIndex build() {
            fillBodies(classes.size());
            Obj2ObjMap<String, int[]> annotatedArrays = Obj2ObjMap.create();
            annotated.forEach((descriptor, found) -> annotatedArrays.put(descriptor, found.toIntArray()));
            List<String> sorted = new ArrayList<>(pool);
            Collections.sort(sorted);
            // Where each id's name lands once sorted
            int[] rank = new int[pool.size()];
            for (int id = 0; id < rank.length; id++) {
                rank[id] = Collections.binarySearch(sorted, pool.get(id));
            }
            NamePool names = NamePool.of(sorted);
            Descriptors descriptors = new Descriptors(tokens.toArray(), Arrays.copyOf(tokenOffsets,
                            descriptorIds.size() + 1),
                    names, rank);
            Local local = new Local(names, rank, descriptors);
            Uses uses = new Uses(types.build(), memberUses.build(), strings.build(), Arrays.copyOf(table,
                            memberIds.size() * MEMBER));
            return new CodeIndex(parts, classes, headers, Arrays.copyOf(interfaces, interfaceCount), bodies,
                    data.toArray(), annotatedArrays, uses, () -> local, names, rank, descriptors, null);
        }

        /**
         * Classes left unread get empty bodies.
         */
        private void fillBodies(int through) {
            for (; nextBody <= through; nextBody++) {
                bodies[nextBody] = data.size();
            }
        }

        /**
         * @return false when an attribute is malformed, which leaves the body empty
         */
        private boolean body(int base, boolean annotations, boolean typeAnnotations, boolean details) {
            this.details = details;
            body.reset();
            seen.clear();
            try {
                body(base, annotations, typeAnnotations);
                return true;
            } catch (IllegalArgumentException e) {
                body.reset();
                seen.clear();
                return false;
            }
        }

        private void body(int base, boolean present, boolean typePresent) {
            // An element's attributes are read, and so checked, only when a part needs one of them
            boolean annotated = present && (visibleAnnotations || typeAnnotations);
            boolean nest = parts.contains(IndexPart.NEST);
            attributes(classAttributes, in.classAttributes(), details || nest || annotated,
                    ClassBytesScanner.CLASS_OR_MEMBER);
            if (signatures) {
                nullable(text(detail(classAttributes, ClassBytesScanner.SIGNATURE)));
            }
            if (parts.contains(IndexPart.SOURCE)) {
                sourceFile(text(detail(classAttributes, ClassBytesScanner.SOURCE_FILE)));
            }
            if (nest) {
                nest(present, annotated);
            }
            annotations(classAttributes, present);
            if (parts.contains(IndexPart.MEMBERS)) {
                body.varUnsignedInt(in.fields());
                for (int i = 0; i < in.fields(); i++) {
                    member(in.field(i), annotated, ClassBytesScanner.CLASS_OR_MEMBER);
                    if (signatures) {
                        nullable(text(detail(memberAttributes, ClassBytesScanner.SIGNATURE)));
                    }
                    if (constants) {
                        constant(detail(memberAttributes, ClassBytesScanner.CONSTANT_VALUE));
                    }
                    annotations(memberAttributes, present);
                }
                body.varUnsignedInt(in.methods());
                for (int i = 0; i < in.methods(); i++) {
                    member(in.method(i), annotated, ClassBytesScanner.METHOD);
                    if (signatures) {
                        nullable(text(detail(memberAttributes, ClassBytesScanner.SIGNATURE)));
                    }
                    if (constants) {
                        elementDefault(detail(memberAttributes, ClassBytesScanner.ANNOTATION_DEFAULT));
                    }
                    if (exceptions) {
                        classList(detail(memberAttributes, ClassBytesScanner.EXCEPTIONS));
                    }
                    annotations(memberAttributes, present);
                    if (typeAnnotations) {
                        codeAnnotations(typePresent ? detail(memberAttributes, ClassBytesScanner.CODE) : 0);
                    }
                    if (parameterAnnotations) {
                        parameters(present && details);
                    }
                    if (parameterNames) {
                        parameterNames(detail(memberAttributes, ClassBytesScanner.METHOD_PARAMETERS));
                    }
                }
            }
            if (deprecations && detail(classAttributes, ClassBytesScanner.DEPRECATED) != 0) {
                headers[base] |= DEPRECATED;
            }
        }

        /**
         * Most source files are the outermost class's name and {@code .java}, which costs no name.
         */
        private void sourceFile(int utf8) {
            if (utf8 == 0) {
                body.varUnsignedInt(0);
                return;
            }
            int type = in.thisName();
            int from = in.utf8Start(type);
            int end = from + in.utf8Length(type);
            for (int i = from; i < end; i++) {
                if (in.data[i] == '/') {
                    from = i + 1;
                } else if (in.data[i] == '$') {
                    end = i;
                }
            }
            int file = in.utf8Start(utf8);
            int split = file + end - from;
            boolean usual = in.utf8Length(utf8) == end - from + JAVA.length
                    && Arrays.equals(in.data, from, end, in.data, file, split)
                    && Arrays.equals(in.data, split, split + JAVA.length, JAVA, 0, JAVA.length);
            // 0 is no source file, 1 the usual name, and the rest a name id plus 2
            body.varUnsignedInt(usual ? 1 : name(utf8) + 2);
        }

        /**
         * @return where the attribute's payload starts, or 0 when it is absent or left out
         */
        private int detail(int[] attributes, int kind) {
            return details ? attributes[kind] : 0;
        }

        private void nest(boolean present, boolean annotated) {
            int at = classAttributes[ClassBytesScanner.ENCLOSING_METHOD];
            if (at == 0) {
                nullable(0);
                nullable(0);
            } else {
                int type = in.className(in.u2(at));
                int method = in.u2(at + 2);
                if (method == 0) {
                    nullable(type);
                    nullable(0);
                } else {
                    int entry = in.constant(method, RawClassReader.TAG_NAME_AND_TYPE);
                    int name = in.utf8(in.u2(entry + 1));
                    int descriptor = in.utf8(in.u2(entry + 3));
                    nullable(type);
                    nullable(name);
                    body.varUnsignedInt(descriptorId(descriptor));
                }
            }
            at = classAttributes[ClassBytesScanner.INNER_CLASSES];
            int count = count(at);
            body.varUnsignedInt(count);
            for (int i = 0; i < count; i++) {
                int entry = at + 2 + 8 * i;
                body.varUnsignedInt(name(in.className(in.u2(entry))));
                int outer = in.u2(entry + 2);
                nullable(outer == 0 ? 0 : in.className(outer));
                int simple = in.u2(entry + 4);
                nullable(simple == 0 ? 0 : in.utf8(simple));
                body.varUnsignedInt(in.u2(entry + 6));
            }
            at = classAttributes[ClassBytesScanner.NEST_HOST];
            nullable(at == 0 ? 0 : in.className(in.u2(at)));
            classList(classAttributes[ClassBytesScanner.NEST_MEMBERS]);
            classList(classAttributes[ClassBytesScanner.PERMITTED_SUBCLASSES]);
            at = classAttributes[ClassBytesScanner.RECORD];
            count = count(at);
            int[] components = count == 0 ? NONE : new int[count];
            int next = at + 2;
            for (int i = 0; i < count; i++) {
                components[i] = next;
                in.utf8(in.u2(next));
                in.utf8(in.u2(next + 2));
                next = in.skipAttributes(next + 4);
            }
            body.varUnsignedInt(count);
            for (int component : components) {
                body.varUnsignedInt(name(in.u2(component)));
                body.varUnsignedInt(descriptorId(in.u2(component + 2)));
                attributes(componentAttributes, component + 4, details || annotated, ClassBytesScanner.CLASS_OR_MEMBER);
                if (signatures) {
                    nullable(text(detail(componentAttributes, ClassBytesScanner.SIGNATURE)));
                }
                annotations(componentAttributes, present);
            }
        }

        private void attributes(int[] into, int position, boolean needed, int owner) {
            if (needed) {
                in.attributes(position, into, owner);
            } else {
                Arrays.fill(into, 0);
            }
        }

        /**
         * A field's or method's access, name and descriptor. Its attributes go into {@link #memberAttributes}.
         */
        private void member(int at, boolean annotated, int owner) {
            attributes(memberAttributes, at + 6, details || annotated, owner);
            boolean deprecated = deprecations && detail(memberAttributes, ClassBytesScanner.DEPRECATED) != 0;
            body.varUnsignedInt(in.u2(at) | (deprecated ? DEPRECATED : 0));
            body.varUnsignedInt(name(in.utf8(in.u2(at + 2))));
            body.varUnsignedInt(descriptorId(in.utf8(in.u2(at + 4))));
        }

        /**
         * An annotation element's default, whose nested annotations the class doesn't carry.
         */
        private void elementDefault(int at) {
            if (at == 0) {
                body.int8(0);
                return;
            }
            in.at = at;
            carried = false;
            try {
                value();
            } finally {
                carried = true;
            }
        }

        private void parameterNames(int at) {
            int count = at == 0 ? 0 : in.u1(at);
            body.varUnsignedInt(count);
            for (int i = 0; i < count; i++) {
                int name = in.u2(at + 1 + 4 * i);
                nullable(name == 0 ? 0 : in.utf8(name));
                body.varUnsignedInt(in.u2(at + 3 + 4 * i));
            }
        }

        /**
         * @param at of a {@code Code} attribute, or 0 without one
         */
        private void codeAnnotations(int at) {
            int codeLength = 0;
            if (at == 0) {
                Arrays.fill(codeAttributes, 0);
            } else {
                codeLength = in.u4(at + 4);
                int handlers = at + 8 + codeLength;
                in.attributes(handlers + 2 + 8 * in.u2(handlers), codeAttributes, ClassBytesScanner.CODE_ATTRIBUTE);
            }
            typeAnnotations(codeAttributes, codeLength);
        }

        private void uses(int index, int self) {
            boolean named = types.records();
            boolean members = memberUses.records();
            for (int constant = 1; constant < in.constants(); constant++) {
                int tag = in.tag(constant);
                if (tag == 0) {
                    continue;
                }
                // One malformed constant throws, which drops all the class's uses
                in.check(constant);
                int at = in.constant(constant) + 1;
                switch (tag) {
                    case RawClassReader.TAG_CLASS -> {
                        if (named) {
                            int type = in.u2(at);
                            // An array class is named by its descriptor
                            if (in.u1(in.utf8Start(type)) == '[') {
                                typesOf(type, self);
                            } else {
                                type(name(type), self);
                            }
                        }
                    }
                    case RawClassReader.TAG_METHOD_TYPE -> {
                        if (named) {
                            typesOf(in.u2(at), self);
                        }
                    }
                    case RawClassReader.TAG_NAME_AND_TYPE -> {
                        if (named) {
                            typesOf(in.u2(at + 2), self);
                        }
                    }
                    case RawClassReader.TAG_FIELDREF, RawClassReader.TAG_METHODREF,
                            RawClassReader.TAG_INTERFACE_METHODREF -> {
                        if (members) {
                            int signature = in.constant(in.u2(at + 2)) + 1;
                            memberUses.add(memberUse(name(in.className(in.u2(at))), name(in.u2(signature)),
                                    descriptorId(in.u2(signature + 2))));
                        }
                    }
                    case RawClassReader.TAG_STRING -> {
                        if (strings.records()) {
                            strings.add(name(in.u2(at)));
                        }
                    }
                    default -> { }
                }
            }
            if (named) {
                for (int i = 0; i < in.fields(); i++) {
                    typesOf(in.utf8(in.u2(in.field(i) + 4)), self);
                }
                for (int i = 0; i < in.methods(); i++) {
                    typesOf(in.utf8(in.u2(in.method(i) + 4)), self);
                }
            }
            types.end(index);
            memberUses.end(index);
            strings.end(index);
        }

        private void typesOf(int descriptor, int self) {
            for (int type : descriptorTypes.get(descriptorId(descriptor))) {
                type(type, self);
            }
        }

        private void type(int name, int self) {
            if (name != self) {
                types.add(name);
            }
        }

        private int memberUse(int owner, int name, int descriptor) {
            // The map only grows for a new key, so an unchanged size means the key was known
            int signature = signatureIds.size();
            int known = signatureIds.putIfAbsent((long) name << 32 | descriptor, signature);
            if (signatureIds.size() == signature) {
                signature = known;
            }
            int id = memberIds.size();
            known = memberIds.putIfAbsent((long) owner << 32 | signature, id);
            if (memberIds.size() == id) {
                return known;
            }
            int at = id * MEMBER;
            if (at == table.length) {
                table = Arrays.copyOf(table, at * 2);
            }
            table[at] = owner;
            table[at + 1] = name;
            table[at + 2] = descriptor;
            return id;
        }

        private void annotations(int[] attributes, boolean present) {
            if (visibleAnnotations) {
                annotations(present ? attributes[ClassBytesScanner.VISIBLE_ANNOTATIONS] : 0,
                        present ? attributes[ClassBytesScanner.INVISIBLE_ANNOTATIONS] : 0);
            }
            if (typeAnnotations) {
                if (present) {
                    typeAnnotations(attributes, -1);
                } else {
                    body.varUnsignedInt(0);
                }
            }
        }

        /**
         * @param visible   where the count of the visible annotations is, or 0 without any
         * @param invisible the same for the invisible ones
         */
        private void annotations(int visible, int invisible) {
            int shown = count(visible);
            int hidden = count(invisible);
            body.varUnsignedInt(shown + hidden);
            in.at = visible + 2;
            for (int i = 0; i < shown; i++) {
                annotation(true);
            }
            in.at = invisible + 2;
            for (int i = 0; i < hidden; i++) {
                annotation(false);
            }
        }

        /**
         * @param codeLength of the code the attributes belong to, or -1 outside code
         */
        private void typeAnnotations(int[] attributes, int codeLength) {
            int visible = attributes[ClassBytesScanner.VISIBLE_TYPE_ANNOTATIONS];
            int invisible = attributes[ClassBytesScanner.INVISIBLE_TYPE_ANNOTATIONS];
            int shown = count(visible);
            int hidden = count(invisible);
            body.varUnsignedInt(shown + hidden);
            in.at = visible + 2;
            for (int i = 0; i < shown; i++) {
                typeAnnotation(true, codeLength);
            }
            in.at = invisible + 2;
            for (int i = 0; i < hidden; i++) {
                typeAnnotation(false, codeLength);
            }
        }

        private void parameters(boolean present) {
            int[] visible = parameterStarts(present
                            ? memberAttributes[ClassBytesScanner.VISIBLE_PARAMETER_ANNOTATIONS]
                            : 0);
            int[] invisible = parameterStarts(present
                            ? memberAttributes[ClassBytesScanner.INVISIBLE_PARAMETER_ANNOTATIONS]
                            : 0);
            int count = Math.max(visible.length, invisible.length);
            body.varUnsignedInt(count);
            for (int i = 0; i < count; i++) {
                annotations(i < visible.length ? visible[i] : 0, i < invisible.length ? invisible[i] : 0);
            }
        }

        /**
         * @return where each parameter's annotation count is
         */
        private int[] parameterStarts(int at) {
            if (at == 0) {
                return NONE;
            }
            int[] out = new int[in.u1(at)];
            in.at = at + 1;
            for (int i = 0; i < out.length; i++) {
                out[i] = in.at;
                in.skipAnnotations();
            }
            return out;
        }

        private void annotation(boolean visible) {
            int key = key(in.utf8(in.next2()));
            seen.add(utf8s.text[key]);
            body.varUnsignedInt(descriptorOf(key));
            body.int8(visible ? 1 : 0);
            elements();
        }

        private void typeAnnotation(boolean visible, int codeLength) {
            long target = in.typeTarget(codeLength);
            body.varUnsignedInt((int) (target >>> 32));
            body.varUnsignedInt((int) (target >>> 16) & 0xFFFF);
            body.varUnsignedInt((int) target & 0xFFFF);
            int steps = in.next1();
            body.varUnsignedInt(steps);
            for (int i = 0; i < steps; i++) {
                int kind = in.next1();
                int argument = in.next1();
                if (kind > 3) {
                    throw ClassBytesScanner.malformed("unknown type path kind");
                }
                body.int8(kind);
                // Only a step into a type argument has an index
                body.varUnsignedInt(kind == 3 ? argument : 0);
            }
            annotation(visible);
        }

        private void elements() {
            int count = in.next2();
            body.varUnsignedInt(count);
            for (int i = 0; i < count; i++) {
                body.varUnsignedInt(name(in.utf8(in.next2())));
                value();
            }
        }

        private void value() {
            int tag = in.next1();
            body.int8(tag);
            switch (tag) {
                case 'Z' -> body.varSignedInt(intConstant() != 0 ? 1 : 0);
                case 'B' -> body.varSignedInt((byte) intConstant());
                case 'C' -> body.varSignedInt((char) intConstant());
                case 'S' -> body.varSignedInt((short) intConstant());
                case 'I' -> body.varSignedInt(intConstant());
                case 'J' -> body.varSignedLong(in.u8(in.constant(in.next2(), RawClassReader.TAG_LONG) + 1));
                case 'F' -> body.varSignedInt(in.u4(in.constant(in.next2(), RawClassReader.TAG_FLOAT) + 1));
                case 'D' -> body.varSignedLong(in.u8(in.constant(in.next2(), RawClassReader.TAG_DOUBLE) + 1));
                case 's' -> body.varUnsignedInt(name(in.utf8(in.next2())));
                case 'e' -> {
                    int type = in.utf8(in.next2());
                    int constant = in.utf8(in.next2());
                    body.varUnsignedInt(descriptorId(type));
                    body.varUnsignedInt(name(constant));
                }
                case 'c' -> body.varUnsignedInt(descriptorId(in.utf8(in.next2())));
                case '@' -> {
                    int key = key(in.utf8(in.next2()));
                    if (carried) {
                        seen.add(utf8s.text[key]);
                    }
                    body.varUnsignedInt(descriptorOf(key));
                    elements();
                }
                case '[' -> {
                    int count = in.next2();
                    body.varUnsignedInt(count);
                    for (int i = 0; i < count; i++) {
                        value();
                    }
                }
                default -> throw ClassBytesScanner.malformed("unknown annotation value tag");
            }
        }

        private int intConstant() {
            return in.u4(in.constant(in.next2(), RawClassReader.TAG_INTEGER) + 1);
        }

        /**
         * @param at of a {@code ConstantValue} attribute, or 0 without one
         */
        private void constant(int at) {
            if (at == 0) {
                body.int8(0);
                return;
            }
            int index = in.u2(at);
            int entry = in.constant(index);
            switch (in.tag(index)) {
                case RawClassReader.TAG_INTEGER -> {
                    body.int8('I');
                    body.varSignedInt(in.u4(entry + 1));
                }
                case RawClassReader.TAG_LONG -> {
                    body.int8('J');
                    body.varSignedLong(in.u8(entry + 1));
                }
                case RawClassReader.TAG_FLOAT -> {
                    body.int8('F');
                    body.varSignedInt(in.u4(entry + 1));
                }
                case RawClassReader.TAG_DOUBLE -> {
                    body.int8('D');
                    body.varSignedLong(in.u8(entry + 1));
                }
                case RawClassReader.TAG_STRING -> {
                    int string = in.utf8(in.u2(entry + 1));
                    body.int8('s');
                    body.varUnsignedInt(name(string));
                }
                default -> throw ClassBytesScanner.malformed("not a constant value");
            }
        }

        /**
         * @param at of an attribute that starts with a count, or 0 without one
         */
        private int count(int at) {
            return at == 0 ? 0 : in.u2(at);
        }

        /**
         * @param at of an attribute holding one UTF-8 index, or 0 without one
         * @return the UTF-8 constant, or 0
         */
        private int text(int at) {
            return at == 0 ? 0 : in.utf8(in.u2(at));
        }

        private void classList(int at) {
            int count = count(at);
            body.varUnsignedInt(count);
            for (int i = 0; i < count; i++) {
                body.varUnsignedInt(name(in.className(in.u2(at + 2 + 2 * i))));
            }
        }

        /**
         * @param utf8 a UTF-8 constant, or 0 for none
         */
        private void nullable(int utf8) {
            body.varUnsignedInt(utf8 == 0 ? 0 : name(utf8) + 1);
        }

        private int key(int utf8) {
            // Each constant is looked up in the table once per class
            int key = keys[utf8] - 1;
            if (key < 0) {
                key = utf8s.key(in, utf8);
                keys[utf8] = key + 1;
            }
            return key;
        }

        private int name(int utf8) {
            int key = key(utf8);
            int id = utf8s.names[key];
            if (id < 0) {
                utf8s.names[key] = id = id(utf8s.text[key]);
            }
            return id;
        }

        private int descriptorId(int utf8) {
            return descriptorOf(key(utf8));
        }

        private int descriptorOf(int key) {
            int id = utf8s.descriptors[key];
            if (id < 0) {
                utf8s.descriptors[key] = id = descriptor(utf8s.text[key]);
            }
            return id;
        }

        private int id(String string) {
            int id = ids.getOrDefault(string, -1);
            if (id < 0) {
                id = pool.size();
                ids.put(string, id);
                pool.add(string);
            }
            return id;
        }

        private int descriptor(String descriptor) {
            int id = descriptorIds.getOrDefault(descriptor, -1);
            if (id >= 0) {
                return id;
            }
            id = descriptorIds.size();
            descriptorIds.put(descriptor, id);
            token.reset();
            IntList named = IntList.create();
            // Not a well-formed descriptor, so it is stored whole as a name
            if (!tokenize(descriptor, named)) {
                token.reset();
                named.clear();
                token.int8(0);
                token.varUnsignedInt(id(descriptor));
            }
            tokens.append(token);
            descriptorTypes.add(named.isEmpty() ? NONE : named.toIntArray());
            if (id + 1 >= tokenOffsets.length) {
                tokenOffsets = Arrays.copyOf(tokenOffsets, tokenOffsets.length * 2);
            }
            tokenOffsets[id + 1] = tokens.size();
            return id;
        }

        private boolean tokenize(String descriptor, IntList named) {
            for (int i = 0; i < descriptor.length(); i++) {
                char c = descriptor.charAt(i);
                if (c == 'L') {
                    int end = descriptor.indexOf(';', i);
                    if (end < 0) {
                        return false;
                    }
                    int name = id(descriptor.substring(i + 1, end));
                    named.add(name);
                    token.int8('L');
                    token.varUnsignedInt(name);
                    i = end;
                } else if (PRIMITIVES.indexOf(c) >= 0) {
                    token.int8(c);
                } else {
                    return false;
                }
            }
            return !descriptor.isEmpty();
        }

    }

    private static final class IdListsBuilder {

        private final BytesWriter data = new BytesWriter();
        private final int[] starts;

        private int[] ids = new int[256];
        private int size;
        private int next;

        /**
         * @param classes -1 to record nothing
         */
        IdListsBuilder(int classes) {
            this.starts = new int[classes + 1];
        }

        boolean records() {
            return starts.length != 0;
        }

        void add(int id) {
            if (size == ids.length) {
                ids = Arrays.copyOf(ids, size * 2);
            }
            ids[size++] = id;
        }

        /**
         * Ends the list of the class at {@code index}. Classes left out in between get empty lists.
         */
        void end(int index) {
            fill(index);
            if (size == 0) {
                return;
            }
            Arrays.sort(ids, 0, size);
            int distinct = 1;
            for (int i = 1; i < size; i++) {
                if (ids[i] != ids[distinct - 1]) {
                    ids[distinct++] = ids[i];
                }
            }
            data.varUnsignedInt(distinct);
            int last = 0;
            for (int i = 0; i < distinct; i++) {
                data.varUnsignedInt(ids[i] - last);
                last = ids[i];
            }
            size = 0;
        }

        IdLists build() {
            fill(starts.length - 1);
            return new IdLists(starts, data.toArray());
        }

        private void fill(int through) {
            for (; next <= through && next < starts.length; next++) {
                starts[next] = data.size();
            }
        }

    }

    /**
     * The distinct UTF-8 constants one source's classes name, keyed by their bytes, so a name seen before costs no
     * {@code String}.
     */
    private static final class Utf8Table {

        /**
         * Open-addressed keys plus one, at most half full
         */
        private int[] slots = new int[1 << 11];
        private byte[] bytes = new byte[1 << 14];
        private int[] starts = new int[(1 << 10) + 1];
        private int[] hashes = new int[1 << 10];
        String[] text = new String[1 << 10];
        /**
         * By key, the name and descriptor ids, -1 until assigned
         */
        int[] names = new int[1 << 10];
        int[] descriptors = new int[1 << 10];
        private int size;

        int key(ClassBytesScanner in, int utf8) {
            int from = in.utf8Start(utf8);
            int length = in.utf8Length(utf8);
            int hash = 0;
            for (int i = from; i < from + length; i++) {
                hash = 31 * hash + in.data[i];
            }
            int mask = slots.length - 1;
            int slot = Hashing.mix(hash) & mask;
            for (; slots[slot] != 0; slot = slot + 1 & mask) {
                int key = slots[slot] - 1;
                if (hashes[key] == hash
                        && Arrays.equals(bytes, starts[key], starts[key + 1], in.data, from, from + length)) {
                    return key;
                }
            }
            // Decoding first keeps a malformed constant out of the table
            String decoded = in.string(utf8);
            int key = size++;
            if (size == hashes.length) {
                hashes = Arrays.copyOf(hashes, size * 2);
                starts = Arrays.copyOf(starts, size * 2 + 1);
                text = Arrays.copyOf(text, size * 2);
                names = Arrays.copyOf(names, size * 2);
                descriptors = Arrays.copyOf(descriptors, size * 2);
            }
            int end = starts[key] + length;
            if (end > bytes.length) {
                bytes = Arrays.copyOf(bytes, Math.max(bytes.length * 2, end));
            }
            System.arraycopy(in.data, from, bytes, starts[key], length);
            starts[key + 1] = end;
            hashes[key] = hash;
            text[key] = decoded;
            names[key] = -1;
            descriptors[key] = -1;
            slots[slot] = key + 1;
            if (size * 2 > slots.length) {
                grow();
            }
            return key;
        }

        private void grow() {
            slots = new int[slots.length * 2];
            int mask = slots.length - 1;
            for (int key = 0; key < size; key++) {
                int slot = Hashing.mix(hashes[key]) & mask;
                while (slots[slot] != 0) {
                    slot = slot + 1 & mask;
                }
                slots[slot] = key + 1;
            }
        }

    }

    // Reads what Builder.body wrote, in the same order and with the same parts
    private final class Decoder extends BytesReader {

        Decoder(int at) {
            super(CodeIndex.this.data, at);
        }

        ClassInfo info(ClassInfo.Header header, boolean deprecated) {
            String signature = parts.contains(IndexPart.SIGNATURES) ? nullable() : null;
            String sourceFile = parts.contains(IndexPart.SOURCE) ? sourceFile(header.internalName()) : null;
            String enclosingClass = null;
            String enclosingMethod = null;
            List<ClassInfo.InnerClass> inner = List.of();
            String nestHost = null;
            List<String> nestMembers = List.of();
            List<String> permitted = List.of();
            List<ClassInfo.Member> components = List.of();
            if (parts.contains(IndexPart.NEST)) {
                enclosingClass = nullable();
                enclosingMethod = nullable();
                if (enclosingMethod != null) {
                    enclosingMethod += descriptor(varUnsignedInt());
                }
                ClassInfo.InnerClass[] innerClasses = new ClassInfo.InnerClass[varUnsignedInt()];
                for (int i = 0; i < innerClasses.length; i++) {
                    innerClasses[i] = new ClassInfo.InnerClass(name(varUnsignedInt()), nullable(), nullable(),
                            varUnsignedInt());
                }
                inner = List.of(innerClasses);
                nestHost = nullable();
                nestMembers = strings();
                permitted = strings();
                List<ClassInfo.Member> read = new ArrayList<>();
                for (int i = varUnsignedInt(); i > 0; i--) {
                    String name = name(varUnsignedInt());
                    String descriptor = descriptor(varUnsignedInt());
                    String componentSignature = parts.contains(IndexPart.SIGNATURES) ? nullable() : null;
                    List<ClassInfo.Annotation> annotations = annotations();
                    List<ClassInfo.TypeAnnotation> typeAnnotations = typeAnnotations();
                    read.add(new ClassInfo.Member(0, name, descriptor, componentSignature, null, List.of(), annotations,
                            typeAnnotations, List.of(), List.of(), false));
                }
                components = Collections.unmodifiableList(read);
            }
            List<ClassInfo.Annotation> annotations = annotations();
            List<ClassInfo.TypeAnnotation> typeAnnotations = typeAnnotations();
            List<ClassInfo.Member> fields = List.of();
            List<ClassInfo.Member> methods = List.of();
            if (parts.contains(IndexPart.MEMBERS)) {
                fields = members(false);
                methods = members(true);
            }
            return new ClassInfo(header, signature, sourceFile, enclosingClass, enclosingMethod, inner, nestHost,
                    nestMembers, permitted, components, annotations, typeAnnotations, fields, methods, deprecated);
        }

        private @Nullable String sourceFile(String className) {
            int file = varUnsignedInt();
            if (file != 1) {
                return string(file - 2);
            }
            int end = className.indexOf('$', className.lastIndexOf('/') + 1);
            return className.substring(className.lastIndexOf('/') + 1, end < 0 ? className.length() : end) + ".java";
        }

        private List<ClassInfo.Member> members(boolean methods) {
            int count = varUnsignedInt();
            List<ClassInfo.Member> out = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                int access = varUnsignedInt();
                String name = name(varUnsignedInt());
                String descriptor = descriptor(varUnsignedInt());
                String signature = parts.contains(IndexPart.SIGNATURES) ? nullable() : null;
                Object constant = null;
                if (parts.contains(IndexPart.CONSTANTS)) {
                    int tag = unsignedInt8();
                    constant = tag == 0 ? null : value(tag, true);
                }
                List<String> exceptions = methods && parts.contains(IndexPart.EXCEPTIONS) ? strings() : List.of();
                List<ClassInfo.Annotation> annotations = annotations();
                List<ClassInfo.TypeAnnotation> typeAnnotations = typeAnnotations();
                if (methods) {
                    List<ClassInfo.TypeAnnotation> inCode = typeAnnotations();
                    if (!inCode.isEmpty()) {
                        typeAnnotations = Stream.concat(typeAnnotations.stream(), inCode.stream()).toList();
                    }
                }
                List<List<ClassInfo.Annotation>> parameters = List.of();
                if (methods && parts.contains(IndexPart.PARAMETER_ANNOTATIONS)) {
                    List<List<ClassInfo.Annotation>> read = new ArrayList<>();
                    for (int parameter = varUnsignedInt(); parameter > 0; parameter--) {
                        read.add(annotationList());
                    }
                    parameters = Collections.unmodifiableList(read);
                }
                List<ClassInfo.ParameterName> parameterNames = List.of();
                if (methods && parts.contains(IndexPart.PARAMETER_NAMES)) {
                    int size = varUnsignedInt();
                    ClassInfo.ParameterName[] names = new ClassInfo.ParameterName[size];
                    for (int parameter = 0; parameter < size; parameter++) {
                        names[parameter] = new ClassInfo.ParameterName(nullable(), varUnsignedInt());
                    }
                    parameterNames = List.of(names);
                }
                out.add(new ClassInfo.Member(access & ACCESS, name, descriptor, signature, constant, exceptions,
                        annotations, typeAnnotations, parameters, parameterNames, (access & DEPRECATED) != 0));
            }
            return Collections.unmodifiableList(out);
        }

        private List<ClassInfo.Annotation> annotations() {
            return parts.contains(IndexPart.ANNOTATIONS) ? annotationList() : List.of();
        }

        private List<ClassInfo.Annotation> annotationList() {
            int count = varUnsignedInt();
            if (count == 0) {
                return List.of();
            }
            List<ClassInfo.Annotation> out = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                out.add(annotation());
            }
            return Collections.unmodifiableList(out);
        }

        private ClassInfo.Annotation annotation() {
            String descriptor = descriptor(varUnsignedInt());
            boolean visible = booleanValue();
            return new ClassInfo.Annotation(descriptor, visible, elements(visible));
        }

        private List<ClassInfo.TypeAnnotation> typeAnnotations() {
            if (!parts.contains(IndexPart.TYPE_ANNOTATIONS)) {
                return List.of();
            }
            int count = varUnsignedInt();
            if (count == 0) {
                return List.of();
            }
            List<ClassInfo.TypeAnnotation> out = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                int target = varUnsignedInt();
                int index = varUnsignedInt();
                int bound = varUnsignedInt();
                StringBuilder path = new StringBuilder();
                for (int step = varUnsignedInt(); step > 0; step--) {
                    int kind = int8();
                    int argument = varUnsignedInt();
                    switch (kind) {
                        case 0 -> path.append('[');
                        case 1 -> path.append('.');
                        case 2 -> path.append('*');
                        default -> path.append(argument).append(';');
                    }
                }
                out.add(new ClassInfo.TypeAnnotation(target, index, bound, path.toString(), annotation()));
            }
            return Collections.unmodifiableList(out);
        }

        private Map<String, Object> elements(boolean visible) {
            int count = varUnsignedInt();
            Obj2ObjOrderedMap<String, Object> out = Obj2ObjMap.linked(count);
            for (int i = 0; i < count; i++) {
                String name = name(varUnsignedInt());
                out.put(name, value(unsignedInt8(), visible));
            }
            return Collections.unmodifiableMap(out.asMap());
        }

        private Object value(int tag, boolean visible) {
            return switch (tag) {
                case 'Z' -> varSignedInt() != 0;
                case 'B' -> (byte) varSignedInt();
                case 'C' -> (char) varSignedInt();
                case 'S' -> (short) varSignedInt();
                case 'I' -> varSignedInt();
                case 'J' -> varSignedLong();
                case 'F' -> Float.intBitsToFloat(varSignedInt());
                case 'D' -> Double.longBitsToDouble(varSignedLong());
                case 's' -> name(varUnsignedInt());
                case 'e' -> new ClassInfo.EnumValue(descriptor(varUnsignedInt()), name(varUnsignedInt()));
                case 'c' -> new ClassInfo.TypeValue(descriptor(varUnsignedInt()));
                case '@' -> {
                    String descriptor = descriptor(varUnsignedInt());
                    yield new ClassInfo.Annotation(descriptor, visible, elements(visible));
                }
                case '[' -> {
                    int count = varUnsignedInt();
                    List<Object> out = new ArrayList<>(count);
                    for (int i = 0; i < count; i++) {
                        out.add(value(unsignedInt8(), visible));
                    }
                    yield Collections.unmodifiableList(out);
                }
                default -> throw new IllegalStateException("Unknown value tag " + tag);
            };
        }

        private List<String> strings() {
            int count = varUnsignedInt();
            if (count == 0) {
                return List.of();
            }
            String[] out = new String[count];
            for (int i = 0; i < count; i++) {
                out[i] = name(varUnsignedInt());
            }
            return List.of(out);
        }

        private @Nullable String nullable() {
            return string(varUnsignedInt() - 1);
        }

    }

}
