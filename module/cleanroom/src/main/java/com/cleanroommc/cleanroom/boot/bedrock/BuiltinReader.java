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

import com.cleanroommc.cleanroom.boot.bedrock.Facets.MixinContainer;
import com.cleanroommc.cleanroom.boot.bedrock.Facets.ModInfo;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Entrypoints;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Tamper;
import com.cleanroommc.cleanroom.boot.scala.ScalaScanner;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;
import com.cleanroommc.vectra.api.set.objs.ObjOrderedSet;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.google.gson.Strictness;
import org.jspecify.annotations.Nullable;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Pattern;

enum BuiltinReader implements SourceDigestService {

    MOD("cleanroom:mod") {

        @Override
        public void read(Content content) throws IOException {
            SourceScan scan = content.scan();
            boolean mod = content.has(ModDescriptor.MOD_FILE);
            boolean stratum = content.has(ModDescriptor.STRATUM_FILE);
            List<String> problems = new ArrayList<>();
            Entrypoints entrypoints = ModDescriptors.entrypoints(content.code(), scan.source(), problems);
            if (!mod) {
                if (!entrypoints.equals(Entrypoints.NONE)) {
                    problems.add(scan.source() + " holds a Mod, ClientMod, ServerMod or Primer and no "
                                    + ModDescriptor.MOD_FILE + ". Add one at the source's root, or the mod can't load");
                }
                if (stratum && !scan.classes().isEmpty()) {
                    problems.add(scan.source() + " is a stratum, which holds only data and assets, and it holds "
                                    + scan.classes().size() + " classes. A source with code needs "
                                    + ModDescriptor.MOD_FILE);
                }
            } else if (stratum) {
                problems.add(scan.source() + " holds both " + ModDescriptor.MOD_FILE + " and "
                                + ModDescriptor.STRATUM_FILE + ". A mod needs only " + ModDescriptor.MOD_FILE);
            }
            if (mod || stratum) {
                String file = mod ? ModDescriptor.MOD_FILE : ModDescriptor.STRATUM_FILE;
                ModDescriptor descriptor = ModDescriptors.parse(Objects.requireNonNull(content.read(file)), file,
                        scan.source(), problems);
                if (descriptor != null
                        && descriptor.java() <= Runtime.version().feature()
                        && entrypoints.primer() == null
                        && descriptor.code().primer() != null) {
                    problems.add(file + " in " + scan.source() + ": $.primer is set, and the source holds no Primer");
                }
                if (descriptor != null && problems.isEmpty()) {
                    content.attach(Facets.MOD, descriptor.with(entrypoints, tamper(content, descriptor)));
                }
                if (mod && (content.has("mcmod.info") || scan.manifest().containsKey(ManifestKeys.MOD_TYPE))) {
                    CleanroomLog.bedrock()
                            .warn("{} is a Cleanroom mod, so its mcmod.info, @Mod classes and ModType are ignored",
                                    scan.source());
                }
            }
            if (!problems.isEmpty()) {
                content.attach(Facets.MOD_PROBLEMS, problems);
            }
        }

        @Override
        public int version() {
            return 4;
        }

        @Override
        public Set<String> before() {
            return Set.of("cleanroom:forge_mod", "cleanroom:pre_bedrock_mod", "cleanroom:mixin_container",
                    "cleanroom:access_transformers", "cleanroom:strata_pack");
        }

    },
    FORGE_MOD("cleanroom:forge_mod") {

        @Override
        public void read(Content content) throws IOException {
            if (content.has(ModDescriptor.MOD_FILE) || content.has(ModDescriptor.STRATUM_FILE)) {
                return;
            }
            Obj2ObjMap<String, String> manifest = content.scan().manifest();
            String special = SPECIAL_IDS.get(manifest.getOrDefault(ManifestKeys.TWEAK_CLASS, ""));
            special = special != null ? special : SPECIAL_IDS.get(manifest.getOrDefault(ManifestKeys.CORE_PLUGIN, ""));
            if (special != null) {
                content.attach(Facets.FORGE_MOD, List.of(new ModInfo(special, special, null, List.of(), null)));
                return;
            }
            Obj2ObjOrderedMap<String, ModInfo> mods = Obj2ObjMap.linked();
            byte[] info = content.read("mcmod.info");
            if (info != null) {
                content.attach(Facets.FORGE_METADATA, info);
                try {
                    modInfo(info).forEach(mod -> mods.putIfAbsent(mod.id(), mod));
                } catch (JsonParseException | IllegalStateException | UnsupportedOperationException e) {
                    CleanroomLog.bedrock()
                            .warn("Skipping the mcmod.info of {}, because it is malformed: {}", content.scan().source(),
                                    e.getMessage());
                }
            }
            for (String className : content.code().annotated(MOD_ANNOTATION)) {
                ClassInfo type = content.code().info(className);
                for (ClassInfo.Annotation annotation : type == null
                        ? List.<ClassInfo.Annotation>of()
                        : type.annotations()) {
                    if (annotation.descriptor().equals(MOD_ANNOTATION)
                            && annotation.values().get("modid") instanceof String id
                            && !id.isBlank()) {
                        ModInfo known = mods.get(id);
                        ObjOrderedSet<String> dependencies = ObjSet.linked();
                        if (known != null) {
                            known.dependencies().forEach(dependencies::add);
                        }
                        String declared = annotation.values().get("dependencies") instanceof String given ? given : "";
                        // `required-after:id@[1.0,)`, `after:id` or `required:id`, split by ; or , once the versions are gone
                        for (String dependency : VERSION.matcher(declared).replaceAll("").split("[;,]")) {
                            String label = dependency.substring(dependency.indexOf(':') + 1).strip();
                            if (!label.isEmpty()) {
                                dependencies.add(label);
                            }
                        }
                        String name = annotation.values().get("name") instanceof String given && !given.isEmpty()
                                ? given
                                : known == null ? id : known.name();
                        String version = annotation.values().get("version") instanceof String given && !given.isEmpty()
                                ? given
                                : known == null ? null : known.version();
                        // Forge reads mcmod.info's dependency information only for a mod that asks for its metadata
                        boolean metadata = Boolean.TRUE.equals(annotation.values().get("useMetadata"))
                                && known != null
                                && known.rules() != null;
                        String minecraft = annotation.values().get("acceptedMinecraftVersions") instanceof String given
                                && !given.isBlank()
                                ? given
                                : null;
                        boolean client = Boolean.TRUE.equals(annotation.values().get("clientSideOnly"));
                        boolean server = Boolean.TRUE.equals(annotation.values().get("serverSideOnly"));
                        mods.put(id, new ModInfo(id, name, version, dependencies.stream().toList(), className,
                                        metadata ? known.rules() : declared, minecraft,
                                        client == server
                                                ? ModDescriptor.EnabledSide.BOTH
                                                : client
                                                        ? ModDescriptor.EnabledSide.CLIENT
                                                        : ModDescriptor.EnabledSide.SERVER));
                    }
                }
            }
            // Forge builds mods from @Mod only, so a template's leftover examplemod entry names no mod
            if (manifest.containsKey(ManifestKeys.CORE_PLUGIN)
                    || mods.valueStream().anyMatch(mod -> mod.modClass() != null)) {
                mods.removeIf((_, mod) -> mod.modClass() == null);
            }
            if (!mods.isEmpty()) {
                content.attach(Facets.FORGE_MOD, new ArrayList<>(mods.asMap().values()));
            }
        }

        @Override
        public int version() {
            return 3;
        }

        @Override
        public Set<IndexPart> parts() {
            return Set.of(IndexPart.ANNOTATIONS);
        }

    },
    BUILTIN_MODS("cleanroom:builtin_mods") {

        @Override
        public void read(Content content) throws IOException {
            byte[] table = content.scan().source().origin() == Source.Origin.GAME ? content.read(BUILTIN_TABLE) : null;
            if (table == null) {
                return;
            }
            List<ModInfo> mods = new ArrayList<>();
            for (JsonElement element : GSON.fromJson(new String(table, StandardCharsets.UTF_8), JsonArray.class)) {
                JsonObject mod = element.getAsJsonObject();
                String id = Objects.requireNonNull(string(mod, "id"));
                mods.add(new ModInfo(id, Objects.requireNonNullElse(string(mod, "name"), id), string(mod, "version"),
                        List.of(), null));
            }
            content.attach(Facets.BUILTIN_MODS, mods);
        }

    },
    LIBRARIES("cleanroom:libraries") {

        /**
         * A file without a version takes the source's own when the source is that library, else the version its
         * {@code pom.properties} gives, which shading keeps. {@link DeclaredMods} looks for the rest on the classpath.
         */
        @Override
        public void read(Content content) throws IOException {
            SourceScan scan = content.scan();
            List<Facets.LibraryFile> libraries = new ArrayList<>();
            List<String> problems = new ArrayList<>();
            for (String entry : scan.resources().under(ModDescriptor.LIBRARY_DIRECTORY)) {
                if (!entry.endsWith(".json")) {
                    continue;
                }
                Facets.LibraryFile file = ModDescriptors.parseLibrary(Objects.requireNonNull(content.read(entry)),
                        entry, scan.source(), problems);
                if (file == null) {
                    continue;
                }
                ModDescriptor library = file.library();
                if (library.version().isEmpty()) {
                    MavenArtifact artifact = scan.artifact();
                    String version = artifact != null && artifact.key().equals(library.id())
                            ? artifact.version()
                            : pomVersion(content, library.id());
                    if (version != null) {
                        file = new Facets.LibraryFile(library.withVersion(version), file.requiredBy());
                    }
                }
                libraries.add(file);
            }
            problems.forEach(problem -> CleanroomLog.bedrock().warn("Skipping a library file. {}", problem));
            if (!libraries.isEmpty()) {
                content.attach(Facets.LIBRARIES, libraries);
            }
        }

        @Override
        public int version() {
            return 1;
        }

    },
    OUTSIDE_USES("cleanroom:outside_uses") {

        @Override
        public void read(Content content) throws IOException {
            if (!content.has(ModDescriptor.MOD_FILE)) {
                return;
            }
            List<Facets.OutsideUse> out = HiddenApi.outside(content);
            if (!out.isEmpty()) {
                content.attach(Facets.OUTSIDE_USES, out);
            }
        }

        @Override
        public Set<IndexPart> parts() {
            return Set.of(IndexPart.MEMBERS);
        }

    },
    FERMIUMBOOTER_DEPENDENT("cleanroom:fermiumbooter_dependent", Facets.FERMIUMBOOTER_DEPENDENT, "fermiumbooter",
            "fermiumbooter/FermiumRegistryAPI", "fermiumbooter/FermiumTransformerAPI",
            "fermiumbooter/FermiumMixinPlugin", "Lfermiumbooter/annotations/MixinConfig;",
            "Lfermiumbooter/annotations/MixinConfig$ConfigToggle;",
            "Lfermiumbooter/annotations/MixinConfig$CompatHandling;"),
    MIXINBOOTER_DEPENDENT("cleanroom:mixinbooter_dependent", Facets.MIXINBOOTER_DEPENDENT, "mixinbooter",
            "zone/rong/mixinbooter/IEarlyMixinLoader", "zone/rong/mixinbooter/ILateMixinLoader",
            "zone/rong/mixinbooter/IMixinConfigHijacker", "zone/rong/mixinbooter/Context",
            "Lzone/rong/mixinbooter/MixinLoader;", "zone/rong/mixinbooter/util/ConditionalMixin",
            "zone/rong/mixinbooter/util/MixinConfiguration"),
    PRE_BEDROCK_MOD("cleanroom:pre_bedrock_mod") {

        @Override
        public void read(Content content) {
            if (!content.has(ModDescriptor.MOD_FILE)
                    && !content.has(ModDescriptor.STRATUM_FILE)
                    && content.scan().modTypes().contains(ManifestKeys.CRL_MOD_TYPE)) {
                content.attach(Facets.PRE_BEDROCK_MOD, true);
            }
        }

        // Participants are found by their annotation
        @Override
        public Set<IndexPart> parts() {
            return Set.of(IndexPart.ANNOTATIONS);
        }

    },
    MIXIN_CONTAINER("cleanroom:mixin_container") {

        @Override
        public void read(Content content) {
            ModDescriptor mod = content.facet(Facets.MOD);
            if (mod != null) {
                if (!mod.code().mixins().isEmpty()) {
                    content.attach(Facets.MIXIN_CONTAINER, new MixinContainer(mod.code().mixins(), null));
                }
                return;
            }
            Obj2ObjMap<String, String> manifest = content.scan().manifest();
            String configs = manifest.get("MixinConfigs");
            String connector = manifest.get("MixinConnector");
            if (configs != null
                    || connector != null
                    || ManifestKeys.MIXIN_TWEAKER.equals(manifest.get(ManifestKeys.TWEAK_CLASS))) {
                List<String> names = configs == null
                        ? List.of()
                        : Arrays.stream(configs.split(",")).map(String::strip).filter(name -> !name.isEmpty()).toList();
                content.attach(Facets.MIXIN_CONTAINER, new MixinContainer(names, connector));
            }
        }

    },
    ACCESS_TRANSFORMERS("cleanroom:access_transformers") {

        @Override
        public void read(Content content) throws IOException {
            ModDescriptor mod = content.facet(Facets.MOD);
            String list = content.scan().manifest().get("FMLAT");
            if (mod == null && list == null) {
                return;
            }
            Map<String, String> files = new HashMap<>();
            for (String name : mod == null ? List.of(list.split(" ")) : mod.code().accessTransformers()) {
                byte[] bytes = name.isBlank() ? null : content.read("META-INF/" + name);
                if (bytes != null) {
                    files.put("META-INF/" + name, new String(bytes, StandardCharsets.UTF_8));
                }
            }
            if (!files.isEmpty()) {
                content.attach(Facets.ACCESS_TRANSFORMERS, files);
            }
        }

    },
    ASSETS("cleanroom:assets") {

        @Override
        public void read(Content content) {
            Set<String> namespaces = namespaces(content, "assets");
            if (!namespaces.isEmpty()) {
                content.attach(Facets.ASSETS, namespaces);
            }
        }

    },
    STRATA_PACK("cleanroom:strata_pack") {

        @Override
        public void read(Content content) throws IOException {
            ModDescriptor mod = content.facet(Facets.MOD);
            if (mod != null) {
                content.attach(Facets.STRATA_PACK, true);
            }
        }

    },
    SCALA("cleanroom:scala") {

        private static void flag(Content content, FacetType<Boolean> type, boolean found) {
            if (found && content.facet(type) == null) {
                content.attach(type, true);
            }
        }

        @Override
        public void read(Content content) {
            for (String resource : content.scan().resources()) {
                if (resource.endsWith(".tasty")) {
                    flag(content, Facets.SCALA_MODERN, true);
                    return;
                }
            }
        }

        @Override
        public Set<String> classSubstrings() {
            return ScalaScanner.MENTIONS;
        }

        @Override
        void readBytes(byte[] bytes, int length, Content content) {
            // The scanner walks the whole class, so only run it while the class can still add a flag
            if (!(mayFlag(content, Facets.SCALA_MODERN, bytes, length, "IterableOnce", "ArraySeq")
                    || mayFlag(content, Facets.SCALA_LEGACY, bytes, length, "scala/reflect/ScalaSignature")
                    || mayFlag(content, Facets.SCALA_LINKED, bytes, length, "scala/", "akka/")
                    || mayFlag(content, Facets.SCALA_SHIM, bytes, length, SCALA_SHIMS)
                    || mayFlag(content, Facets.SCALA_CONFIG, bytes, length, "com/typesafe/config/"))) {
                return;
            }
            ScalaScanner scan = ScalaScanner.scan(bytes, length);
            flag(content, Facets.SCALA_MODERN, scan.modern());
            flag(content, Facets.SCALA_LEGACY, scan.legacy());
            flag(content, Facets.SCALA_LINKED, scan.linked());
            flag(content, Facets.SCALA_SHIM, scan.shim());
            flag(content, Facets.SCALA_CONFIG, scan.config());
        }

    };

