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

import com.cleanroommc.cleanroom.boot.bedrock.Facets.OutsideUse;
import com.cleanroommc.cleanroom.boot.util.RawClassReader;
import com.cleanroommc.cleanroom.util.Named;
import com.cleanroommc.vectra.api.list.ints.IntList;
import com.cleanroommc.vectra.api.map.ints.Int2BooleanMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjSortedMap;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.classfile.ClassFile;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import java.util.function.IntConsumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Finds the mods with a {@code mod.json} that use what userdev hides from them, through the annotations Cleanroom's own
 * classes carry. Such a mod was compiled against Forge or an older Cleanroom. Reflection, string literals and Mixin's
 * string targets don't count.
 */
final class HiddenApi {

    private static final String HIDE = "Lcom/cleanroommc/cleanroom/util/HideFromUserdev;";
    private static final String EXPOSE = "Lcom/cleanroommc/cleanroom/util/ExposeToUserdev;";
    private static final String PACKAGE_INFO = "package-info";
    private static final int USERS = 3;

    private final SourceIndex index;
    /**
     * The replacement by class, by package with a trailing slash, or by {@link #member}
     */
    private final Obj2ObjMap<String, String> hidden = Obj2ObjMap.create();
    private final ObjSet<String> exposed = ObjSet.create();
    private final Obj2ObjMap<String, Optional<ClassInfo>> types = Obj2ObjMap.create();

    HiddenApi(SourceIndex index) {
        this.index = index;
        for (SourceScan scan : index.sources()) {
            if (scan.source().origin() == Source.Origin.GAME) {
                CodeIndex code = scan.code();
                for (String name : code.annotated(EXPOSE)) {
                    exposed.add(element(name));
                }
                for (String name : code.annotated(HIDE)) {
                    ClassInfo type = code.info(name);
                    if (type != null) {
                        mark(element(name), type.annotations());
                        type.fields().forEach(field -> mark(member(name, field), field.annotations()));
                        type.methods().forEach(method -> mark(member(name, method), method.annotations()));
                    }
                }
            }
        }
    }

    static void check(SourceIndex index, List<String> problems) {
        List<SourceScan> mods = index.sources()
                .stream()
                .filter(scan -> scan.facet(Facets.MOD) != null && scan.facet(Facets.OUTSIDE_USES) != null)
                .toList();
        if (mods.isEmpty()) {
            return;
        }
        HiddenApi api = new HiddenApi(index);
        for (SourceScan scan : mods) {
            Obj2ObjSortedMap<String, OutsideUse> found = api.uses(scan);
            if (!found.isEmpty()) {
                StringBuilder problem = new StringBuilder("Mod '" + scan.facet(Facets.MOD).id()
                                + "' uses API that Cleanroom only keeps for Forge mods, so it can't load. Update it, "
                                + "or ask its author to replace:");
                found.forEach((label, use) -> {
                    problem.append("\n  ").append(label).append(" in ");
                    problem.append(use.users()
                                    .stream()
                                    .map(user -> scan.classes().get(user).replace('/', '.'))
                                    .collect(Collectors.joining(", ")));
                    if (use.count() > use.users().size()) {
                        problem.append(" and ").append(use.count() - use.users().size()).append(" more");
                    }
                });
                problems.add(problem.toString());
            }
        }
    }

    /**
     * What the source uses outside it, from what {@link #refs} noted while its classes were indexed. A member reached
     * through an own class counts when that class doesn't declare it.
     */
    static List<OutsideUse> outside(Content content) {
        if (content.outsideFailure != null) {
            throw content.outsideFailure;
        }
        CodeIndex own = content.code();
        Obj2ObjMap<String, ClassInfo> decoded = Obj2ObjMap.create();
        Obj2ObjOrderedMap<OutsideUse, IntList> users = Obj2ObjMap.linked();
        for (Refs refs : content.outside) {
            if (own.header(refs.type()) == null) {
                continue;
            }
            ObjSet<OutsideUse> uses = ObjSet.create();
            for (Member member : refs.members()) {
                ClassInfo type = decoded.computeIfAbsent(member.owner(), own::info);
                if (type == null || declared(type, member.name(), member.descriptor()) == null) {
                    uses.add(new OutsideUse(member.owner(), member.name(), member.descriptor(), List.of(), 0));
                }
            }
            for (String type : refs.types()) {
                if (own.indexOf(type) < 0) {
                    uses.add(new OutsideUse(type, null, null, List.of(), 0));
                }
            }
            for (OutsideUse use : uses) {
                users.computeIfAbsent(use, _ -> IntList.create()).add(refs.type());
            }
        }
        List<OutsideUse> out = new ArrayList<>(users.size());
        users.forEach((use, classes) -> out.add(new OutsideUse(use.type(), use.name(), use.descriptor(),
                classes.intStream().limit(USERS).boxed().toList(), classes.size())));
        return out;
    }

