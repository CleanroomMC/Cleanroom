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

import com.cleanroommc.cleanroom.boot.bedrock.Facets.LibraryFile;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.About;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Art;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Code;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Compatibility;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Dependency;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.EnabledSide;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Entrypoints;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Kind;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Network;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Order;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Person;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Presence;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.PrimerOrder;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.PrimerOrder.Stage;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Relation;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Relations;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Tamper;
import com.cleanroommc.cleanroom.util.Digests;
import com.cleanroommc.cleanroom.util.FileSchema;
import com.cleanroommc.cleanroom.util.ZipEntries;
import com.cleanroommc.vectra.api.map.objs.Obj2IntMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.Strictness;
import org.apache.maven.artifact.versioning.InvalidVersionSpecificationException;
import org.apache.maven.artifact.versioning.VersionRange;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Reads {@code mod.json} and {@code stratum.json}, and finds a mod's entrypoints in its code index.
 */
public final class ModDescriptors {

    public static final String MOD = "com/cleanroommc/cleanroom/mod/Mod";
    public static final String CLIENT_MOD = "com/cleanroommc/cleanroom/mod/ClientMod";
    public static final String SERVER_MOD = "com/cleanroommc/cleanroom/mod/ServerMod";
    public static final String PRIMER = "com/cleanroommc/cleanroom/boot/primer/Primer";

    private static final Gson GSON = new GsonBuilder().setStrictness(Strictness.LEGACY_STRICT).create();
    private static final Pattern ID = Pattern.compile("[a-z][a-z0-9_]{1,63}");
    private static final Pattern MAVEN_KEY = Pattern.compile("[A-Za-z0-9_.+-]+:[A-Za-z0-9_.+-]+(:[A-Za-z0-9_.+-]+)?");

    private ModDescriptors() { }

    /**
     * @param file     {@link ModDescriptor#MOD_FILE} or {@link ModDescriptor#STRATUM_FILE}
     * @param where    the source, for messages
     * @param problems joined by every mistake in the file, each with its JSON path
     * @return null when the file has a problem
     */
    public static @Nullable ModDescriptor parse(byte[] bytes, String file, Object where, List<String> problems) {
        return parse(bytes, file, where, problems, Parse::descriptor);
    }

    private static <T> @Nullable T parse(byte[] bytes, String file, Object where, List<String> problems,
            BiFunction<Parse, JsonObject, @Nullable T> reader) {
        Parse parse = new Parse(file.equals(ModDescriptor.STRATUM_FILE), file + " in " + where, new ArrayList<>());
        JsonObject root = parse.root(bytes);
        T read = root == null ? null : reader.apply(parse, root);
        problems.addAll(parse.problems);
        return parse.problems.isEmpty() ? read : null;
    }

    /**
     * Reads a file under {@link ModDescriptor#LIBRARY_DIRECTORY}. Its {@code maven} key becomes the id, and its version
     * is empty when the file leaves it out.
     *
     * @param file     the entry's name, for messages
     * @param where    the source, for messages
     * @param problems joined by every mistake in the file, each with its JSON path
     * @return null when the file has a problem
     */
    public static @Nullable LibraryFile parseLibrary(byte[] bytes, String file, Object where, List<String> problems) {
        return parse(bytes, file, where, problems, Parse::library);
    }