    /**
     * What a class that {@link ScalaScanner} finds a shim in holds somewhere. A generic signature can split a nested
     * class from its outer one, so that shim goes by its simple name.
     */
    private static final String[] SCALA_SHIMS = {
            "scala/actors/threadpool/Arrays", "Modifiers", "akka/japi/Pair", "akka/japi/Predicate",
            "akka/japi/Function", "scala/util/Random", "scala/Int", "scala/Console",
            "scala/collection/concurrent/Debug", "scala/Array", "scala/NotImplementedError"
    };
    private static final String MOD_ANNOTATION = "Lnet/minecraftforge/fml/common/Mod;";
    private static final Pattern VERSION = Pattern.compile("@([\\[(][^\\])]*[\\])]|[^;,]*)");
    /**
     * {@code mcmod.info}'s dependency lists, each as the instruction Forge's dependency string gives it
     */
    private static final List<Map.Entry<String, String>> METADATA_RULES = List.of(Map.entry("requiredMods", "required"),
            Map.entry("dependencies", "after"), Map.entry("dependants", "before"));
    static final String BUILTIN_TABLE = "META-INF/cleanroom/builtin-mods.json";
    private static final Set<String> MOD_READERS = Set.of("cleanroom:mod", "cleanroom:forge_mod");
    private static final Gson GSON = new GsonBuilder().setStrictness(Strictness.LEGACY_STRICT).create();
    /**
     * Forge gives these tweakers and coremods a mod id, though their jars have no {@code mcmod.info} for it.
     */
    private static final Map<String, String> SPECIAL_IDS = Map.of("optifine.OptiFineForgeTweaker", "optifine",
            ManifestKeys.FILE_DIRECTOR_TWEAKER, "moddirector", "git.jbredwards.jsonpaintings.mod.asm.ASMHandler",
            "jsonpaintings");

