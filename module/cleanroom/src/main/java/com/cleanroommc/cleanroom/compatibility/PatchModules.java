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

import com.cleanroommc.cleanroom.boot.GameLoader;
import com.cleanroommc.cleanroom.boot.bedrock.SourceIndex;
import com.cleanroommc.cleanroom.boot.transform.ClassEditor;
import com.cleanroommc.cleanroom.boot.transform.ClassTransformer;
import com.cleanroommc.cleanroom.config.CompatibilityConfig;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Reads {@value PatchModuleIndexer#INDEX} and installs only the {@link PatchModule} patches whose triggers are
 * present in the {@link SourceIndex} and whose {@link CompatibilityConfig.Mods} toggle is enabled.
 */
final class PatchModules {

    private PatchModules() { }

    static void install(GameLoader loader) {
        install(loader, readIndex());
    }

    static void install(GameLoader loader, List<String> entries) {
        SourceIndex index = loader.index();
        ClassLoader classLoader = JavaCompatibilityModule.class.getClassLoader();
        Predicate<String> enabled = PatchModules::isEnabled;
        for (String line : entries) {
            if (line.isEmpty()) {
                continue;
            }
            String[] parts = line.split("\t", -1);
            if (parts.length != 5) {
                throw new IllegalStateException("Malformed entry in " + PatchModuleIndexer.INDEX + ": " + line);
            }
            String className = parts[0];
            String config = parts[1];
            String mods = parts[2];
            String classes = parts[3];
            if (!present(index, mods, classes)) {
                continue;
            }
            if (!config.isEmpty() && !isEnabled(config)) {
                continue;
            }
            int hash = className.indexOf('#');
            if (hash >= 0) {
                Consumer<ClassEditor> plan = method(className.substring(0, hash), className.substring(hash + 1),
                        classLoader);
                loader.register(new MethodPatch(parts[4], Set.of(classes.split(",")), plan));
                continue;
            }
            Object instance = instantiate(className, classLoader);
            if (instance instanceof PatchInstaller installer) {
                installer.install(loader, enabled);
            } else {
                loader.register((ClassTransformer) instance);
            }
        }
    }

    static List<String> readIndex() {
        try (InputStream in = JavaCompatibilityModule.class.getResourceAsStream("/" + PatchModuleIndexer.INDEX)) {
            if (in == null) {
                throw new IllegalStateException("Missing resource /" + PatchModuleIndexer.INDEX);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read /" + PatchModuleIndexer.INDEX, e);
        }
    }

    static boolean isEnabled(String fieldName) {
        try {
            Field field = CompatibilityConfig.Mods.class.getField(fieldName);
            return field.getBoolean(CompatibilityConfig.MODS);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Unknown CompatibilityConfig.Mods field '" + fieldName + "'", e);
        }
    }

    private static boolean present(SourceIndex index, String mods, String classes) {
        if (mods.isEmpty() && classes.isEmpty()) {
            return true;
        }
        if (!mods.isEmpty()) {
            for (String mod : mods.split(",")) {
                if (index.mods().get(mod) != null) {
                    return true;
                }
            }
        }
        if (!classes.isEmpty()) {
            for (String cls : classes.split(",")) {
                if (index.source(cls) != null) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Consumer<ClassEditor> method(String className, String name, ClassLoader classLoader) {
        Method method;
        try {
            method = Class.forName(className, true, classLoader).getMethod(name, ClassEditor.class);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Could not find patch method " + className + '#' + name, e);
        }
        return editor -> {
            try {
                method.invoke(null, editor);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("Could not build patch " + className + '#' + name, e);
            }
        };
    }

    private static Object instantiate(String className, ClassLoader classLoader) {
        try {
            return Class.forName(className, true, classLoader).getConstructor().newInstance();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Could not instantiate patch module " + className, e);
        }
    }

    private static final class MethodPatch extends CompatibilityTransformer {

        private MethodPatch(String id, Set<String> targets, Consumer<ClassEditor> plan) {
            super(id, targets, plan);
        }

    }

}
