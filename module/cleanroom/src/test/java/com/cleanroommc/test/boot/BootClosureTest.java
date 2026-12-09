/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.test.boot;

import com.cleanroommc.cleanroom.boot.Main;

import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.FieldModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.MethodTypeEntry;
import java.lang.classfile.constantpool.NameAndTypeEntry;
import java.lang.classfile.constantpool.PoolEntry;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipFile;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every boot class, in a boot package or marked alone, links only against the JDK, the boot libraries and the boot packages.
 * The bootstrap package runs on the built-in app loader, so it links against the JDK alone.
 */
public class BootClosureTest {

    private static final Pattern TYPE = Pattern.compile("L([^;<]+)[;<]");
    private static final String BOOTSTRAP = "com/cleanroommc/cleanroom/bedrock";

    private static Set<String> references(ClassModel model) {
        Set<String> out = new HashSet<>();
        Set<String> descriptors = new HashSet<>();
        for (PoolEntry entry : model.constantPool()) {
            switch (entry) {
                case ClassEntry type -> {
                    String name = type.asInternalName();
                    if (name.startsWith("[")) {
                        descriptors.add(name);
                    } else {
                        out.add(name);
                    }
                }
                case NameAndTypeEntry member -> descriptors.add(member.type().stringValue());
                case MethodTypeEntry method -> descriptors.add(method.descriptor().stringValue());
                default -> { }
            }
        }
        model.fields().stream().map(FieldModel::fieldType).forEach(type -> descriptors.add(type.stringValue()));
        model.methods().stream().map(MethodModel::methodType).forEach(type -> descriptors.add(type.stringValue()));
        for (String descriptor : descriptors) {
            Matcher matcher = TYPE.matcher(descriptor);
            while (matcher.find()) {
                out.add(matcher.group(1));
            }
        }
        return out;
    }

    private static Set<String> value(List<String> lines, String kind) {
        Set<String> out = new HashSet<>();
        lines.stream()
                .filter(line -> line.startsWith(kind + " "))
                .forEach(line -> out.add(line.substring(kind.length() + 1).strip()));
        return out;
    }

    private static String directory(String name) {
        int slash = name.lastIndexOf('/');
        return slash < 0 ? "" : name.substring(0, slash);
    }

    @Test
    void bootPackagesLinkOnlyAgainstBootCode() throws IOException, URISyntaxException {
        List<String> lines;
        try (InputStream in = Objects.requireNonNull(
                ClassLoader.getSystemResourceAsStream("META-INF/cleanroom/boot.list"))) {
            lines = new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
        }
        Set<String> libraries = value(lines, "library");
        Set<String> packages = value(lines, "package");
        Set<String> bootClasses = value(lines, "class");

        Set<String> jdk = new HashSet<>();
        ModuleLayer.boot()
                .modules()
                .forEach(module -> module.getPackages().forEach(name -> jdk.add(name.replace('.', '/'))));
        Set<String> allowed = new HashSet<>(jdk);
        allowed.addAll(packages);
        allowed.add(BOOTSTRAP);
        Map<String, String> names = new HashMap<>();
        libraries.forEach(library -> Arrays.stream(library.split(" ")).forEach(name -> names.put(name, library)));
        Set<String> found = new HashSet<>();
        for (String entry : System.getProperty("java.class.path").split(File.pathSeparator)) {
            Path path = Path.of(entry);
            if (names.containsKey(path.getFileName().toString())) {
                found.add(names.get(path.getFileName().toString()));
                try (JarFile jar = new JarFile(path.toFile(), false, ZipFile.OPEN_READ,
                        Runtime.version()); Stream<JarEntry> entries = jar.versionedStream()) {
                    entries.filter(e -> e.getName().endsWith(".class"))
                            .forEach(e -> allowed.add(directory(e.getName())));
                }
            }
        }
        assertThat(found).as("boot libraries on the test classpath").containsExactlyInAnyOrderElementsOf(libraries);

        Path classes = Path.of(Main.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Set<Path> boot = new HashSet<>();
        Set<Path> bootstrap = new HashSet<>();
        for (String name : Stream.concat(packages.stream(), Stream.of(BOOTSTRAP)).toList()) {
            try (Stream<Path> files = Files.list(classes.resolve(name))) {
                files.filter(f -> f.toString().endsWith(".class"))
                        .forEach((name.equals(BOOTSTRAP) ? bootstrap : boot)::add);
            }
        }
        bootClasses.forEach(name -> boot.add(classes.resolve(name + ".class")));

        Set<String> offenders = new TreeSet<>();
        for (Path file : Stream.concat(boot.stream(), bootstrap.stream()).toList()) {
            ClassModel model = ClassFile.of().parse(file);
            String self = model.thisClass().asInternalName();
            for (String reference : references(model)) {
                boolean linked = bootstrap.contains(file)
                        ? jdk.contains(directory(reference)) || directory(reference).equals(BOOTSTRAP)
                        : allowed.contains(directory(reference)) || bootClasses.contains(reference);
                if (!linked) {
                    offenders.add(self + " -> " + reference);
                }
            }
        }
        assertThat(offenders).isEmpty();
    }

}