    private final String id;
    private final @Nullable FacetType<Boolean> dependent;
    private final String library;
    private final Set<String> classStrings;

    BuiltinReader(String id) {
        this(id, null, "");
    }

    /**
     * @param dependent    attached to a source that depends on {@code library} or names one of its classes
     * @param library      the library's mod id
     * @param classStrings the library's API
     */
    BuiltinReader(String id, @Nullable FacetType<Boolean> dependent, String library, String... classStrings) {
        this.id = id;
        this.dependent = dependent;
        this.library = library;
        this.classStrings = Set.of(classStrings);
    }

    @Override
    public void read(Content content) throws IOException {
        List<ModInfo> forge = content.facet(Facets.FORGE_MOD);
        ModDescriptor own = content.facet(Facets.MOD);
        if (forge != null && forge.stream().anyMatch(mod -> mod.dependencies().contains(library))
                || own != null
                        && own.relations()
                                .dependencies()
                                .stream()
                                .anyMatch(dependency -> dependency.id().equals(library))) {
            mark(content);
        }
    }

    @Override
    public Set<String> classStrings() {
        return classStrings;
    }

    @Override
    public Set<String> after() {
        return dependent == null ? Set.of() : MOD_READERS;
    }

    /**
     * Cleanroom's own sources hold the built-in copies, which name their own API.
     */
    private void mark(Content content) {
        if (dependent != null
                && content.scan().source().origin() != Source.Origin.GAME
                && content.facet(dependent) == null) {
            content.attach(dependent, true);
        }
    }