    /**
     * A SHA-256 over every entry but {@link ModDescriptor#DIGEST_FILE}, in name order. Each entry adds its name in UTF-8,
     * a zero byte and its bytes.
     */
    public static String digest(Path jar) throws IOException {
        MessageDigest digest = Digests.sha256();
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            List<? extends ZipEntry> entries = zip.stream()
                    .filter(entry -> !entry.isDirectory() && !entry.getName().equals(ModDescriptor.DIGEST_FILE))
                    .sorted((a, b) -> a.getName().compareTo(b.getName()))
                    .toList();
            byte[] buffer = new byte[1 << 16];
            for (ZipEntry entry : entries) {
                digest.update(entry.getName().getBytes(StandardCharsets.UTF_8));
                digest.update((byte) 0);
                ZipEntries.digest(zip, entry, digest, buffer);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    /**
     * The concrete classes of the source that implement {@link #MOD}, {@link #CLIENT_MOD}, {@link #SERVER_MOD} or
     * {@link #PRIMER}, directly or through a superclass or interface the source also holds.
     *
     * @param problems joined when two classes implement one interface, or one class implements two of them
     */
    static Entrypoints entrypoints(CodeIndex code, Object where, List<String> problems) {
        // A bound index has no names of its own left to rule the source out with
        if (!code.bound()) {
            NamePool names = code.local().names();
            if (!names.contains(MOD)
                    && !names.contains(CLIENT_MOD)
                    && !names.contains(SERVER_MOD)
                    && !names.contains(PRIMER)) {
                return Entrypoints.NONE;
            }
        }
        Obj2IntMap<String> kinds = Obj2IntMap.create();
        List<List<String>> found = List.of(new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        for (int i = 0; i < code.classes().size(); i++) {
            ClassInfo.Header header = code.header(i);
            if (header == null || (header.access() & (ClassFile.ACC_INTERFACE | ClassFile.ACC_ABSTRACT)) != 0) {
                continue;
            }
            int kind = kinds(code, header.internalName(), kinds);
            if (Integer.bitCount(kind) > 1) {
                problems.add(header.name() + " in " + where
                                + " implements more than one of Mod, ClientMod, ServerMod and Primer. Each needs a "
                                + "class of its own, so a side's code never loads on the other side and game code "
                                + "never loads at boot");
            }
            for (int bit = 0; bit < 4; bit++) {
                if ((kind & 1 << bit) != 0) {
                    found.get(bit).add(header.internalName());
                }
            }
        }
        String[] labels = { "Mod", "ClientMod", "ServerMod", "Primer" };
        for (int bit = 0; bit < 4; bit++) {
            if (found.get(bit).size() > 1) {
                problems.add(where + " holds more than one " + labels[bit] + ", and a mod has at most one: "
                                + found.get(bit).stream().map(name -> name.replace('/', '.')).toList());
            }
        }
        return new Entrypoints(first(found.get(0)), first(found.get(1)), first(found.get(2)), first(found.get(3)));
    }

    private static @Nullable String first(List<String> names) {
        return names.isEmpty() ? null : names.getFirst();
    }

    private static int kinds(CodeIndex code, @Nullable String name, Obj2IntMap<String> known) {
        if (name == null) {
            return 0;
        }
        switch (name) {
            case MOD:
                return 1;
            case CLIENT_MOD:
                return 2;
            case SERVER_MOD:
                return 4;
            case PRIMER:
                return 8;
            default:
        }
        int cached = known.getOrDefault(name, -1);
        if (cached >= 0) {
            return cached;
        }
        known.put(name, 0);
        ClassInfo.Header header = code.header(name);
        int kind = 0;
        if (header != null) {
            kind = kinds(code, header.superName(), known);
            for (String implemented : header.interfaces()) {
                kind |= kinds(code, implemented, known);
            }
        }
        known.put(name, kind);
        return kind;
    }

    private record Parse(boolean stratum, String where, List<String> problems) {

        void problem(String path, String message) {
            problems.add(where + ": " + path + " " + message);
        }

        @Nullable
        ModDescriptor descriptor(JsonObject root) {
            String id = string(root, "$", "id");
            if (id == null) {
                problem("$.id", "is required");
            } else if (!ID.matcher(id).matches()) {
                problem("$.id", "'" + id + "' must match " + ID.pattern());
            }
            String version = string(root, "$", "version");
            if (version == null || version.isBlank()) {
                problem("$.version", "is required");
            } else if (version.contains("${")) {
                problem("$.version", "'" + version + "' still holds a placeholder the build should have expanded");
            }
            String name = string(root, "$", "name");
            About about = about(root, string(modOnly(root, "updates"), "$", "updates"));

            List<Dependency> dependencies = new ArrayList<>();
            dependencies(root, "requires", Relation.REQUIRES, dependencies);
            dependencies(root, "optional", Relation.OPTIONAL, dependencies);
            dependencies(root, "conflicts", Relation.CONFLICTS, dependencies);

            EnabledSide side = choice(modOnly(root, "side"), "side", EnabledSide.values(), EnabledSide.BOTH);
            int java = javaVersion(modOnly(root, "java"));
            Network network = network(modOnly(root, "network"), side);
            JsonObject since = object(root, "$", "compatibleSince");
            String networkSince = since == null ? null : string(since, "$.compatibleSince", "network");
            if (stratum && networkSince != null) {
                problem("$.compatibleSince.network", "is not allowed in a stratum, whose data the server syncs");
            }
            JsonObject custom = custom(root);
            if (id == null || version == null) {
                return null;
            }
            // Read in file order, so problems are reported in the order the members appear
            Kind kind = choice(modOnly(root, "kind"), "kind", Kind.values(), Kind.MOD);
            List<String> before = ordering(root, "$", "before");
            List<String> after = ordering(root, "$", "after");
            List<String> provides = strings(root, "$", "provides");
            String savesSince = since == null ? null : string(since, "$.compatibleSince", "saves");
            boolean checkForTamper = bool(modOnly(root, "checkForTamper"), "checkForTamper");
            List<String> mixins = strings(modOnly(root, "mixins"), "$", "mixins");
            List<String> accessTransformers = strings(modOnly(root, "accessTransformers"), "$", "accessTransformers");
            List<String> instance = instance(modOnly(root, "instance"));
            PrimerOrder primer = primer(modOnly(root, "primer"));
            return new ModDescriptor(stratum, id, version, name == null ? id : name, kind, side, java, about,
                    new Relations(dependencies, before, after, provides), new Compatibility(network, networkSince,
                            savesSince),
                    new Code(mixins, accessTransformers, Entrypoints.NONE, primer), instance, checkForTamper,
                    Tamper.NONE, custom == null ? new JsonObject() : custom);
        }

        @Nullable
        JsonObject root(byte[] bytes) {
            try {
                JsonElement root = GSON.fromJson(new String(bytes, StandardCharsets.UTF_8), JsonElement.class);
                if (root != null && root.isJsonObject()) {
                    return ModDescriptor.SCHEMA.read(root.getAsJsonObject(), where);
                }
                problem("$", "must be an object");
            } catch (FileSchema.UnsupportedSchemaException e) {
                problems.add(e.getMessage());
            } catch (JsonParseException e) {
                problem("$", "is malformed, " + e.getMessage());
            }
            return null;
        }

        @Nullable
        LibraryFile library(JsonObject root) {
            String key = string(root, "$", "maven");
            if (key == null) {
                problem("$.maven", "is required");
            } else if (!MAVEN_KEY.matcher(key).matches()) {
                problem("$.maven", "'" + key + "' must be a Maven key, such as 'com.example:library'");
            }
            String version = string(root, "$", "version");
            if (version != null && version.contains("${")) {
                problem("$.version", "'" + version + "' still holds a placeholder the build should have expanded");
            }
            String name = string(root, "$", "name");
            About about = about(root, null);
            List<String> requiredBy = strings(root, "$", "requiredBy");
            for (String id : requiredBy) {
                if (!ID.matcher(id).matches() && !MAVEN_KEY.matcher(id).matches()) {
                    problem("$.requiredBy", "'" + id + "' must be a mod id or a Maven key");
                }
            }
            JsonObject custom = custom(root);
            if (key == null || !MAVEN_KEY.matcher(key).matches()) {
                return null;
            }
            return new LibraryFile(new ModDescriptor(false, key, version == null ? "" : version,
                            name == null ? key.split(":")[1] : name, Kind.LIBRARY, EnabledSide.BOTH,
                            ModDescriptor.DEFAULT_JAVA_VERSION, about, new Relations(List.of(), List.of(), List.of(),
                                    List.of()),
                            new Compatibility(Network.NONE, null, null), new Code(List.of(), List.of(),
                                    Entrypoints.NONE, null),
                            List.of(), false, Tamper.NONE, custom == null ? new JsonObject() : custom),
                    requiredBy);
        }

        /**
         * Joins a problem when a stratum sets the member.
         *
         * @return {@code root}
         */
        private JsonObject modOnly(JsonObject root, String key) {
            if (stratum && root.has(key)) {
                problem("$." + key, "is not allowed in a stratum, which holds no code");
            }
            return root;
        }

        private About about(JsonObject root, @Nullable String updates) {
            return new About(string(root, "$", "summary"), string(root, "$", "description"), string(root, "$",
                            "license"),
                    people(root, "authors"), people(root, "contributors"), string(root, "$", "credits"), links(root),
                    art(root), updates);
        }

        private Map<String, String> links(JsonObject root) {
            Obj2ObjOrderedMap<String, String> links = Obj2ObjMap.linked();
            JsonObject linked = object(root, "$", "links");
            if (linked != null) {
                for (String key : linked.keySet()) {
                    String url = string(linked, "$.links", key);
                    if (url != null) {
                        links.put(key, url);
                    }
                }
            }
            return links.asMap();
        }

        private Art art(JsonObject root) {
            JsonObject artwork = object(root, "$", "art");
            if (artwork == null) {
                return new Art(null, null, null, null, List.of());
            }
            String icon = string(artwork, "$.art", "icon");
            if (icon != null) {
                icon = icon.replaceFirst("^/+", "");
                if (icon.isEmpty()) {
                    icon = null;
                }
            }
            return new Art(icon, string(artwork, "$.art", "item"), string(artwork, "$.art", "banner"), string(artwork,
                            "$.art", "background"),
                    strings(artwork, "$.art", "screenshots"));
        }

        private @Nullable JsonObject custom(JsonObject root) {
            JsonObject custom = object(root, "$", "custom");
            if (custom != null) {
                for (String key : custom.keySet()) {
                    if (key.indexOf(':') <= 0) {
                        problem("$.custom." + key, "must be namespaced, such as 'modid:" + key + "'");
                    }
                }
            }
            return custom;
        }

        /**
         * One level for both sides, or one per side. A side the member leaves out gets Forge's rule, and a mod that loads
         * on one side only is never needed on the other.
         */
        private Network network(JsonObject root, EnabledSide side) {
            Network fallback = stratum || side != EnabledSide.BOTH ? Network.NONE : Network.FORGE;
            JsonElement value = root.get("network");
            if (value == null) {
                return fallback;
            }
            Network network;
            if (value.isJsonObject()) {
                network = new Network(choice(value.getAsJsonObject(), "$.network", "client", Presence.values(),
                                fallback.client()),
                        choice(value.getAsJsonObject(), "$.network", "server", Presence.values(), fallback.server()));
            } else {
                Presence both = choice(root, "network", Presence.values(), Presence.REQUIRED);
                network = new Network(both, both);
            }
            for (EnabledSide other : List.of(EnabledSide.CLIENT, EnabledSide.SERVER)) {
                if (side != EnabledSide.BOTH
                        && side != other
                        && network.on(other == EnabledSide.CLIENT) == Presence.REQUIRED) {
                    String name = other.name().toLowerCase(Locale.ROOT);
                    problem("$.network", "requires the mod on the " + name + ", where 'side' keeps it from loading");
                }
            }
            return network;
        }

        /**
         * Naming a coremod puts the primer in the legacy stage, so {@code stage} can't be set beside it.
         */
        private @Nullable PrimerOrder primer(JsonObject root) {
            JsonObject primer = object(root, "$", "primer");
            if (primer == null) {
                return null;
            }
            Stage stage = choice(primer, "$.primer", "stage", new Stage[] { Stage.EARLY, Stage.LATE }, Stage.EARLY);
            JsonObject coremods = object(primer, "$.primer", "coremods");
            List<String> coremodsBefore = coremods == null
                    ? List.of()
                    : ordering(coremods, "$.primer.coremods", "before");
            List<String> coremodsAfter = coremods == null
                    ? List.of()
                    : ordering(coremods, "$.primer.coremods", "after");
            if (!coremodsBefore.isEmpty() || !coremodsAfter.isEmpty()) {
                if (primer.has("stage")) {
                    problem("$.primer.stage",
                            "can't be set beside 'coremods', which puts the primer in the legacy stage");
                }
                stage = Stage.LEGACY;
            }
            return new PrimerOrder(stage, ordering(primer, "$.primer", "before"), ordering(primer, "$.primer", "after"),
                    coremodsBefore, coremodsAfter);
        }

        private void dependencies(JsonObject root, String key, Relation relation, List<Dependency> out) {
            JsonObject map = object(root, "$", key);
            if (map == null) {
                return;
            }
            Order order = relation == Relation.CONFLICTS ? Order.NONE : Order.AFTER;
            String at = "$." + key;
            for (Map.Entry<String, JsonElement> entry : map.entrySet()) {
                String id = entry.getKey();
                if (id.equals("*")) {
                    problem(at, "can't hold '*', name each mod instead");
                }
                JsonElement value = entry.getValue();
                if (value.isJsonObject()) {
                    JsonObject rule = value.getAsJsonObject();
                    String path = at + "." + id;
                    String range = string(rule, path, "version");
                    out.add(new Dependency(relation, id, range(path + ".version", range == null ? "*" : range), string(
                                    rule, path, "reason"),
                            string(rule, path, "link"), choice(rule, path, "side", EnabledSide.values(),
                                    EnabledSide.BOTH),
                            relation == Relation.CONFLICTS
                                    ? Order.NONE
                                    : choice(rule, path, "order", Order.values(), order)));
                } else {
                    String range = string(map, at, id);
                    out.add(new Dependency(relation, id, range(at + "." + id, range == null ? "*" : range), null, null,
                            EnabledSide.BOTH, order));
                }
            }
        }

        private String range(String path, String range) {
            if (range.equals("*")) {
                return range;
            }
            try {
                if (!range.startsWith("[") && !range.startsWith("(")) {
                    throw new InvalidVersionSpecificationException("a bare version is not a range");
                }
                VersionRange.createFromVersionSpec(range);
            } catch (InvalidVersionSpecificationException e) {
                problem(path, "'" + range + "' must be '*' or a range such as '[1.2,)' or '[1.0,2.0)'");
            }
            return range;
        }

        private List<Person> people(JsonObject root, String key) {
            JsonElement value = root.get(key);
            if (value == null) {
                return List.of();
            }
            if (!value.isJsonArray()) {
                problem("$." + key, "must be a list");
                return List.of();
            }
            List<Person> out = new ArrayList<>();
            for (int i = 0; i < value.getAsJsonArray().size(); i++) {
                JsonElement person = value.getAsJsonArray().get(i);
                String path = "$." + key + "[" + i + "]";
                if (person.isJsonObject()) {
                    String name = string(person.getAsJsonObject(), path, "name");
                    if (name == null) {
                        problem(path + ".name", "is required");
                    } else {
                        out.add(new Person(name, string(person.getAsJsonObject(), path, "role"), string(
                                        person.getAsJsonObject(), path, "link")));
                    }
                } else if (person.isJsonPrimitive() && person.getAsJsonPrimitive().isString()) {
                    out.add(new Person(person.getAsString(), null, null));
                } else {
                    problem(path, "must be a name or an object with a name");
                }
            }
            return out;
        }

        private int javaVersion(JsonObject root) {
            JsonElement value = root.get("java");
            if (value == null) {
                return ModDescriptor.DEFAULT_JAVA_VERSION;
            }
            if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber()) {
                try {
                    int version = value.getAsBigDecimal().intValueExact();
                    if (version >= 1) {
                        return version;
                    }
                } catch (ArithmeticException | NumberFormatException ignored) {
                    // Falls through to report the problem
                }
            }
            problem("$.java", "must be a positive whole number");
            return ModDescriptor.DEFAULT_JAVA_VERSION;
        }

        private boolean bool(JsonObject root, String key) {
            JsonElement value = root.get(key);
            if (value == null) {
                return false;
            }
            if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean()) {
                return value.getAsBoolean();
            }
            problem("$." + key, "must be true or false");
            return false;
        }

        private <E extends Enum<E>> E choice(JsonObject root, String key, E[] values, E fallback) {
            return choice(root, "$", key, values, fallback);
        }

        private <E extends Enum<E>> E choice(JsonObject root, String path, String key, E[] values, E fallback) {
            String chosen = string(root, path, key);
            if (chosen == null) {
                return fallback;
            }
            for (E value : values) {
                if (value.name().toLowerCase(Locale.ROOT).equals(chosen)) {
                    return value;
                }
            }
            List<String> names = new ArrayList<>();
            for (E value : values) {
                names.add(value.name().toLowerCase(Locale.ROOT));
            }
            problem(path + "." + key, "'" + chosen + "' must be one of " + names);
            return fallback;
        }

        private @Nullable String string(JsonObject root, String path, String key) {
            JsonElement value = root.get(key);
            if (value == null) {
                return null;
            }
            if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()) {
                return value.getAsString();
            }
            problem(path + "." + key, "must be a string");
            return null;
        }

        private @Nullable JsonObject object(JsonObject root, String path, String key) {
            JsonElement value = root.get(key);
            if (value == null) {
                return null;
            }
            if (value.isJsonObject()) {
                return value.getAsJsonObject();
            }
            problem(path + "." + key, "must be an object");
            return null;
        }

        /**
         * Paths relative to the game directory, written with {@code /}, that never leave it.
         */
        private List<String> instance(JsonObject root) {
            List<String> paths = strings(root, "$", "instance");
            for (String path : paths) {
                if (path.startsWith("/")
                        || path.indexOf('\\') >= 0
                        || path.indexOf(':') >= 0
                        || Arrays.stream(path.split("/"))
                                .anyMatch(part -> part.isEmpty() || part.equals(".") || part.equals(".."))) {
                    problem("$.instance", "'" + path + "' must be a path inside the game directory, written with '/'");
                    return List.of();
                }
            }
            return paths;
        }

        private List<String> ordering(JsonObject root, String path, String key) {
            List<String> ids = strings(root, path, key);
            if (ids.contains("*")) {
                problem(path + "." + key, "can't hold '*', name each mod instead");
            }
            return ids;
        }

        private List<String> strings(JsonObject root, String path, String key) {
            JsonElement value = root.get(key);
            if (value == null) {
                return List.of();
            }
            if (!value.isJsonArray()) {
                problem(path + "." + key, "must be a list of strings");
                return List.of();
            }
            List<String> out = new ArrayList<>();
            for (JsonElement element : value.getAsJsonArray()) {
                if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) {
                    out.add(element.getAsString());
                } else {
                    problem(path + "." + key, "must be a list of strings");
                    return List.of();
                }
            }
            return out;
        }

    }

}
