/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.label.legacy;

import com.cleanroommc.cleanroom.label.Labels;
import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.cleanroom.util.Namespaced;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Maps ore names to item labels. The mapping only runs one way, because only legacy ore names reach a label through
 * {@code OreDictionary}.
 * <ol>
 *     <li>A name in {@value #TABLE} takes its row. A row may name another namespace, as {@code gaiaIngot} names
 *     {@code botania:ingots/gaia}, for names a mod kept out of a generic group on purpose.</li>
 *     <li>Else the name splits into words at each capital and at every character that isn't an ASCII letter or digit.
 *     The first word becomes its plural and the folder, and each later word a segment, except that a multiword tail in
 *     {@value #WORDS} stays one segment. So {@code dustTinyIron} is {@code cleanroom:dusts/tiny/iron} and
 *     {@code dyeLightBlue} is {@code cleanroom:dyes/light_blue}.</li>
 * </ol>
 * A table row marked {@code alias} misspells its label's primary name, such as {@code blockcopper} for
 * {@code blockCopper}.
 */
public final class OreNames {

    public static final String NAMESPACE = Labels.SHARED;

    static final String TABLE = "META-INF/cleanroom/ore-names.tsv";
    static final String WORDS = "META-INF/cleanroom/ore-words.txt";

    private static final Pattern TOKEN = Pattern.compile("[A-Z]+(?![a-z])[0-9]*|[A-Z]?[a-z]+[0-9]*|[0-9]+|[\\p{L}\\p{N}&&[^\\x00-\\x7F]]+");
    private static final Pattern MARKS = Pattern.compile("\\p{M}+");
    private static final Set<String> UNCOUNTED = Set.of("glass", "leaves");
    private static final Map<String, String> LABELS = new HashMap<>();
    private static final Set<String> ALIASES = new HashSet<>();
    private static final Set<String> JOINED = new HashSet<>(read(WORDS));

    static {
        for (String line : read(TABLE)) {
            if (line.startsWith("#")) {
                continue;
            }
            String[] parts = line.split("\t");
            if (parts.length < 2) {
                continue;
            }
            LABELS.put(parts[0], parts[1]);
            if (parts.length > 2 && parts[2].equals("alias")) {
                ALIASES.add(parts[0]);
            }
        }
    }

    private OreNames() { }

    public static Namespaced label(String ore) {
        String label = LABELS.get(ore);
        if (label == null) {
            return new Identifier(NAMESPACE, path(ore));
        }
        return label.indexOf(':') < 0 ? new Identifier(NAMESPACE, label) : Identifier.parse(label);
    }

    /**
     * Whether {@code ore} misspells another name of its label.
     */
    public static boolean alias(String ore) {
        return ALIASES.contains(ore);
    }

    private static String path(String ore) {
        List<String> words = new ArrayList<>();
        // Accents fold away, so café reads as cafe, and what stays outside ASCII is spelled out below
        Matcher tokens = TOKEN.matcher(MARKS.matcher(Normalizer.normalize(ore, Normalizer.Form.NFD)).replaceAll(""));
        while (tokens.find()) {
            String token = tokens.group();
            words.add(token.charAt(0) < 0x80 ? token.toLowerCase(Locale.ROOT) : "u-" + codePoints(token));
        }
        if (words.isEmpty()) {
            return "unnamed/" + codePoints(ore);
        }
        for (int k = 1; k < words.size() - 1; k++) {
            String tail = String.join("_", words.subList(k, words.size()));
            if (JOINED.contains(tail)) {
                words.subList(k, words.size()).clear();
                words.add(tail);
                break;
            }
        }
        words.set(0, plural(words.getFirst()));
        return String.join("/", words);
    }

    /**
     * Spells characters a label path can't hold as their code points, so distinct names keep distinct labels. The
     * {@code -} never shows up in a word of ASCII letters and digits.
     */
    private static String codePoints(String text) {
        return text.codePoints().mapToObj(Integer::toHexString).collect(Collectors.joining("-"));
    }

    private static String plural(String word) {
        if (UNCOUNTED.contains(word) || word.startsWith("u-") || word.endsWith("s") && !word.endsWith("ss")) {
            return word;
        }
        if (word.endsWith("ss") || word.endsWith("x") || word.endsWith("ch") || word.endsWith("sh")) {
            return word + "es";
        }
        if (word.endsWith("y") && word.length() > 1 && "aeiou".indexOf(word.charAt(word.length() - 2)) < 0) {
            return word.substring(0, word.length() - 1) + "ies";
        }
        return word + "s";
    }

    private static List<String> read(String resource) {
        try (InputStream in = OreNames.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException(resource + " is missing");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8)
                    .lines()
                    .filter(line -> !line.isBlank() && !line.startsWith("#"))
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

}