    /**
     * A class one of the built-in readers' {@link #classStrings} or {@link #classSubstrings} selected.
     *
     * @param bytes  starts with the class, and is reused for the next one
     */
    void readBytes(byte[] bytes, int length, Content content) {
        mark(content);
    }

    private static boolean mayFlag(Content content, FacetType<Boolean> type, byte[] bytes, int length,
            String... markers) {
        if (content.facet(type) != null) {
            return false;
        }
        for (String marker : markers) {
            int size = marker.length();
            char first = marker.charAt(0);
            search:
            for (int i = 0; i <= length - size; i++) {
                if (bytes[i] != first) {
                    continue;
                }
                for (int j = 1; j < size; j++) {
                    if (bytes[i + j] != marker.charAt(j)) {
                        continue search;
                    }
                }
                return true;
            }
        }
        return false;
    }

    private static Tamper tamper(Content content, ModDescriptor mod) throws IOException {
        Path path = content.scan().source().path();
        if (!mod.checkForTamper() || Files.isDirectory(path)) {
            return Tamper.NONE;
        }
        byte[] bytes = content.read(ModDescriptor.DIGEST_FILE);
        if (bytes == null) {
            return Tamper.MODIFIED;
        }
        String expected = new String(bytes, StandardCharsets.UTF_8).strip();
        if (expected.indexOf(':') >= 0) {
            CleanroomLog.bedrock()
                    .warn("Can't check {} for tampering, because a newer build tool wrote its digest", path);
            return Tamper.NONE;
        }
        return expected.equalsIgnoreCase(ModDescriptors.digest(path)) ? Tamper.NONE : Tamper.MODIFIED;
    }