    /**
     * Everything the parsed class names outside the JDK, before the source's own classes are known. String literals and
     * annotation strings name a type without using it.
     */
    static Refs refs(int index, ClassBytesScanner in) {
        ObjSet<String> text = ObjSet.create();
        for (int i = 1; i < in.constants(); i++) {
            int tag = in.tag(i);
            if (tag != 0) {
                in.check(i);
                if (tag == RawClassReader.TAG_STRING) {
                    text.add(in.string(in.u2(in.constant(i) + 1)));
                }
            }
        }
        annotationStrings(in, utf8 -> text.add(in.string(utf8)));
        ObjSet<String> types = ObjSet.create();
        List<Member> members = new ArrayList<>();
        for (int i = 1; i < in.constants(); i++) {
            int tag = in.tag(i);
            if (tag == 0) {
                continue;
            }
            int entry = in.constant(i);
            switch (tag) {
                case RawClassReader.TAG_CLASS -> {
                    String name = in.string(in.u2(entry + 1));
                    if (name.startsWith("[")) {
                        types(name, types);
                    } else {
                        types.add(name);
                    }
                }
                case RawClassReader.TAG_FIELDREF, RawClassReader.TAG_METHODREF,
                        RawClassReader.TAG_INTERFACE_METHODREF -> {
                    String owner = in.string(in.className(in.u2(entry + 1)));
                    // Minecraft's own classes inherit nothing hidden
                    if (!owner.startsWith("[") && !owner.startsWith("java/") && !owner.startsWith("net/minecraft/")) {
                        int type = in.constant(in.u2(entry + 3));
                        members.add(new Member(owner, in.string(in.u2(type + 1)), in.string(in.u2(type + 3))));
                    }
                }
                case RawClassReader.TAG_NAME_AND_TYPE -> types(in.string(in.u2(entry + 3)), types);
                case RawClassReader.TAG_METHOD_TYPE -> types(in.string(in.u2(entry + 1)), types);
                case RawClassReader.TAG_UTF8 -> {
                    String value = in.string(i);
                    // A string literal can share the entry of a descriptor
                    if (!text.contains(value)) {
                        types(value, types);
                    }
                }
                default -> { }
            }
        }
        for (int i = 0; i < in.fields(); i++) {
            types(in.string(in.utf8(in.u2(in.field(i) + 4))), types);
        }
        for (int i = 0; i < in.methods(); i++) {
            types(in.string(in.utf8(in.u2(in.method(i) + 4))), types);
        }
        return new Refs(index, members, types.stream().filter(type -> !type.startsWith("java/")).toList());
    }

    private static void annotationStrings(ClassBytesScanner in, IntConsumer strings) {
        int[] own = new int[ClassBytesScanner.ATTRIBUTES];
        int[] nested = new int[ClassBytesScanner.ATTRIBUTES];
        in.attributes(in.classAttributes(), own, ClassBytesScanner.CLASS_OR_MEMBER);
        annotationStrings(in, own, -1, strings);
        int record = own[ClassBytesScanner.RECORD];
        if (record != 0) {
            int next = record + 2;
            for (int i = in.u2(record); i > 0; i--) {
                in.attributes(next + 4, nested, ClassBytesScanner.CLASS_OR_MEMBER);
                annotationStrings(in, nested, -1, strings);
                next = in.skipAttributes(next + 4);
            }
        }
        for (int i = 0; i < in.fields(); i++) {
            in.attributes(in.field(i) + 6, own, ClassBytesScanner.CLASS_OR_MEMBER);
            annotationStrings(in, own, -1, strings);
        }
        for (int i = 0; i < in.methods(); i++) {
            in.attributes(in.method(i) + 6, own, ClassBytesScanner.METHOD);
            annotationStrings(in, own, -1, strings);
            int code = own[ClassBytesScanner.CODE];
            if (code != 0) {
                int length = in.u4(code + 4);
                int handlers = code + 8 + length;
                in.attributes(handlers + 2 + 8 * in.u2(handlers), nested, ClassBytesScanner.CODE_ATTRIBUTE);
                annotationStrings(in, nested, length, strings);
            }
            if (own[ClassBytesScanner.ANNOTATION_DEFAULT] != 0) {
                in.at = own[ClassBytesScanner.ANNOTATION_DEFAULT];
                in.valueStrings(strings);
            }
            if (own[ClassBytesScanner.VISIBLE_PARAMETER_ANNOTATIONS] != 0) {
                in.parameterStrings(own[ClassBytesScanner.VISIBLE_PARAMETER_ANNOTATIONS], strings);
            }
            if (own[ClassBytesScanner.INVISIBLE_PARAMETER_ANNOTATIONS] != 0) {
                in.parameterStrings(own[ClassBytesScanner.INVISIBLE_PARAMETER_ANNOTATIONS], strings);
            }
        }
    }

