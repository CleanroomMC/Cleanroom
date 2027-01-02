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

import java.io.IOException;
import java.lang.classfile.Annotation;
import java.lang.classfile.AnnotationElement;
import java.lang.classfile.AnnotationValue;
import java.lang.classfile.AttributedElement;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.FieldModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.attribute.RuntimeInvisibleAnnotationsAttribute;
import java.lang.constant.ConstantDescs;
import java.lang.reflect.AccessFlag;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Scans compiled classes in {@code com/cleanroommc/cleanroom/compatibility} for {@link PatchModule}, validates them,
 * and writes {@value #INDEX} for {@link PatchModules}. A line holds the class, then {@code #method} for a patch method,
 * the config field, the mods, the classes and the id of a patch method, separated by tabs.
 */
public final class PatchModuleIndexer {

    public static final String INDEX = "META-INF/cleanroom/patch-modules.list";

    private static final String PACKAGE = "com/cleanroommc/cleanroom/compatibility";
    private static final String PATCH_MODULE = "Lcom/cleanroommc/cleanroom/compatibility/PatchModule;";
    private static final String CLASS_TRANSFORMER = "com/cleanroommc/cleanroom/boot/transform/ClassTransformer";
    private static final String COMPATIBILITY_TRANSFORMER = PACKAGE + "/CompatibilityTransformer";
    private static final String CONFIG_MODS = "com/cleanroommc/cleanroom/config/CompatibilityConfig$Mods.class";
    private static final String PATCH_METHOD = "(Lcom/cleanroommc/cleanroom/boot/transform/ClassEditor;)V";

    private PatchModuleIndexer() { }

    /**
     * @param args the compiled classes directory
     */
    public static void main(String[] args) throws IOException {
        Path root = Path.of(args[0]);
        Path dir = root.resolve(PACKAGE);
        ClassFile classFile = ClassFile.of();
        Set<String> configFields = configFields(classFile, root.resolve(CONFIG_MODS));
        List<String> lines = new ArrayList<>();
        List<Path> classes;
        try (Stream<Path> files = Files.list(dir)) {
            classes = files.filter(file -> {
                String name = file.getFileName().toString();
                return name.endsWith(".class") && !name.contains("$");
            }).toList();
        }
        for (Path file : classes) {
            ClassModel model = classFile.parse(Files.readAllBytes(file));
            String internal = model.thisClass().asInternalName();
            if (internal.equals(COMPATIBILITY_TRANSFORMER)) {
                continue;
            }
            String binary = internal.replace('/', '.');
            for (MethodModel method : model.methods()) {
                Annotation annotation = findPatchModule(method);
                if (annotation == null) {
                    continue;
                }
                String name = binary + '#' + method.methodName().stringValue();
                if (!method.flags().has(AccessFlag.PUBLIC)
                        || !method.flags().has(AccessFlag.STATIC)
                        || !method.methodType().equalsString(PATCH_METHOD)) {
                    throw new IllegalStateException("@PatchModule " + name + " is not public static " + PATCH_METHOD);
                }
                String line = line(name, annotation, configFields);
                if (line.endsWith("\t") || line.split("\t", -1)[3].isEmpty()) {
                    throw new IllegalStateException("@PatchModule " + name + " needs an id and classes");
                }
                lines.add(line);
            }
            Annotation annotation = findPatchModule(model);
            boolean concreteTransformer = !model.flags().has(AccessFlag.ABSTRACT)
                    && !model.flags().has(AccessFlag.INTERFACE)
                    && (model.superclass().map(s -> s.asInternalName().equals(COMPATIBILITY_TRANSFORMER)).orElse(false)
                            || model.interfaces().stream().anyMatch(i -> i.asInternalName().equals(CLASS_TRANSFORMER)));
            if (annotation == null) {
                if (concreteTransformer) {
                    throw new IllegalStateException("Compatibility transformer " + internal
                                    + " is missing @PatchModule");
                }
                continue;
            }
            if (!hasNoArgConstructor(model)) {
                throw new IllegalStateException("@PatchModule " + internal + " has no no-arg constructor");
            }
            lines.add(line(binary, annotation, configFields));
        }
        lines.sort(Comparator.naturalOrder());
        Path out = root.resolve(INDEX);
        Files.createDirectories(out.getParent());
        Files.writeString(out, String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
        System.out.println("Indexed " + lines.size() + " patch modules");
    }

    private static String line(String name, Annotation annotation, Set<String> configFields) {
        String config = "";
        String id = "";
        List<String> mods = List.of();
        List<String> targets = List.of();
        for (AnnotationElement element : annotation.elements()) {
            switch (element.name().stringValue()) {
                case "id" -> id = ((AnnotationValue.OfString) element.value()).stringValue();
                case "config" -> config = ((AnnotationValue.OfString) element.value()).stringValue();
                case "mods" -> mods = strings((AnnotationValue.OfArray) element.value());
                case "classes" -> targets = strings((AnnotationValue.OfArray) element.value());
                default ->
                        throw new IllegalStateException("Unknown @PatchModule element '" + element.name() + "' on "
                                        + name);
            }
        }
        if (!config.isEmpty() && !configFields.contains(config)) {
            throw new IllegalStateException("@PatchModule " + name + " names unknown CompatibilityConfig.Mods field '"
                            + config + "'");
        }
        return name + '\t' + config + '\t' + String.join(",", mods) + '\t' + String.join(",", targets) + '\t' + id;
    }

    private static Set<String> configFields(ClassFile classFile, Path file) throws IOException {
        ClassModel model = classFile.parse(Files.readAllBytes(file));
        Set<String> fields = new HashSet<>();
        for (FieldModel field : model.fields()) {
            if (field.flags().has(AccessFlag.PUBLIC)
                    && !field.flags().has(AccessFlag.STATIC)
                    && field.fieldType().equalsString("Z")) {
                fields.add(field.fieldName().stringValue());
            }
        }
        return fields;
    }

    private static Annotation findPatchModule(AttributedElement element) {
        RuntimeInvisibleAnnotationsAttribute attr = element.findAttribute(Attributes.runtimeInvisibleAnnotations())
                .orElse(null);
        if (attr == null) {
            return null;
        }
        for (Annotation annotation : attr.annotations()) {
            if (annotation.className().equalsString(PATCH_MODULE)) {
                return annotation;
            }
        }
        return null;
    }

    private static boolean hasNoArgConstructor(ClassModel model) {
        return model.methods()
                .stream()
                .anyMatch(method -> method.methodName().equalsString(ConstantDescs.INIT_NAME)
                        && method.methodType().equalsString("()V")
                        && method.flags().has(AccessFlag.PUBLIC));
    }

    private static List<String> strings(AnnotationValue.OfArray array) {
        List<String> values = new ArrayList<>(array.values().size());
        for (AnnotationValue value : array.values()) {
            values.add(((AnnotationValue.OfString) value).stringValue());
        }
        return values;
    }

}