    private static @Nullable String pomVersion(Content content, String key) throws IOException {
        String[] parts = key.split(":");
        byte[] pom = content.read("META-INF/maven/" + parts[0] + "/" + parts[1] + "/pom.properties");
        if (pom == null) {
            return null;
        }
        Properties properties = new Properties();
        properties.load(new ByteArrayInputStream(pom));
        String version = properties.getProperty("version");
        return version == null || version.isBlank() ? null : version.strip();
    }

    /**
     * The mods of a {@code mcmod.info}, which is a list of them or an object holding one as {@code modList}. Reads what
     * Forge's lenient parser reads.
     *
     * @throws JsonParseException when it isn't JSON
     */
    static JsonArray modList(byte[] info) {
        JsonElement root = JsonParser.parseString(new String(info, StandardCharsets.UTF_8));
        if (root instanceof JsonObject object) {
            root = object.get("modList");
        }
        return root instanceof JsonArray list ? list : new JsonArray();
    }

    private static List<ModInfo> modInfo(byte[] info) {
        List<ModInfo> mods = new ArrayList<>();
        for (JsonElement element : modList(info)) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject mod = element.getAsJsonObject();
            String id = string(mod, "modid");
            if (id == null || id.isBlank()) {
                continue;
            }
            ObjOrderedSet<String> dependencies = ObjSet.linked();
            List<String> rules = new ArrayList<>();
            for (Map.Entry<String, String> key : METADATA_RULES) {
                if (mod.has(key.getKey()) && mod.get(key.getKey()).isJsonArray()) {
                    for (JsonElement dependency : mod.getAsJsonArray(key.getKey())) {
                        String reference = dependency.getAsString().strip();
                        int at = reference.indexOf('@');
                        String label = (at < 0 ? reference : reference.substring(0, at)).strip();
                        if (!label.isEmpty()) {
                            rules.add(key.getValue() + ":" + reference);
                            if (!key.getKey().equals("dependants")) {
                                dependencies.add(label);
                            }
                        }
                    }
                }
            }
            String name = string(mod, "name");
            boolean metadata = mod.get("useDependencyInformation") instanceof JsonPrimitive use
                    && use.isBoolean()
                    && use.getAsBoolean();
            mods.add(new ModInfo(id, name == null ? id : name, string(mod, "version"), dependencies.stream().toList(),
                    null, metadata ? String.join(";", rules) : null, null, ModDescriptor.EnabledSide.BOTH));
        }
        return mods;
    }

    private static @Nullable String string(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : null;
    }

    /**
     * The folders under {@code root} that hold a resource.
     */
    private static Set<String> namespaces(Content content, String root) {
        Set<String> out = new HashSet<>(content.scan().directories(root));
        out.remove("");
        return out;
    }

    @Override
    public String id() {
        return id;
    }

}
