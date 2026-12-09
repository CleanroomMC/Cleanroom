/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.transform;

import com.cleanroommc.cleanroom.boot.bedrock.ClassInfo;
import com.cleanroommc.cleanroom.boot.bedrock.SourceIndex;
import com.cleanroommc.cleanroom.boot.bedrock.SourceScan;
import com.cleanroommc.cleanroom.util.Named;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import org.jspecify.annotations.Nullable;

/**
 * Metadata about a class passing through the transformation pipeline, without loading the class.
 */
public interface ClassTarget extends Named {

    private static boolean checkInterface(SourceIndex idx, String current, String target, String storedTarget,
            ObjSet<String> seen) {
        if (!seen.add(current)) {
            return false;
        }
        ClassInfo.Header header = idx.header(current);
        if (header == null) {
            return false;
        }
        for (String iface : header.interfaces()) {
            if (iface.equals(target)
                    || iface.equals(storedTarget)
                    || checkInterface(idx, iface, target, storedTarget, seen)) {
                return true;
            }
        }
        return header.superName() != null && checkInterface(idx, header.superName(), target, storedTarget, seen);
    }

    /**
     * The internal runtime name, such as {@code net/minecraft/item/Item}.
     */
    @Override
    String name();

    /**
     * Where the bytes come from, or null for a class something generates.
     */
    @Nullable
    SourceScan source();

    SourceIndex index();

    /**
     * Whether Mixin is reading the class without loading it, as it does for mixin classes.
     */
    boolean mixinRead();

    default boolean isLegacyModClass() {
        SourceScan scan = source();
        return !mixinRead()
                && scan != null
                && !scan.cleanroom()
                && !scan.cleanroomMod()
                && !name().startsWith("net/minecraft/");
    }

    default String binaryName() {
        return name().replace('/', '.');
    }

    default String simpleName() {
        String n = name();
        int slash = n.lastIndexOf('/');
        return slash < 0 ? n : n.substring(slash + 1);
    }

    default String packageName() {
        return SourceIndex.packageOf(name());
    }

    default String descriptor() {
        return "L" + name() + ";";
    }

    /**
     * Non-loading superclass chain check using {@link #index()}.
     */
    default boolean isSubclassOf(String superInternalName) {
        SourceIndex idx = index();
        if (idx == null) {
            return false;
        }
        String storedTarget = idx.stored(superInternalName);
        ObjSet<String> seen = ObjSet.create();
        String current = name();
        while (current != null && seen.add(current)) {
            if (current.equals(superInternalName) || current.equals(storedTarget)) {
                return true;
            }
            ClassInfo.Header header = idx.header(current);
            if (header == null) {
                return false;
            }
            current = header.superName();
        }
        return false;
    }

    /**
     * Non-loading interface check using {@link #index()}.
     */
    default boolean implementsInterface(String interfaceInternalName) {
        SourceIndex idx = index();
        if (idx == null) {
            return false;
        }
        String storedTarget = idx.stored(interfaceInternalName);
        ObjSet<String> seen = ObjSet.create();
        return checkInterface(idx, name(), interfaceInternalName, storedTarget, seen);
    }

    /**
     * Non-loading annotation check using the source's {@link SourceScan} index when available.
     */
    default boolean hasAnnotation(String annotationDescriptor) {
        SourceIndex idx = index();
        if (idx != null) {
            Boolean found = idx.hasAnnotation(name(), annotationDescriptor);
            if (found != null) {
                return found;
            }
        }
        SourceScan scan = source();
        return scan != null && scan.code().hasAnnotation(name(), annotationDescriptor);
    }

}