    private static void annotationStrings(ClassBytesScanner in, int[] attributes, int codeLength, IntConsumer strings) {
        if (attributes[ClassBytesScanner.VISIBLE_ANNOTATIONS] != 0) {
            in.annotationStrings(attributes[ClassBytesScanner.VISIBLE_ANNOTATIONS], strings);
        }
        if (attributes[ClassBytesScanner.INVISIBLE_ANNOTATIONS] != 0) {
            in.annotationStrings(attributes[ClassBytesScanner.INVISIBLE_ANNOTATIONS], strings);
        }
        if (attributes[ClassBytesScanner.VISIBLE_TYPE_ANNOTATIONS] != 0) {
            in.typeAnnotationStrings(attributes[ClassBytesScanner.VISIBLE_TYPE_ANNOTATIONS], codeLength, strings);
        }
        if (attributes[ClassBytesScanner.INVISIBLE_TYPE_ANNOTATIONS] != 0) {
            in.typeAnnotationStrings(attributes[ClassBytesScanner.INVISIBLE_TYPE_ANNOTATIONS], codeLength, strings);
        }
    }

    /**
     * Whether the class extends something outside the source, through the source's own classes too.
     *
     * @param known the answers so far, by class index
     */
    private static boolean extendsOutside(int type, CodeIndex own, Int2BooleanMap known) {
        if (known.containsKey(type)) {
            return known.get(type);
        }
        // Ends a cycle, which only a broken jar has
        known.put(type, false);
        ClassInfo.Header header = own.header(type);
        boolean outside = header != null
                && parents(header).stream().anyMatch(parent -> {
                    int index = own.indexOf(parent);
                    return index < 0 ? !parent.startsWith("java/") : extendsOutside(index, own, known);
                });
        known.put(type, outside);
        return outside;
    }

    private static ClassInfo.@Nullable Member declared(ClassInfo type, String name, String descriptor) {
        // A descriptor starting with a parenthesis is a method's
        for (ClassInfo.Member member : descriptor.startsWith("(") ? type.methods() : type.fields()) {
            if (member.name().equals(name) && member.descriptor().equals(descriptor)) {
                return member;
            }
        }
        return null;
    }

    /**
     * Every class a descriptor or signature names.
     */
    private static void types(String text, ObjSet<String> out) {
        for (int start = text.indexOf('L'); start >= 0; start = text.indexOf('L', start + 1)) {
            int end = start + 1;
            while (end < text.length() && ";<.".indexOf(text.charAt(end)) < 0) {
                end++;
            }
            if (end < text.length() && text.lastIndexOf('/', end) > start) {
                out.add(text.substring(start + 1, end));
                start = end;
            }
        }
    }

    private static String element(String className) {
        return className.endsWith("/" + PACKAGE_INFO)
                ? className.substring(0, className.length() - PACKAGE_INFO.length())
                : className;
    }

    private static String member(String owner, ClassInfo.Member member) {
        return owner + "." + member.name() + " " + member.descriptor();
    }

    private static String dotted(String owner, String name, String descriptor) {
        String type = owner.replace('/', '.');
        return name.equals("<init>")
                ? "new " + type + "()"
                : type + "." + name + (descriptor.startsWith("(") ? "()" : "");
    }

    private static String label(String use, String replacement) {
        return replacement.isEmpty() ? use : use + " (use " + replacement + ")";
    }

    private static OutsideUse join(OutsideUse one, OutsideUse two) {
        return new OutsideUse(one.type(), one.name(), one.descriptor(), Stream.concat(one.users().stream(),
                        two.users().stream())
                        .distinct()
                        .limit(USERS)
                        .toList(),
                Math.max(one.count(), two.count()));
    }

    private static List<String> parents(ClassInfo.Header header) {
        List<String> out = new ArrayList<>(header.interfaces());
        if (header.superName() != null) {
            out.addFirst(header.superName());
        }
        return out;
    }

    Obj2ObjMap<String, String> hidden() {
        return hidden;
    }

    ObjSet<String> exposed() {
        return exposed;
    }

