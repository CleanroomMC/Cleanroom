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

import com.cleanroommc.cleanroom.marshal.Marshal;
import com.cleanroommc.cleanroom.marshal.Marshals;
import com.cleanroommc.cleanroom.util.Named;

import org.jspecify.annotations.Nullable;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * A {@code Maven-Artifact} manifest value, {@code group:name:version[:classifier][@extension]}.
 */
public record MavenArtifact(String group, String name, String version, @Nullable String classifier, String extension)
        implements Named {

    /**
     * The coordinates as text, which is shorter than the parts.
     */
    public static final Marshal<MavenArtifact> MARSHAL = Marshals.REGISTRY.register(MavenArtifact.class,
            Marshals.TEXT.xmap(MavenArtifact::parse, MavenArtifact::toString));

    private static final Pattern PART = Pattern.compile("[A-Za-z0-9_+-][A-Za-z0-9_.+-]*");

    /**
     * @return null when the value is missing or malformed, or a part could step out of a directory
     */
    public static @Nullable MavenArtifact parse(@Nullable String coordinates) {
        if (coordinates == null) {
            return null;
        }
        String extension = "jar";
        int at = coordinates.indexOf('@');
        if (at >= 0) {
            extension = coordinates.substring(at + 1);
            coordinates = coordinates.substring(0, at);
        }
        String[] parts = coordinates.strip().split(":");
        if (parts.length < 3 || parts.length > 4 || !PART.matcher(extension).matches()) {
            return null;
        }
        for (String part : parts) {
            if (!PART.matcher(part).matches() || part.contains("..")) {
                return null;
            }
        }
        return new MavenArtifact(parts[0], parts[1], parts[2], parts.length == 4 ? parts[3] : null, extension);
    }

    /**
     * Everything but the version, so two versions of one artifact share it.
     */
    public String key() {
        return group + ":" + name + (classifier == null ? "" : ":" + classifier);
    }

    public String path() {
        return path(null);
    }

    /**
     * @param build tells the builds of one version apart, and sits between the version and the classifier.
     *              Forge's snapshot timestamp, or the CRC-32 of a nested jar
     */
    String path(@Nullable String build) {
        return group.replace('.', '/') + "/" + name + "/" + version + "/" + name + "-" + version
                + (build == null ? "" : "-" + build) + (classifier == null ? "" : "-" + classifier) + "." + extension;
    }

    @Override
    public String toString() {
        return group + ":" + name + ":" + version + (classifier == null ? "" : ":" + classifier)
                + ("jar".equals(extension) ? "" : "@" + extension);
    }

    boolean snapshot() {
        return version.toLowerCase(Locale.ENGLISH).endsWith("-snapshot");
    }

}
