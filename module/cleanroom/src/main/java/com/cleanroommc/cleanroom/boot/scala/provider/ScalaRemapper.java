/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.scala.provider;

import com.cleanroommc.cleanroom.boot.scala.ScalaShims;
import com.cleanroommc.cleanroom.boot.scala.ScalaShims.Shim;
import com.cleanroommc.cleanroom.boot.transform.ClassTransformer;
import com.cleanroommc.cleanroom.boot.transform.PoolFilter;
import com.cleanroommc.cleanroom.boot.transform.TransformPlan;
import com.cleanroommc.cleanroom.boot.transform.internal.TransformEngine;
import com.cleanroommc.cleanroom.boot.util.RawClassReader;
import com.cleanroommc.cleanroom.util.ZipEntries;

import org.jspecify.annotations.Nullable;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Rewrites a mod jar so it links against the relocated Scala 2.11 runtime in {@code scala211},
 * or against Cleanroom's shims when it only imported Scala or akka by accident.
 */
public final class ScalaRemapper {

    static final String LEGACY_PACKAGE = "scala211/";
    private static final String SCALA = "scala/";
    private static final String SCALA_DOT = "scala.";
    private static final String[][] LEGACY_STRING_SHIMS = buildLegacyStringShims();
    private static final PoolFilter SHIM_FILTER = PoolFilter.containsAnySubstring("scala/", "akka/japi/");
    private static final PoolFilter LEGACY_FILTER = PoolFilter.containsAnySubstring("scala", "akka/japi/");
    private static final PoolFilter PICKLE_FILTER = PoolFilter.containsAnyUtf8(PickleRemapper.SIGNATURE,
            PickleRemapper.LONG_SIGNATURE);

    private static final TransformPlan SHIM_PLAN = TransformPlan.build(editor -> editor.remap(remap -> {
        for (Map.Entry<String, Shim> entry : ScalaShims.SHIMS.entrySet()) {
            String from = entry.getKey();
            remap.type(from, entry.getValue().target()).dropInnerClass(from);
        }
    }));

    private static final TransformPlan LEGACY_PLAN = TransformPlan.build(editor -> editor.remap(remap -> {
        for (Map.Entry<String, Shim> entry : ScalaShims.SHIMS.entrySet()) {
            Shim shim = entry.getValue();
            if (shim.always()) {
                String from = entry.getKey();
                remap.type(from, shim.target()).dropInnerClass(from);
            }
        }
        remap.packagePrefix(SCALA, LEGACY_PACKAGE).mapStringConstants(ScalaRemapper::remapLegacyString);
    }));

    public static final ClassTransformer SHIM_TRANSFORMER = ClassTransformer.named("cleanroom:scala_shim")
            .beforeMixin()
            .signature("3")
            .requirePool(SHIM_FILTER)
            .plan(SHIM_PLAN);

    public static final ClassTransformer LEGACY_TRANSFORMER = ClassTransformer.named("cleanroom:scala_legacy")
            .beforeMixin()
            .signature("3")
            .requirePool(LEGACY_FILTER)
            .edit((_, editor) -> {
                editor.remap(remap -> {
                    for (Map.Entry<String, Shim> entry : ScalaShims.SHIMS.entrySet()) {
                        Shim shim = entry.getValue();
                        if (shim.always()) {
                            String from = entry.getKey();
                            remap.type(from, shim.target()).dropInnerClass(from);
                        }
                    }
                    remap.packagePrefix(SCALA, LEGACY_PACKAGE).mapStringConstants(ScalaRemapper::remapLegacyString);
                });
                PickleRemapper.applyAnnotations(editor.view(), editor);
            });

    private static final Pattern SIGNATURE_FILE = Pattern.compile("META-INF/([^/]+\\.(SF|RSA|DSA|EC)|SIG-[^/]+)",
            Pattern.CASE_INSENSITIVE);

    private ScalaRemapper() { }

    /**
     * @param legacy moves every other {@code scala} reference into {@code scala211}, otherwise only shims apply
     * @return the rewritten jar, without signature files as the classes no longer match them
     */
    public static byte[] remap(File jar, boolean legacy) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream((int) Math.min(jar.length() * 2, Integer.MAX_VALUE));
        try (ZipFile zip = new ZipFile(jar); ZipOutputStream out = new ZipOutputStream(bytes)) {
            out.setLevel(Deflater.BEST_SPEED);
            for (ZipEntry entry : Collections.list(zip.entries())) {
                String name = entry.getName();
                if (SIGNATURE_FILE.matcher(name).matches()) {
                    continue;
                }
                out.putNextEntry(new ZipEntry(name));
                if (!entry.isDirectory()) {
                    byte[] content = ZipEntries.read(zip, entry);
                    out.write(name.endsWith(".class") ? remapClass(content, legacy) : content);
                }
                out.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    public static byte[] remapClass(byte[] bytes, boolean legacy) {
        if (!legacy) {
            if (!SHIM_FILTER.matches(bytes)) {
                return bytes;
            }
            return TransformEngine.defaultEngine().apply(SHIM_PLAN.unwrap(), bytes);
        }
        if (!LEGACY_FILTER.matches(bytes)) {
            return bytes;
        }
        try (var pool = RawClassReader.sharedPool()) {
            if (!PICKLE_FILTER.unwrap().matches(pool, bytes)) {
                return TransformEngine.defaultEngine().apply(LEGACY_PLAN.unwrap(), bytes);
            }
            TransformPlan picklePlan = PickleRemapper.buildAnnotationPlan(bytes);
            if (picklePlan == null) {
                return TransformEngine.defaultEngine().apply(LEGACY_PLAN.unwrap(), bytes);
            }
            return TransformEngine.defaultEngine()
                    .applyFused(List.of(LEGACY_PLAN.unwrap(), picklePlan.unwrap()), bytes);
        }
    }

    private static String[][] buildLegacyStringShims() {
        List<String[]> pairs = new ArrayList<>();
        for (Map.Entry<String, Shim> entry : ScalaShims.SHIMS.entrySet()) {
            String name = entry.getKey();
            if (entry.getValue().always() && name.startsWith(SCALA)) {
                String target = entry.getValue().target();
                pairs.add(new String[] { name, target, name.replace('/', '.'), target.replace('/', '.') });
            }
        }
        return pairs.toArray(String[][]::new);
    }

    private static String remapLegacyString(String string) {
        if (!string.contains("scala")) {
            return string;
        }
        // A shim replaces these in the bytecode too, so no relocated class goes by their names
        for (String[] pair : LEGACY_STRING_SHIMS) {
            string = string.replace(pair[0], pair[1]).replace(pair[2], pair[3]);
        }
        String relocated = relocate(string, SCALA_DOT);
        if (relocated == null) {
            relocated = relocate(string, SCALA);
        }
        if (relocated == null && string.contains("Lscala/")) {
            relocated = string.replace("Lscala/", "L" + LEGACY_PACKAGE);
        }
        return relocated != null ? relocated : string;
    }

    private static @Nullable String relocate(String value, String prefix) {
        return value.startsWith(prefix) ? "scala211" + value.substring("scala".length()) : null;
    }

}
