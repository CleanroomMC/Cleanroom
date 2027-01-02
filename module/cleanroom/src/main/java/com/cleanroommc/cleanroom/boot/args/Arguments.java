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

import joptsimple.OptionException;
import joptsimple.OptionParser;
import joptsimple.OptionSet;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Objects;

/**
 * Parsed launch arguments.
 */
public final class Arguments {

    private final OptionSet set;

    private Arguments(OptionSet set) {
        this.set = set;
    }

    public static Arguments parse(String... args) {
        OptionParser parser = new OptionParser(false);
        parser.allowsUnrecognizedOptions();
        for (String arg : args) {
            if (arg.startsWith("--") && arg.length() > 2) {
                int equals = arg.indexOf('=');
                String name = arg.substring(2, equals < 0 ? arg.length() : equals);
                if (!parser.recognizedOptions().containsKey(name)) {
                    try {
                        parser.accepts(name).withOptionalArg();
                    } catch (OptionException _) { }
                }
            }
        }
        return new Arguments(parser.parse(args));
    }

    /**
     * @return the option names given, in the order they first appear
     */
    public List<String> names() {
        return set.specs().stream().map(spec -> spec.options().getFirst()).distinct().toList();
    }

    /**
     * @return the arguments that belong to no option
     */
    public List<String> nonOptions() {
        return set.nonOptionArguments().stream().map(String.class::cast).toList();
    }

    public boolean has(String name) {
        return set.has(name);
    }

    /**
     * @return the first value of {@code name}, or null
     */
    @Nullable
    public String value(String name) {
        List<String> values = values(name);
        return values.isEmpty() ? null : values.getFirst();
    }

    public String value(String name, String fallback) {
        String value = value(name);
        return value == null ? fallback : value;
    }

    public List<String> values(String name) {
        return has(name) ? set.valuesOf(name).stream().map(String.class::cast).toList() : List.of();
    }

    public boolean booleanValue(String name, boolean fallback) {
        if (!has(name)) {
            return fallback;
        }
        String value = value(name);
        return value == null || Boolean.parseBoolean(value);
    }

    @Override
    public boolean equals(Object obj) {
        return this == obj || obj instanceof Arguments other && Objects.equals(set, other.set);
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(set);
    }

    @Override
    public String toString() {
        return "Arguments" + set;
    }

}
