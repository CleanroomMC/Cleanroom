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

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;

/**
 * What the code index records beyond every class's header, which is its name, access flags, version, superclass and
 * direct interfaces.
 * <p>
 * The scan records every part but {@link #REFERENCES}, {@link #MEMBER_REFERENCES} and {@link #STRINGS}, which
 * {@link SourceIndex#uses(SourceScan)} reads from a source once something asks for them.
 * {@code cleanroom.bedrock.index} replaces that with a comma separated list of part names, or {@code all}.
 * A source digest service adds the parts it needs through {@link SourceDigestService#parts()}, whatever the property
 * says.
 */
public enum IndexPart {

    /**
     * The access flags, name and descriptor of every field and method
     */
    MEMBERS,
    /**
     * Visible and invisible annotations on classes, fields, methods and record components, with their values
     */
    ANNOTATIONS,
    /**
     * Annotations on type uses in class, field, method and record component signatures and in method bodies, with values
     */
    TYPE_ANNOTATIONS,
    /**
     * Annotations on method parameters
     */
    PARAMETER_ANNOTATIONS,
    /**
     * Inner classes, the enclosing method, the nest host and members, permitted subclasses and record components
     */
    NEST,
    /**
     * Generic signatures of classes, fields, methods and record components
     */
    SIGNATURES,
    /**
     * The {@code SourceFile} attribute
     */
    SOURCE,
    /**
     * Field constant values and annotation element defaults
     */
    CONSTANTS,
    /**
     * The exceptions each method declares
     */
    EXCEPTIONS,
    /**
     * The names and access flags of method parameters, which only classes compiled with {@code -parameters} hold
     */
    PARAMETER_NAMES,
    /**
     * Which classes, fields and methods carry the {@code Deprecated} attribute
     */
    DEPRECATIONS,
    /**
     * Every class the code, the members and their descriptors name
     */
    REFERENCES,
    /**
     * Every field and method the code uses
     */
    MEMBER_REFERENCES,
    /**
     * Every string literal
     */
    STRINGS;

    static final String PROPERTY = "cleanroom.bedrock.index";

    /**
     * What a class's code uses, see {@link ClassUses}
     */
    static final Set<IndexPart> USES = Collections.unmodifiableSet(EnumSet.of(REFERENCES, MEMBER_REFERENCES, STRINGS));

    /**
     * Read past the annotations and the nest, so a malformed one costs a class nothing else
     */
    static final Set<IndexPart> DETAILS = Collections.unmodifiableSet(EnumSet.of(TYPE_ANNOTATIONS,
            PARAMETER_ANNOTATIONS, SIGNATURES, SOURCE, CONSTANTS, EXCEPTIONS, PARAMETER_NAMES, DEPRECATIONS));

    private static final Set<IndexPart> DEFAULTS = EnumSet.complementOf(EnumSet.copyOf(USES));
    private static final Set<IndexPart> MEMBER_LEVEL = EnumSet.of(ANNOTATIONS, TYPE_ANNOTATIONS, PARAMETER_ANNOTATIONS,
            CONSTANTS, EXCEPTIONS, PARAMETER_NAMES, DEPRECATIONS);

    /**
     * Member-level parts bring {@link #MEMBERS} with them.
     */
    static Set<IndexPart> configured(Collection<? extends SourceDigestService> readers) {
        String property = System.getProperty(PROPERTY);
        Set<IndexPart> parts = EnumSet.noneOf(IndexPart.class);
        if (property == null) {
            parts.addAll(DEFAULTS);
        } else if (property.strip().equalsIgnoreCase("all")) {
            parts.addAll(EnumSet.allOf(IndexPart.class));
        } else {
            Arrays.stream(property.split(","))
                    .map(String::strip)
                    .filter(name -> !name.isEmpty())
                    .forEach(name -> parts.add(valueOf(name.toUpperCase(Locale.ROOT))));
        }
        readers.forEach(reader -> parts.addAll(reader.parts()));
        if (parts.stream().anyMatch(MEMBER_LEVEL::contains)) {
            parts.add(MEMBERS);
        }
        return parts;
    }

}
