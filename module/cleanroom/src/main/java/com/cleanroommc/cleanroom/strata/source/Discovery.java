/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata.source;

import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor;
import com.cleanroommc.cleanroom.strata.Decoder;
import com.cleanroommc.cleanroom.strata.Vein;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.cleanroom.util.Namespaced;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Finds a category's files in one stratum, at {@code <root>/<namespace>/<category>/**.<suffix>}.
 */
public final class Discovery {

    private static final String ASSETS = "assets";
    /**
     * The categories Forge loads itself, skipping names that start with {@code _}.
     */
    private static final Set<String> FORGE_CATEGORIES = Set.of("recipes", "advancements");

    private Discovery() { }

    /**
     * @return {@code assets/<namespace>/<kind>/}, where 1.12 keeps a category
     */
    public static String legacyPath(String namespace, String kind) {
        return ASSETS + '/' + namespace + '/' + kind + '/';
    }

    /**
     * Every file of {@code vein} in {@code stratum}, each decoder's sorted by namespace then name.
     * <p>
     * Strata-aware sources are read at the new layout only. Legacy sources, which are the game jar, Forge mods and old
     * resource packs, are read at their 1.12 locations only, and yield nothing for a category that had none.
     * <p>
     * At the new layout, a file whose namespace or path has an uppercase letter is skipped with a WARN, because
     * {@link Identifier} lowercases and {@code Iron.json} and {@code iron.json} would fold into one id. Legacy
     * files keep their 1.12 loader's case rules, so their ids are lowercased. An {@linkplain Stratum#adapted() adapted}
     * pack yields only the lang files {@code LegacyV2Adapter} asks for, under lowercase ids.
     */
    public static List<Sample> files(Vein<?, ?> vein, Stratum stratum) {
        List<Sample> out = new ArrayList<>();
        StratumIndex source = stratum.source();
        if (source == null) {
            return out;
        }
        for (Decoder<?> decoder : vein.decoders()) {
            String suffix = decoder.suffix();
            if (!newLayout(vein, stratum)) {
                legacy(vein, stratum, source, suffix, out);
            } else if (vein.namespaceFile()) {
                namespaceFiles(vein, stratum, source, suffix, out);
            } else {
                layout(vein, stratum, source, suffix, out);
            }
        }
        out.removeIf(file -> !vein.reads(file.id()));
        return out;
    }

    /**
     * The files of one id, as {@link #files} finds them, without listing the whole stratum.
     */
    public static List<Sample> files(Vein<?, ?> vein, Stratum stratum, Namespaced id) {
        List<Sample> out = new ArrayList<>();
        StratumIndex source = stratum.source();
        if (source == null || !vein.reads(id)) {
            return out;
        }
        boolean newLayout = newLayout(vein, stratum);
        for (Decoder<?> decoder : vein.decoders()) {
            String name = newLayout
                    ? name(vein, stratum, id, decoder.suffix())
                    : legacyName(vein, id, decoder.suffix());
            if (name != null && source.has(name)) {
                out.add(new Sample(id, stratum, name, !newLayout));
            }
        }
        return out;
    }

    /**
     * {@code LegacyV2Adapter}'s rename, with the case change in the root locale.
     */
    public static String legacyLang(String path) {
        if (path.startsWith("lang/") && path.endsWith(".lang") && !path.equals("lang/swg_de.lang")) {
            int underscore = path.indexOf('_');
            if (underscore != -1) {
                return path.substring(0, underscore + 1) + path.substring(underscore + 1, path.indexOf('.', underscore))
                                .toUpperCase(Locale.ROOT)
                        + ".lang";
            }
        }
        return path;
    }

    /**
     * The game jar's client assets already sit at the new layout.
     */
    private static boolean newLayout(Vein<?, ?> vein, Stratum stratum) {
        return !stratum.legacy() || stratum.band() == Stratum.Band.VANILLA && vein.directory().equals(ASSETS);
    }