    /**
     * The hidden API the mod uses, by a label that names its replacement.
     */
    Obj2ObjSortedMap<String, OutsideUse> uses(SourceScan scan) {
        Obj2ObjSortedMap<String, OutsideUse> out = Obj2ObjMap.tree();
        for (OutsideUse use : scan.facet(Facets.OUTSIDE_USES)) {
            String replacement = replacement(use.type());
            if (use.name() == null) {
                if (replacement != null) {
                    out.put(label(use.type().replace('/', '.'), replacement), use);
                }
            } else if (replacement == null && index.source(use.type()) != null) {
                Hidden member = find(List.of(use.type()), use.name(), use.descriptor(), false);
                if (member != null) {
                    out.merge(label(dotted(member.owner(), use.name(), use.descriptor()), member.replacement()), use,
                            HiddenApi::join);
                }
            }
        }
        CodeIndex code = scan.code();
        Int2BooleanMap known = Int2BooleanMap.create();
        for (int i = 0; i < code.classes().size(); i++) {
            ClassInfo.Header header = code.header(i);
            if (header == null || !extendsOutside(i, code, known)) {
                continue;
            }
            // Extending a hidden type is reported already
            List<String> parents = parents(header).stream().filter(parent -> replacement(parent) == null).toList();
            for (ClassInfo.Member method : code.info(i).methods()) {
                if ((method.access() & (ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC | ClassFile.ACC_SYNTHETIC)) != 0
                        || method.name().startsWith("<")) {
                    continue;
                }
                Hidden member = find(parents, method.name(), method.descriptor(), true);
                if (member != null) {
                    out.merge(label("overriding " + dotted(member.owner(), method.name(), method.descriptor()),
                                    member.replacement()),
                            new OutsideUse(member.owner(), method.name(), method.descriptor(), List.of(i), 1),
                            HiddenApi::join);
                }
            }
        }
        return out;
    }

    /**
     * Looks a member up from {@code from} through everything it extends. A visible declaration anywhere on the way
     * makes the member visible, since userdev declares it there or copies it down.
     *
     * @param override whether a mod's class declares the member, instead of using it
     */
    private @Nullable Hidden find(List<String> from, String name, String descriptor, boolean override) {
        Deque<String> open = new ArrayDeque<>(from);
        ObjSet<String> seen = ObjSet.create();
        Hidden found = null;
        while (!open.isEmpty()) {
            String owner = open.remove();
            if (!seen.add(owner)) {
                continue;
            }
            ClassInfo type = types.computeIfAbsent(owner, this::type).orElse(null);
            if (type == null) {
                // Production's Minecraft is obfuscated, so what it declares isn't known by this name
                return null;
            }
            ClassInfo.Member member = declared(type, name, descriptor);
            if (member != null && !(override && (member.access() & ClassFile.ACC_PRIVATE) != 0)) {
                String ownerReplacement = replacement(owner);
                String replacement = ownerReplacement != null ? ownerReplacement : hidden.get(member(owner, member));
                // Userdev copies a hidden class's final method down to the visible class, so nobody redeclares it
                if (replacement == null
                        || ownerReplacement != null
                                && !override
                                && !from.contains(owner)
                                && (member.access() & ClassFile.ACC_FINAL) != 0
                                && descriptor.startsWith("(")) {
                    return null;
                }
                found = found == null ? new Hidden(owner, replacement) : found;
            }
            if (name.equals("<init>")) {
                break;
            }
            open.addAll(parents(type.header()));
        }
        return found;
    }

    private void mark(String element, List<ClassInfo.Annotation> annotations) {
        for (ClassInfo.Annotation annotation : annotations) {
            if (annotation.descriptor().equals(HIDE)) {
                hidden.put(element, annotation.values().getOrDefault("replacement", "").toString());
            }
        }
    }

    /**
     * What to use instead of a type, by the closest mark on it, its outer classes and its packages.
     *
     * @return null for a type mods can see, and empty for a hidden one without a replacement
     */
    private @Nullable String replacement(String type) {
        String element = type;
        while (true) {
            String replacement = hidden.get(element);
            if (replacement != null) {
                SourceScan source = index.source(type);
                return source == null || source.source().origin() == Source.Origin.GAME ? replacement : null;
            }
            if (exposed.contains(element)) {
                return null;
            }
            int slash = element.lastIndexOf('/', element.length() - 2);
            int nested = element.lastIndexOf('$');
            if (nested > slash + 1 && !element.endsWith("/")) {
                element = element.substring(0, nested);
            } else if (slash >= 0) {
                element = element.substring(0, slash + 1);
            } else {
                return null;
            }
        }
    }

    private Optional<ClassInfo> type(String name) {
        ClassInfo indexed = index.info(name);
        if (indexed != null) {
            return Optional.of(indexed);
        }
        // Finds the JDK's classes and the boot libraries, which no source holds
        try (InputStream in = HiddenApi.class.getClassLoader().getResourceAsStream(name + ".class")) {
            return in == null
                    ? Optional.empty()
                    : Optional.of(ClassInfo.shape(ClassFile.of().parse(in.readAllBytes())));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private record Hidden(String owner, String replacement) { }

    /**
     * @param type    the class's index in the source
     * @param members the fields and methods it names
     * @param types   the classes it names
     */
    record Refs(int type, List<Member> members, List<String> types) { }

    record Member(String owner, String name, String descriptor) implements Named { }

}
