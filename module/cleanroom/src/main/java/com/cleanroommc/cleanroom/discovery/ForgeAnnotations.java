/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.discovery;

import com.cleanroommc.cleanroom.boot.bedrock.ClassInfo;
import com.cleanroommc.cleanroom.boot.bedrock.CodeIndex;

import org.jspecify.annotations.Nullable;

import org.objectweb.asm.Type;

import net.minecraftforge.fml.common.discovery.ASMDataTable;
import net.minecraftforge.fml.common.discovery.ITypeDiscoverer;
import net.minecraftforge.fml.common.discovery.asm.ModAnnotation;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * The code index's classes as {@link ASMDataTable} holds them. Forge's scan recorded the interfaces each class names, and
 * the annotations on classes, fields and methods with the ones nested in them.
 */
public final class ForgeAnnotations {

    private static final char[] SPACES = { ' ', '\t', '\n', '\u000B', '\f', '\r' };

    private ForgeAnnotations() { }

    /**
     * The source's entries of one type.
     *
     * @param type an annotation type's binary name, or an interface's internal name
     */
    public static void find(ModSource source, String type, Consumer<ASMDataTable.ASMData> out) {
        CodeIndex code = source.scan().code();
        // A type in the default package has the same name either way
        if (type.indexOf('/') < 0) {
            String descriptor = 'L' + type.replace('.', '/') + ';';
            code.annotatedBy(descriptor).stream().filter(at -> recorded(code.classes().get(at))).forEach(at -> {
                ClassInfo info = code.info(at);
                if (info != null) {
                    annotations(info, (annotation, member) -> {
                        if (annotation.descriptor().equals(descriptor)) {
                            out.accept(entry(source, info, annotation, member));
                        }
                    });
                }
            });
        }
        if (type.indexOf('.') < 0) {
            code.extending(Set.of(type)).stream().filter(at -> recorded(code.classes().get(at))).forEach(at -> {
                ClassInfo.Header header = code.header(at);
                if (header.interfaces().contains(type)) {
                    out.accept(entry(source, type, header));
                }
            });
        }
    }

    /**
     * The source's entries of every type.
     */
    public static void all(ModSource source, Consumer<ASMDataTable.ASMData> out) {
        CodeIndex code = source.scan().code();
        BitSet annotated = code.annotatedClasses();
        for (int i = 0; i < code.classes().size(); i++) {
            ClassInfo.Header header = recorded(code.classes().get(i)) ? code.header(i) : null;
            if (header == null) {
                continue;
            }
            ClassInfo info = annotated.get(i) ? code.info(i) : null;
            if (info != null) {
                annotations(info, (annotation, member) -> out.accept(entry(source, info, annotation, member)));
            }
            header.interfaces().forEach(implemented -> out.accept(entry(source, implemented, header)));
        }
    }

    /**
     * Whether Forge's scan read the class, by internal name.
     */
    public static boolean recorded(String name) {
        return !name.startsWith("__MACOSX") && forgeClassFile(name);
    }

    /**
     * The annotation's values as Forge's annotation visitor collected them. Enums are {@link ModAnnotation.EnumHolder},
     * types ASM {@link Type}, nested annotations maps, arrays of primitives Java arrays and other arrays lists.
     */
    public static Map<String, Object> values(ClassInfo.Annotation annotation) {
        Map<String, Object> out = HashMap.newHashMap(annotation.values().size());
        annotation.values().forEach((name, value) -> out.put(name, value(value)));
        return out;
    }

    /**
     * {@link ITypeDiscoverer#classFile} without the regex. It leaves out a name ending in its first $, such as the
     * module class of a Scala object, which repeats the object's @Mod.
     */
    private static boolean forgeClassFile(String name) {
        if (name.isEmpty() || name.charAt(0) == '$') {
            return false;
        }
        // The regex's \s, through indexOf because a loop here runs interpreted while discovery starts
        for (char space : SPACES) {
            if (name.indexOf(space) >= 0) {
                return false;
            }
        }
        return name.indexOf('$') < name.length() - 1;
    }

    /**
     * @param out also gets the class name, the field's name, the method's name and descriptor, or null when the annotation
     *            is nested in another
     */
    private static void annotations(ClassInfo info, BiConsumer<ClassInfo.Annotation, @Nullable String> out) {
        info.annotations().forEach(annotation -> annotation(annotation, info.name(), out));
        for (ClassInfo.Member field : info.fields()) {
            field.annotations().forEach(annotation -> annotation(annotation, field.name(), out));
        }
        for (ClassInfo.Member method : info.methods()) {
            method.annotations()
                    .forEach(annotation -> annotation(annotation, method.name() + method.descriptor(), out));
        }
    }

    private static void annotation(ClassInfo.Annotation annotation, @Nullable String member,
            BiConsumer<ClassInfo.Annotation, @Nullable String> out) {
        out.accept(annotation, member);
        annotation.nested().forEach(nested -> annotation(nested, null, out));
    }

    private static ASMDataTable.ASMData entry(ModSource source, ClassInfo info, ClassInfo.Annotation annotation,
            @Nullable String member) {
        return new ASMDataTable.ASMData(null, annotation.name(), info.name(), member, new IndexedValues(source,
                        annotation));
    }

    private static ASMDataTable.ASMData entry(ModSource source, String implemented, ClassInfo.Header header) {
        return new ASMDataTable.ASMData(null, implemented, header.internalName(), null, new IndexedValues(source,
                        null));
    }

    private static Object value(Object value) {
        return switch (value) {
            case ClassInfo.Annotation nested -> values(nested);
            case ClassInfo.EnumValue constant -> new ModAnnotation.EnumHolder(constant.descriptor(), constant.name());
            case ClassInfo.TypeValue type -> Type.getType(type.descriptor());
            case List<?> list when !list.isEmpty() && primitive(list.getFirst()) -> primitives(list);
            case List<?> list -> {
                List<Object> elements = new ArrayList<>(list.size());
                list.forEach(element -> elements.add(value(element)));
                yield elements;
            }
            default -> value;
        };
    }

    private static boolean primitive(Object value) {
        return value instanceof Number || value instanceof Boolean || value instanceof Character;
    }

    private static Object primitives(List<?> list) {
        int size = list.size();
        return switch (list.getFirst()) {
            case Boolean ignored -> {
                boolean[] out = new boolean[size];
                for (int i = 0; i < size; i++) {
                    out[i] = (Boolean) list.get(i);
                }
                yield out;
            }
            case Character ignored -> {
                char[] out = new char[size];
                for (int i = 0; i < size; i++) {
                    out[i] = (Character) list.get(i);
                }
                yield out;
            }
            case Byte ignored -> {
                byte[] out = new byte[size];
                for (int i = 0; i < size; i++) {
                    out[i] = (Byte) list.get(i);
                }
                yield out;
            }
            case Short ignored -> {
                short[] out = new short[size];
                for (int i = 0; i < size; i++) {
                    out[i] = (Short) list.get(i);
                }
                yield out;
            }
            case Integer ignored -> list.stream().mapToInt(element -> (Integer) element).toArray();
            case Long ignored -> list.stream().mapToLong(element -> (Long) element).toArray();
            case Float ignored -> {
                float[] out = new float[size];
                for (int i = 0; i < size; i++) {
                    out[i] = (Float) list.get(i);
                }
                yield out;
            }
            default -> list.stream().mapToDouble(element -> (Double) element).toArray();
        };
    }

}