    private static @Nullable String name(Vein<?, ?> vein, Stratum stratum, Namespaced id, String suffix) {
        String namespace = id.namespace();
        String path = id.path();
        if (!isLowerCase(namespace) || !isLowerCase(path)) {
            return null;
        }
        String root = vein.directory() + '/' + namespace + '/';
        if (vein.namespaceFile()) {
            return path.equals(vein.category()) ? root + path + suffix : null;
        }
        String relative = vein.category() + '/' + path + suffix;
        if (stratum.adapted()) {
            relative = legacyLang(relative);
            if (!relative.equals(legacyLang(relative.toLowerCase(Locale.ROOT)))) {
                return null;
            }
        }
        return root + relative;
    }

    private static @Nullable String legacyName(Vein<?, ?> vein, Namespaced id, String suffix) {
        String category = vein.category();
        if (vein.namespaceFile()
                || !vein.legacyAssets()
                || FORGE_CATEGORIES.contains(category) && id.path().startsWith("_")) {
            return null;
        }
        return legacyPath(id.namespace(), category) + id.path() + suffix;
    }

    private static void layout(Vein<?, ?> vein, Stratum stratum, StratumIndex source, String suffix, List<Sample> out) {
        String root = vein.directory();
        for (String namespace : source.directories(root)) {
            String prefix = root + '/' + namespace + '/' + vein.category() + '/';
            for (String name : source.files(prefix)) {
                if (!name.endsWith(suffix)) {
                    continue;
                }
                String path = name.substring(prefix.length(), name.length() - suffix.length());
                if (stratum.adapted()) {
                    String relative = name.substring(root.length() + namespace.length() + 2);
                    if (!relative.equals(legacyLang(relative.toLowerCase(Locale.ROOT)))) {
                        continue;
                    }
                    path = path.toLowerCase(Locale.ROOT);
                }
                add(stratum, namespace, path, name, out);
            }
        }
    }

    private static void namespaceFiles(Vein<?, ?> vein, Stratum stratum, StratumIndex source, String suffix,
            List<Sample> out) {
        for (String namespace : source.directories(vein.directory())) {
            String name = vein.directory() + '/' + namespace + '/' + vein.category() + suffix;
            if (source.has(name)) {
                add(stratum, namespace, vein.category(), name, out);
            }
        }
    }

    private static void add(Stratum stratum, String namespace, String path, String name, List<Sample> out) {
        if (isLowerCase(namespace) && isLowerCase(path)) {
            out.add(new Sample(new Identifier(namespace, path), stratum, name, false));
        } else {
            CleanroomLog.strata()
                    .warn("Skipping {} from '{}', because resource ids must be lowercase", name, stratum.name());
        }
    }

    private static void legacy(Vein<?, ?> vein, Stratum stratum, StratumIndex source, String suffix, List<Sample> out) {
        if (vein.namespaceFile() || !vein.legacyAssets()) {
            return;
        }
        String root = vein.directory();
        String category = vein.category();
        if (!root.equals(ASSETS)
                && source.directories(root)
                        .stream()
                        .anyMatch(namespace -> !source.files(root + '/' + namespace + '/' + category + '/')
                                .isEmpty())) {
            CleanroomLog.strata()
                    .warn("'{}' ships {}/<ns>/{}/ but no {}, so it is read at assets/<ns>/{}/ only. A stratum "
                                    + "needs {} and a mod needs mod.json to read the new layout",
                            stratum.name(), root, category, ModDescriptor.STRATUM_FILE, category,
                            ModDescriptor.STRATUM_FILE);
        }
        // Forge keeps constants and factories beside the entries
        boolean forge = FORGE_CATEGORIES.contains(category);
        for (String namespace : source.directories(ASSETS)) {
            String prefix = legacyPath(namespace, category);
            for (String name : source.files(prefix)) {
                if (name.endsWith(suffix) && !(forge && name.startsWith("_", prefix.length()))) {
                    String path = name.substring(prefix.length(), name.length() - suffix.length());
                    out.add(new Sample(new Identifier(namespace, path), stratum, name, true));
                }
            }
        }
    }

    private static boolean isLowerCase(String s) {
        for (int i = 0, len = s.length(); i < len; i++) {
            char c = s.charAt(i);
            if (c >= 'A' && c <= 'Z') {
                return false;
            }
            if (c > 0x7F) {
                return s.equals(s.toLowerCase(Locale.ROOT));
            }
        }
        return true;
    }

}
