/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.args;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Launch arguments that {@code Boot} parses once and passes to everything that reads them.
 *
 * @param client physical side, derived from the primary tweaker's name
 */
public record LaunchContext(Path gameDir, boolean client, Arguments arguments) {

    public static final String MODS = "mods";
    public static final String MOD_LIST_FILE = "modListFile";
    public static final String TWEAK_CLASS = "tweakClass";

    public static LaunchContext parse(String... args) {
        Arguments arguments = Arguments.parse(args);
        List<String> tweakClasses = arguments.values(TWEAK_CLASS);
        boolean client = tweakClasses.isEmpty() || !tweakClasses.getFirst().contains("Server");
        Path gameDir = Path.of(arguments.value("gameDir", ".")).toAbsolutePath().normalize();
        return new LaunchContext(gameDir, client, arguments);
    }

    /**
     * @return the {@code --tweakClass} values in order, the first being the primary tweaker
     */
    public List<String> tweakClasses() {
        return arguments.values(TWEAK_CLASS);
    }

    /**
     * @return every argument except the {@code --tweakClass} pairs, each option's values grouped together
     */
    public List<String> options() {
        List<String> options = new ArrayList<>(arguments.nonOptions());
        for (String name : arguments.names()) {
            if (name.equals(TWEAK_CLASS)) {
                continue;
            }
            List<String> values = arguments.values(name);
            if (values.isEmpty()) {
                options.add("--" + name);
            }
            for (String value : values) {
                options.add("--" + name);
                options.add(value);
            }
        }
        return options;
    }

}
