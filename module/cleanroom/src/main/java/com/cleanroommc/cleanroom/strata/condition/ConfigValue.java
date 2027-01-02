/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata.condition;

import com.cleanroommc.cleanroom.util.CleanroomEnvironment;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;

import com.google.gson.JsonSyntaxException;
import org.jspecify.annotations.Nullable;

import net.minecraftforge.common.config.Config;
import net.minecraftforge.common.config.ConfigManager;
import net.minecraftforge.common.config.Configuration;
import net.minecraftforge.common.config.Property;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * {@code cleanroom:config_value}.
 * <p>
 * Holds when a config value reads {@code value} (default {@code true}), ignoring case.
 */
final class ConfigValue implements ConditionType {

    private static final String SEPARATOR = "::";

    // Only paths that resolved, because a mod may register its config after a condition first asks
    private final Obj2ObjMap<String, Field[]> paths = Obj2ObjMap.concurrent();
    private final Obj2ObjMap<Path, Loaded> files = Obj2ObjMap.concurrent();

    private static Field @Nullable [] resolve(String className, String path) {
        try {
            Class<?> owner = Class.forName(className, false, ConfigValue.class.getClassLoader());
            Config config = owner.getAnnotation(Config.class);
            return config != null && List.of(ConfigManager.getModConfigClasses(config.modid())).contains(owner)
                    ? resolve(new Class<?>[] { owner }, path)
                    : null;
        } catch (ClassNotFoundException | LinkageError e) {
            return null;
        }
    }

    private static Field @Nullable [] resolve(Class<?>[] owners, String path) {
        String[] names = path.split("\\.");
        for (Class<?> owner : owners) {
            Field[] fields = new Field[names.length];
            Class<?> type = owner;
            for (int i = 0; i < names.length; i++) {
                try {
                    fields[i] = type.getDeclaredField(names[i]);
                } catch (NoSuchFieldException e) {
                    fields = null;
                    break;
                }
                int modifiers = fields[i].getModifiers();
                if (!Modifier.isPublic(modifiers) || Modifier.isStatic(modifiers) != (i == 0) || skipped(fields[i])) {
                    fields = null;
                    break;
                }
                type = fields[i].getType();
            }
            if (fields != null) {
                return fields;
            }
        }
        return null;
    }

    private static boolean skipped(Field field) {
        if (field.isAnnotationPresent(Config.Ignore.class)) {
            return true;
        }
        Config.SideOnly sideOnly = field.getAnnotation(Config.SideOnly.class);
        if (sideOnly == null) {
            sideOnly = field.getType().getAnnotation(Config.SideOnly.class);
        }
        if (sideOnly == null) {
            return false;
        }
        try {
            return sideOnly.value().notAppliesTo(CleanroomEnvironment.side());
        } catch (IllegalStateException e) {
            return sideOnly.value().notAppliesTo(null);
        }
    }

    private static String expected(Condition condition) {
        if (!condition.has("value")) {
            return "true";
        }
        Object value = condition.get("value");
        if (value instanceof String || value instanceof Boolean || value instanceof Number) {
            return String.valueOf(value);
        }
        throw new JsonSyntaxException("Expected value to be a string, boolean or number, was " + value);
    }

    private static @Nullable String read(Field @Nullable [] path) {
        if (path == null) {
            return null;
        }
        try {
            Object value = null;
            for (Field field : path) {
                value = field.get(value);
                if (value == null) {
                    return null;
                }
            }
            return String.valueOf(value);
        } catch (IllegalAccessException e) {
            return null;
        }
    }

    @Override
    public boolean test(Condition condition, ConditionContext context) {
        boolean byMod = condition.has("modid");
        if (byMod == condition.has("config")) {
            throw new JsonSyntaxException("Expected exactly one of modid or config");
        }
        String expected = expected(condition);
        if (byMod) {
            String modId = condition.string("modid");
            String key = condition.string("key");
            return expected.equalsIgnoreCase(read(paths.computeIfAbsent(modId + '/' + key, _ -> resolve(
                            ConfigManager.getModConfigClasses(modId), key))));
        }
        String config = condition.string("config");
        int separator = config.indexOf(SEPARATOR);
        if (separator <= 0 || separator + SEPARATOR.length() == config.length()) {
            throw new JsonSyntaxException("Expected config as <class>::<field> or <file>::<property>, was " + config);
        }
        String owner = config.substring(0, separator);
        String path = config.substring(separator + SEPARATOR.length());
        Field[] fields = paths.computeIfAbsent(config, _ -> resolve(owner, path));
        return expected.equalsIgnoreCase(fields == null ? property(owner, path) : read(fields));
    }

    private @Nullable String property(String file, String path) {
        int dot = path.lastIndexOf('.');
        if (dot <= 0) {
            return null;
        }
        Path config = CleanroomEnvironment.configDirectory().toAbsolutePath().normalize();
        Path resolved = config.resolve(file).normalize();
        if (!resolved.startsWith(config) || !Files.isRegularFile(resolved)) {
            return null;
        }
        Configuration loaded = load(resolved);
        String category = path.substring(0, dot);
        if (loaded == null || !loaded.hasCategory(category)) {
            return null;
        }
        Property property = loaded.getCategory(category).get(path.substring(dot + 1));
        return property == null ? null : property.getString();
    }

    private @Nullable Configuration load(Path path) {
        long modified = path.toFile().lastModified();
        return files.compute(path, (_, loaded) -> {
            if (loaded != null && loaded.modified() == modified) {
                return loaded;
            }
            Configuration configuration = new Unwritten(path);
            try {
                configuration.load();
                return new Loaded(modified, configuration);
            } catch (RuntimeException e) {
                return new Loaded(modified, null);
            }
        }).configuration();
    }

    private record Loaded(long modified, @Nullable Configuration configuration) { }

    private static final class Unwritten extends Configuration {

        Unwritten(Path path) {
            file = new ReadOnly(path);
        }

    }

    private static final class ReadOnly extends File {

        ReadOnly(Path path) {
            super(path.toString());
        }

        @Override
        public @Nullable File getParentFile() {
            return null;
        }

        @Override
        public boolean createNewFile() {
            return false;
        }

    }

}
