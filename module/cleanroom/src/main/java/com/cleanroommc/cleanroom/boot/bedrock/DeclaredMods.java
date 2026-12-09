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

import com.cleanroommc.cleanroom.bedrock.LibraryLoader;
import com.cleanroommc.cleanroom.boot.bedrock.Facets.ModInfo;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.About;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Art;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Dependency;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.EnabledSide;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Kind;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Order;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Person;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Relation;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Relations;
import com.cleanroommc.cleanroom.boot.scala.ScalaRuntimes;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.vectra.api.collection.ints.IntIterator;
import com.cleanroommc.vectra.api.collection.objs.ObjCollection;
import com.cleanroommc.vectra.api.map.objs.Obj2IntMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;
import com.cleanroommc.vectra.api.multimap.objs.Obj2ObjMultimap;
import com.cleanroommc.vectra.api.set.ints.IntSortedSet;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.Strictness;
import org.apache.maven.artifact.versioning.DefaultArtifactVersion;
import org.apache.maven.artifact.versioning.InvalidVersionSpecificationException;
import org.apache.maven.artifact.versioning.VersionRange;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Every mod the sources declare, built at freeze from facets and the built-in table, before any mod class loads.
 * <p>
 * A Cleanroom mod and a stratum give their descriptor. A Forge mod gets one derived from {@code @Mod} and
 * {@code mcmod.info}, whose relations come from its dependency string. Built-in mods come from the table Cleanroom's jar
 * holds. FermiumBooter and MixinBooter are declared only when a source depends on them. A source that declares a
 * built-in mod's id is skipped, so a standalone copy never loads. {@code overridden-mods.json} names the other mods
 * and loading plugins Cleanroom ships, replaces or can't run. A source matching one is skipped with a warning, or is a
 * problem until the player removes it. A Forge source Forge leaves out of mod discovery declares nothing, see {@link #hides}.
 * <p>
 * Libraries are keyed by Maven key, separately from mod ids. A nested jar without a descriptor is a library. So is
 * anything a file under {@link ModDescriptor#LIBRARY_DIRECTORY} describes, which is how Cleanroom lists the libraries
 * it ships and a mod lists the ones it shades. The first file for a key wins. The mods of every source with such a file
 * request the library, unless the source is the library itself or the file sets {@code requiredBy}. A mod is also a
 * library under each Maven key it {@code provides} and the Maven artifact in its manifest, and takes priority over any
 * jar or file for that key.
 * <p>
 * The order is Forge's: the built-in mods first, then the rest by their {@code before} and {@code after} rules, with
 * {@code injectedDependencies.json} applied. Forge sorts the containers again at {@code LOADING}, and that order wins.
 */
public final class DeclaredMods implements Iterable<ModDescriptor> {

    static final String INJECTED_DEPENDENCIES_FILE = "injectedDependencies.json";
    private static final String OVERRIDDEN_TABLE = "/META-INF/cleanroom/overridden-mods.json";
    /**
     * Built-in mods declared only when a source needs them, by the facet that says so
     */
    private static final Map<String, FacetType<Boolean>> ON_DEMAND = Map.of("fermiumbooter",
            Facets.FERMIUMBOOTER_DEPENDENT, "mixinbooter", Facets.MIXINBOOTER_DEPENDENT);
    private static final String API_ANNOTATION = "Lnet/minecraftforge/fml/common/API;";
    private static final String MINECRAFT = "1.12.2";
    private static final String CLEANROOM = "cleanroom";
    private static final Gson GSON = new GsonBuilder().setStrictness(Strictness.LEGACY_STRICT).create();
    /**
     * The mods and loading plugins Cleanroom ships, replaces or can't run, by mod id or plugin class
     */
    private static final Obj2ObjMap<String, Overridden> OVERRIDDEN = overridden();

    private final List<ModDescriptor> mods;
    private final Obj2ObjMap<String, ModDescriptor> byId;
    private final Obj2ObjMap<String, SourceScan> sources;
    private final Obj2ObjMap<Source, List<ModDescriptor>> bySource;
    private final ObjSet<String> builtIn;
    private final ObjSet<Source> skipped;
    private final ObjSet<Source> hidden;
    private final Obj2ObjMap<String, String> injected;
    private final Obj2ObjMap<String, ModDescriptor> apis;
    private final Obj2ObjOrderedMap<String, ModDescriptor> libraries;
    private final Obj2ObjMap<String, List<String>> requesters;

    private DeclaredMods(List<ModDescriptor> mods, Obj2ObjMap<String, ModDescriptor> byId,
            Obj2ObjMap<String, SourceScan> sources, Obj2ObjMap<Source, List<ModDescriptor>> bySource,
            ObjSet<String> builtIn, ObjSet<Source> skipped, ObjSet<Source> hidden, Obj2ObjMap<String, String> injected,
            Obj2ObjMap<String, ModDescriptor> apis, Obj2ObjMap<String, ModDescriptor> libraries,
            Obj2ObjMap<String, List<String>> requesters) {
        this.mods = mods;
        this.byId = byId;
        this.sources = sources;
        this.bySource = bySource;
        this.builtIn = builtIn;
        this.skipped = skipped;
        this.hidden = hidden;
        this.injected = injected;
        this.apis = apis;
        this.libraries = Obj2ObjOrderedMap.copyOf(libraries);
        this.requesters = requesters;
    }

    /**
     * Whether Forge leaves a Forge source out of mod discovery, as {@code CoreModManager} and Mixin's FML agent do.
     * <ul>
     *     <li>A tweaker jar is left out, unless it sets {@code ForceLoadAsMod} and is a Mixin container. Mixin's tweaker
     *     makes its jar one, and other tweakers do so for jars that list {@code MixinConfigs}.</li>
     *     <li>A jar whose {@code ModType} lacks {@code FML} is left out.</li>
     *     <li>A coremod jar is left out, unless it sets {@code FMLCorePluginContainsFMLMod}.</li>
     *     <li>A jar nested in a {@code NonModDeps} jar is a library, and is left out.</li>
     * </ul>
     * A Cleanroom mod and a directory are never left out. Select already dropped the other side's jars.
     *
     * @param nonModLibrary whether the source's parent sets {@code NonModDeps}
     */
    public static boolean hides(SourceScan scan, boolean nonModLibrary) {
        if (scan.cleanroomMod() || Files.isDirectory(scan.source().path())) {
            return false;
        }
        if (nonModLibrary) {
            return true;
        }
        Obj2ObjMap<String, String> manifest = scan.manifest();
        String tweaker = manifest.get(ManifestKeys.TWEAK_CLASS);
        if (tweaker != null) {
            return !"true".equalsIgnoreCase(manifest.get(ManifestKeys.FORCE_LOAD_AS_MOD))
                    || !ManifestKeys.MIXIN_TWEAKER.equals(tweaker) && !manifest.containsKey(ManifestKeys.MIXIN_CONFIGS);
        }
        return !scan.modTypes().contains(ManifestKeys.FORGE_MOD_TYPE)
                || manifest.containsKey(ManifestKeys.CORE_PLUGIN)
                        && !manifest.containsKey(ManifestKeys.CORE_PLUGIN_HOLDS_MOD);
    }

    /**
     * Whether the id is a Maven key, which mod ids never are.
     */
    public static boolean isMavenKey(String id) {
        return id.indexOf(':') >= 0;
    }

    /**
     * A Cleanroom mod or stratum whose dependency, conflict or Minecraft rule fails joins {@code problems}. A Forge mod's
     * is logged, because Forge checks it again at {@code LOADING} and its strings often disagree with its jar.
     *
     * @param scans   in precedence order
     * @param gameDir where {@code config/} holds {@value #INJECTED_DEPENDENCIES_FILE}
     */
    static DeclaredMods of(List<SourceScan> scans, Path gameDir, boolean client, boolean development,
            List<String> problems) {
        return of(scans, gameDir, client, development, Obj2ObjMap.of(), problems);
    }

    /**
     * @param nested who asked for each nested jar, by its key. A mod that requires a library's key joins them
     */
    static DeclaredMods of(List<SourceScan> scans, Path gameDir, boolean client, boolean development,
            Obj2ObjMap<String, List<String>> nested, List<String> problems) {
        List<ModDescriptor> declared = new ArrayList<>();
        Obj2ObjMap<ModDescriptor, SourceScan> holders = Obj2ObjMap.identity();
        ObjSet<String> builtIn = ObjSet.create();
        Obj2ObjMap<String, ModDescriptor> onDemand = Obj2ObjMap.linked();
        SourceScan game = null;
        for (SourceScan scan : scans) {
            List<ModInfo> table = scan.facet(Facets.BUILTIN_MODS);
            if (table != null && game == null) {
                game = scan;
                for (ModInfo info : table) {
                    ModDescriptor mod = forge(info, scan, null, development);
                    builtIn.add(mod.id());
                    if (ON_DEMAND.containsKey(mod.id())
                            || mod.id().equals(ScalaRuntimes.MOD_ID) && !ScalaRuntimes.forced()) {
                        onDemand.put(mod.id(), mod);
                    } else {
                        declared.add(mod);
                        holders.put(mod, scan);
                    }
                }
            }
        }
        int builtInEnd = declared.size();
        ObjSet<Source> skipped = ObjSet.create();
        Obj2ObjMap<String, ModDescriptor> apis = Obj2ObjMap.linked();
        Obj2ObjMultimap<String, Source> dependents = Obj2ObjMultimap.set();
        ObjSet<Source> hidden = ObjSet.create();
        ObjSet<Source> nonModParents = ObjSet.create();
        Obj2ObjMap<String, ModDescriptor> libraries = Obj2ObjMap.linked();
        Obj2ObjMap<String, SourceScan> librarySources = Obj2ObjMap.create();
        Obj2ObjMap<String, ModDescriptor> described = Obj2ObjMap.linked();
        Obj2ObjMap<String, SourceScan> describers = Obj2ObjMap.create();
        Obj2ObjMultimap<String, String> shadedBy = Obj2ObjMultimap.list();
        for (SourceScan scan : scans) {
            if (Boolean.parseBoolean(scan.manifest().get(ManifestKeys.NON_MOD_DEPS))) {
                nonModParents.add(scan.source());
            }
        }
        for (SourceScan scan : scans) {
            List<ModInfo> infos = scan.facet(Facets.MOD) == null ? scan.facet(Facets.FORGE_MOD) : null;
            ModDescriptor own = scan.facet(Facets.MOD);
            List<String> ids = own != null
                    ? List.of(own.id())
                    : infos == null ? List.of() : infos.stream().map(ModInfo::id).toList();
            String plugin = scan.manifest().get(ManifestKeys.CORE_PLUGIN);
            List<Overridden> overrides = new ArrayList<>();
            if (scan.source().origin() != Source.Origin.GAME) {
                ids.stream().map(OVERRIDDEN::get).filter(Objects::nonNull).forEach(overrides::add);
                if (plugin != null && OVERRIDDEN.containsKey(plugin)) {
                    overrides.add(OVERRIDDEN.get(plugin));
                }
            }
            List<String> removed = overrides.stream()
                    .filter(Overridden::remove)
                    .map(mod -> Objects.requireNonNull(mod.name()))
                    .distinct()
                    .toList();
            if (!removed.isEmpty()) {
                problems.add("Remove " + scan.source() + ", because Cleanroom replaces " + String.join(" and ",
                                        removed));
                skipped.add(scan.source());
                continue;
            }
            if (scan.source().origin() != Source.Origin.GAME && ids.stream().anyMatch(builtIn::contains)) {
                CleanroomLog.bedrock()
                        .warn("Skipping the mods of {}, because Cleanroom ships {} itself", scan.source(), ids);
                skipped.add(scan.source());
                continue;
            }
            if (!overrides.isEmpty()) {
                CleanroomLog.bedrock()
                        .warn("Skipping {}, because Cleanroom ships, replaces or can't run its mod or plugin {}",
                                scan.source(), overrides.stream().map(Overridden::key).toList());
                skipped.add(scan.source());
                continue;
            }
            if (scan.source().origin() != Source.Origin.GAME) {
                ON_DEMAND.forEach((id, type) -> {
                    if (Boolean.TRUE.equals(scan.facet(type))) {
                        dependents.put(id, scan.source());
                    }
                });
            }
            // Jars rewritten for Scala 2.11 lose their facet, so the runtime they were given counts for them
            if (scan.facet(Facets.SCALA_MODERN) != null
                    || scan.facet(Facets.SCALA_LEGACY) != null
                    || scan.has("scala211/Predef.class")) {
                dependents.put(ScalaRuntimes.MOD_ID, scan.source());
            }
            MavenArtifact artifact = scan.artifact();
            List<Facets.LibraryFile> files = scan.facet(Facets.LIBRARIES);
            for (Facets.LibraryFile file : files == null ? List.<Facets.LibraryFile>of() : files) {
                ModDescriptor library = file.library();
                if (described.putIfAbsent(library.id(), library) == null) {
                    describers.put(library.id(), scan);
                }
                // A library describing itself has no requester of its own, Cleanroom's jar requests what it ships
                List<String> owners = !file.requiredBy().isEmpty()
                        ? file.requiredBy()
                        : artifact != null && artifact.key().equals(library.id())
                                ? List.of()
                                : scan == game ? List.of(CLEANROOM) : ids;
                for (String owner : owners) {
                    if (!shadedBy.containsEntry(library.id(), owner)) {
                        shadedBy.put(library.id(), owner);
                    }
                }
            }
            if (own == null
                    && scan.mods().isEmpty()
                    && scan.source().origin() == Source.Origin.NESTED
                    && artifact != null) {
                if (libraries.putIfAbsent(artifact.key(), library(artifact)) == null) {
                    librarySources.put(artifact.key(), scan);
                }
            }
            Source parent = scan.source().parent();
            if (own == null && hides(scan, parent != null && nonModParents.contains(parent))) {
                hidden.add(scan.source());
                continue;
            }
            api(scan, apis, holders);
            if (own != null) {
                ModDescriptor mod = own.withTamper(scan.tamper(development));
                declared.add(mod);
                holders.put(mod, scan);
            } else if (infos != null) {
                for (ModInfo info : infos) {
                    if (info.side() != EnabledSide.BOTH
                            && info.side() != (client ? EnabledSide.CLIENT : EnabledSide.SERVER)) {
                        CleanroomLog.bedrock()
                                .info("Skipping mod {}, because it is {} side only", info.id(), info.side());
                        continue;
                    }
                    ModDescriptor mod = forge(info, scan, scan.facet(Facets.FORGE_METADATA), development);
                    declared.add(mod);
                    holders.put(mod, scan);
                }
            }
        }
        Obj2ObjMap<String, ModDescriptor> provided = Obj2ObjMap.linked();
        for (ModDescriptor mod : declared) {
            mod.relations()
                    .provides()
                    .stream()
                    .filter(DeclaredMods::isMavenKey)
                    .forEach(key -> provided.putIfAbsent(key, mod));
        }
        for (ModDescriptor mod : declared) {
            SourceScan scan = holders.get(mod);
            MavenArtifact artifact = scan.source().origin() == Source.Origin.GAME ? null : scan.artifact();
            if (artifact != null) {
                provided.putIfAbsent(artifact.key(), mod);
            }
        }
        // A jar of the library gives the version, else the file, else the classpath
        List<Path> classpath = classpath(scans);
        described.forEach((key, library) -> {
            if (provided.containsKey(key)) {
                return;
            }
            ModDescriptor jar = libraries.get(key);
            String version = jar != null
                    ? jar.version()
                    : !library.version().isEmpty() ? library.version() : classpathVersion(key, classpath);
            if (version == null) {
                CleanroomLog.bedrock()
                        .warn("Library {} of {} gives no version, and none is found", key,
                                describers.get(key).source());
                version = "";
            }
            libraries.put(key, library.withVersion(version));
            librarySources.putIfAbsent(key, describers.get(key));
        });
        provided.forEach((key, mod) -> {
            libraries.put(key, mod);
            librarySources.put(key, holders.get(mod));
        });
        for (ModDescriptor mod : declared) {
            if (mod.relations()
                    .dependencies()
                    .stream()
                    .anyMatch(dependency -> dependency.relation() == Relation.REQUIRES
                            && (dependency.id().equals(ScalaRuntimes.MOD_ID)
                                    || dependency.id().equals(ScalaRuntimes.SCALAR_ID)))) {
                dependents.put(ScalaRuntimes.MOD_ID, holders.get(mod).source());
            }
        }
        List<ModDescriptor> wanted = new ArrayList<>();
        for (ModDescriptor mod : onDemand.valueStream().toList()) {
            ObjCollection<Source> needs = dependents.get(mod.id());
            if (!needs.isEmpty()) {
                CleanroomLog.bedrock().info("Loading {} for {}", mod.id(), needs);
                if (game != null) {
                    holders.put(mod, game);
                }
                wanted.add(mod);
            }
        }
        declared.addAll(builtInEnd, wanted);
        Obj2ObjMap<String, ModDescriptor> byId = Obj2ObjMap.linked();
        declared.forEach(mod -> byId.putIfAbsent(mod.id(), mod));
        declared.forEach(mod -> mod.relations()
                .provides()
                .stream()
                .filter(id -> !isMavenKey(id))
                .forEach(id -> byId.putIfAbsent(id, mod)));
        byId.keyStream().forEach(apis::remove);

        // @API ids check and sort like mods, then leave the list, as Forge's API containers do
        Obj2ObjMap<String, ModDescriptor> known = Obj2ObjMap.linked(byId.size() + apis.size());
        known.putAll(byId);
        known.putAll(apis);
        apis.valueStream().forEach(declared::add);
        known.keyStream().forEach(libraries::remove);
        Obj2ObjMap<String, ModDescriptor> checked = Obj2ObjMap.create(known.size() + libraries.size());
        checked.putAll(known);
        checked.putAll(libraries);
        Obj2ObjMap<String, List<String>> requesters = Obj2ObjMap.create();
        libraries.keyStream().forEach(key -> {
            List<String> by = new ArrayList<>(nested.getOrDefault(key, List.of()));
            shadedBy.get(key).stream().filter(id -> !by.contains(id)).forEach(by::add);
            requesters.put(key, by);
        });
        for (ModDescriptor mod : declared) {
            for (Dependency dependency : mod.relations().dependencies()) {
                List<String> by = requesters.get(dependency.id());
                if (dependency.relation() != Relation.CONFLICTS && by != null && !by.contains(mod.id())) {
                    by.add(mod.id());
                }
            }
        }
        requesters.keyStream().toList().forEach(key -> requesters.put(key, List.copyOf(requesters.get(key))));
        for (ModDescriptor mod : declared) {
            check(mod, holders.get(mod), checked, client, problems);
        }
        Obj2ObjMap<String, String> injected = injected(gameDir);
        List<ModDescriptor> ordered = order(declared, builtIn, known, injected, client);
        ordered.removeAll(apis.valueStream().toList());
        Obj2ObjMap<String, SourceScan> sources = Obj2ObjMap.create(librarySources.size() + ordered.size());
        sources.putAll(librarySources);
        Obj2ObjMap<Source, List<ModDescriptor>> bySource = Obj2ObjMap.create();
        for (ModDescriptor mod : ordered) {
            SourceScan scan = holders.get(mod);
            if (scan != null) {
                sources.putIfAbsent(mod.id(), scan);
            }
            if (!builtIn.contains(mod.id())) {
                bySource.computeIfAbsent(scan.source(), _ -> new ArrayList<>()).add(mod);
            }
        }
        bySource.keyStream().toList().forEach(source -> bySource.put(source, List.copyOf(bySource.get(source))));
        return new DeclaredMods(Collections.unmodifiableList(ordered), byId, sources, bySource, builtIn, skipped,
                hidden, injected, apis, libraries, requesters);
    }

    /**
     * A Forge or built-in mod as a descriptor. Its relations come from its dependency string, parsed as Forge's
     * {@code DependencyParser} does, and the parts Forge would refuse are logged and left out.
     *
     * @param metadata the source's {@code mcmod.info}, for what the mod list shows
     */
    static ModDescriptor forge(ModInfo info, SourceScan scan, byte @Nullable [] metadata, boolean development) {
        List<Dependency> dependencies = new ArrayList<>();
        rules(info.id(), info.rules() == null ? "" : info.rules(), scan, dependencies);
        return ModDescriptor.bare(Kind.MOD, info.id(), info.version() == null ? "" : info.version(), info.name(),
                info.side(), about(info.id(), metadata), new Relations(dependencies, List.of(), List.of(),
                        info.id().equals(ScalaRuntimes.MOD_ID) ? List.of(ScalaRuntimes.SCALAR_ID) : List.of()))
                .withTamper(scan.tamper(development));
    }

    /**
     * @param where named in the warnings for a malformed rule, null to leave them unlogged
     */
    static void rules(String id, String rules, @Nullable Object where, List<Dependency> dependencies) {
        for (String rule : rules.split(";")) {
            rule = rule.strip();
            if (rule.isEmpty()) {
                continue;
            }
            String[] parts = rule.split(":");
            if (parts.length != 2 || parts[0].isBlank() || parts[1].isBlank()) {
                if (where != null) {
                    CleanroomLog.bedrock().warn("Mod '{}' of {} has the malformed dependency '{}'", id, where, rule);
                }
                continue;
            }
            boolean required = false;
            EnabledSide side = EnabledSide.BOTH;
            Order order = Order.NONE;
            boolean valid = true;
            for (String instruction : parts[0].split("-")) {
                switch (instruction.strip()) {
                    case "required" -> required = true;
                    case "client" -> side = EnabledSide.CLIENT;
                    case "server" -> side = EnabledSide.SERVER;
                    case "before" -> order = Order.BEFORE;
                    case "after" -> order = Order.AFTER;
                    case "" -> { }
                    default -> valid = false;
                }
            }
            String target = parts[1].strip();
            if (!valid || !required && order == Order.NONE) {
                if (where != null) {
                    CleanroomLog.bedrock().warn("Mod '{}' of {} has the malformed dependency '{}'", id, where, rule);
                }
                continue;
            }
            // ModSorter reports wildcard ordering, as it sees every container's rules
            if (target.startsWith("*")) {
                continue;
            }
            int at = target.indexOf('@');
            String label = (at < 0 ? target : target.substring(0, at)).strip();
            String range = at < 0 ? "*" : target.substring(at + 1).strip();
            if (!range.equals("*") && range(range) == null) {
                if (where != null) {
                    CleanroomLog.bedrock()
                            .warn("Mod '{}' of {} has the dependency '{}' with an unreadable range", id, where, rule);
                }
                range = "*";
            }
            dependencies.add(new Dependency(required ? Relation.REQUIRES : Relation.OPTIONAL, label, range, null, null,
                    side, order));
        }
    }

    /**
     * The version of the first jar laid out as Maven's repository keeps it, as launchers store libraries, or as
     * Gradle's cache does, with a hash folder below the version.
     */
    static @Nullable String classpathVersion(String key, List<Path> classpath) {
        String[] parts = key.split(":");
        String group = parts[0];
        String name = parts[1];
        for (Path jar : classpath) {
            String file = jar.getFileName() == null ? "" : jar.getFileName().toString();
            Path folder = jar.getParent();
            for (int depth = 0; depth < 2 && folder != null; depth++,folder = folder.getParent()) {
                Path named = folder.getParent();
                Path grouped = named == null ? null : named.getParent();
                String version = String.valueOf(folder.getFileName());
                if (grouped != null
                        && name.equals(String.valueOf(named.getFileName()))
                        && (file.equals(name + "-" + version + ".jar") || file.startsWith(name + "-" + version + "-"))
                        && (group.equals(String.valueOf(grouped.getFileName()))
                                || grouped.endsWith(group.replace('.', '/')))) {
                    return version;
                }
            }
        }
        return null;
    }

    /**
     * A nested jar without a descriptor of its own, by its Maven key. A key holds {@code :}, so no mod id matches it.
     */
    private static ModDescriptor library(MavenArtifact artifact) {
        return ModDescriptor.bare(Kind.LIBRARY, artifact.key(), artifact.version(), artifact.name(), EnabledSide.BOTH,
                about(artifact.key(), null), new Relations(List.of(), List.of(), List.of(), List.of()));
    }

    /**
     * The boot libraries and the game classpath, as the library loader holds them, and the game sources the scan was
     * given.
     */
    private static List<Path> classpath(List<SourceScan> scans) {
        List<Path> out = new ArrayList<>();
        if (DeclaredMods.class.getClassLoader() instanceof LibraryLoader loader) {
            out.addAll(loader.classpath());
        }
        scans.stream()
                .filter(scan -> scan.source().origin() == Source.Origin.GAME)
                .forEach(scan -> out.add(scan.source().path()));
        return out;
    }

    private static Obj2ObjMap<String, Overridden> overridden() {
        Obj2ObjMap<String, Overridden> out = Obj2ObjMap.create();
        try (Reader reader = new InputStreamReader(Objects.requireNonNull(
                        DeclaredMods.class.getResourceAsStream(OVERRIDDEN_TABLE)),
                StandardCharsets.UTF_8)) {
            for (JsonElement element : GSON.fromJson(reader, JsonArray.class)) {
                JsonObject entry = element.getAsJsonObject();
                String key = (entry.has("id") ? entry.get("id") : entry.get("plugin")).getAsString();
                String name = entry.has("name") ? entry.get("name").getAsString() : null;
                out.put(key, new Overridden(key, name, entry.get("action").getAsString().equals("remove")));
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read " + OVERRIDDEN_TABLE, e);
        }
        return out;
    }

    /**
     * {@code injectedDependencies.json}'s {@code before} and {@code after} targets, by mod id, each as a dependency
     * string.
     */
    private static Obj2ObjMap<String, String> injected(Path gameDir) {
        Path file = gameDir.resolve("config").resolve(INJECTED_DEPENDENCIES_FILE);
        if (!Files.isRegularFile(file)) {
            return Obj2ObjMap.of();
        }
        Obj2ObjMap<String, List<String>> rules = Obj2ObjMap.create();
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            for (JsonElement element : GSON.fromJson(reader, JsonArray.class)) {
                JsonObject entry = element.getAsJsonObject();
                List<String> mod = rules.computeIfAbsent(entry.get("modId").getAsString(), _ -> new ArrayList<>());
                for (JsonElement dependency : entry.getAsJsonArray("deps")) {
                    JsonObject rule = dependency.getAsJsonObject();
                    String type = rule.get("type").getAsString();
                    if (!type.equals("before") && !type.equals("after")) {
                        throw new JsonParseException("Invalid dependency type " + type);
                    }
                    mod.add(type + ":" + rule.get("target").getAsString());
                }
            }
        } catch (IOException | RuntimeException e) {
            CleanroomLog.bedrock().warn("Skipping {}, because it can't be read", file, e);
            return Obj2ObjMap.of();
        }
        Obj2ObjMap<String, String> out = Obj2ObjMap.create();
        rules.forEach((id, list) -> out.put(id, String.join(";", list)));
        return out;
    }

    /**
     * One descriptor per {@code @API} id, from the first package that provides it. It loads after its owner.
     */
    private static void api(SourceScan scan, Obj2ObjMap<String, ModDescriptor> out,
            Obj2ObjMap<ModDescriptor, SourceScan> holders) {
        CodeIndex code = scan.code();
        for (String className : code.annotated(API_ANNOTATION)) {
            ClassInfo type = code.info(className);
            if (type == null) {
                continue;
            }
            for (ClassInfo.Annotation annotation : type.annotations()) {
                if (annotation.descriptor().equals(API_ANNOTATION)
                        && annotation.values().get("provides") instanceof String id
                        && !out.containsKey(id)) {
                    String owner = annotation.values().get("owner") instanceof String given ? given : id;
                    String version = annotation.values().get("apiVersion") instanceof String given ? given : "";
                    List<Dependency> dependencies = new ArrayList<>();
                    if (!owner.split("@")[0].strip().equals(id)) {
                        rules(id, "after:" + owner, scan, dependencies);
                    }
                    ModDescriptor api = ModDescriptor.bare(Kind.API, id, version, "API: " + id, EnabledSide.BOTH, about(
                                    id, null),
                            new Relations(dependencies, List.of(), List.of(), List.of()));
                    out.put(id, api);
                    holders.put(api, scan);
                }
            }
        }
    }

    private static About about(String id, byte @Nullable [] metadata) {
        JsonObject mod = null;
        try {
            for (JsonElement element : metadata == null ? new JsonArray() : BuiltinReader.modList(metadata)) {
                if (element.isJsonObject() && id.equals(string(element.getAsJsonObject(), "modid"))) {
                    mod = element.getAsJsonObject();
                }
            }
        } catch (JsonParseException | IllegalStateException | UnsupportedOperationException e) {
            // The reader already warned about it
        }
        if (mod == null) {
            return new About(null, null, null, List.of(), List.of(), null, Map.of(), new Art(null, null, null, null,
                            List.of()),
                    null);
        }
        List<Person> authors = new ArrayList<>();
        for (String key : List.of("authorList", "authors")) {
            if (mod.get(key) instanceof JsonArray names) {
                names.forEach(name -> {
                    if (name.isJsonPrimitive()) {
                        authors.add(new Person(name.getAsString(), null, null));
                    }
                });
            }
        }
        Obj2ObjOrderedMap<String, String> links = Obj2ObjMap.linked();
        if (string(mod, "url") != null) {
            links.put("homepage", string(mod, "url"));
        }
        List<String> screenshots = new ArrayList<>();
        if (mod.get("screenshots") instanceof JsonArray shots) {
            shots.forEach(shot -> {
                if (shot.isJsonPrimitive()) {
                    screenshots.add(shot.getAsString());
                }
            });
        }
        return new About(null, string(mod, "description"), null, authors, List.of(), string(mod, "credits"),
                links.asMap(), new Art(string(mod, "logoFile"), null, null, null, screenshots), string(mod,
                        "updateJSON"));
    }

    private static @Nullable String string(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value != null && value.isJsonPrimitive() && !value.getAsString().isEmpty() ? value.getAsString() : null;
    }

    private static void check(ModDescriptor mod, SourceScan scan, Obj2ObjMap<String, ModDescriptor> byId,
            boolean client, List<String> problems) {
        boolean cleanroom = scan.facet(Facets.MOD) != null;
        List<String> found = new ArrayList<>();
        for (Dependency dependency : mod.relations().dependencies()) {
            if (!applies(dependency, client)) {
                continue;
            }
            ModDescriptor present = byId.get(dependency.id());
            boolean loaded = present != null;
            boolean inRange = loaded && contains(dependency.range(), present.version());
            String wanted = dependency.id() + (dependency.range().equals("*") ? "" : " " + dependency.range());
            String why = (dependency.reason() == null ? "" : ". " + dependency.reason())
                    + (dependency.link() == null ? "" : " See " + dependency.link());
            switch (dependency.relation()) {
                case REQUIRES -> {
                    if (!loaded) {
                        found.add(name(mod) + " needs " + wanted + ", which is missing" + why);
                    } else if (!inRange) {
                        found.add(name(mod) + " needs " + wanted + ", and " + present.version() + " is installed"
                                        + why);
                    }
                }
                case OPTIONAL -> {
                    if (loaded && !inRange) {
                        found.add(name(mod) + " works with " + wanted + " only, and " + present.version()
                                        + " is installed" + why);
                    }
                }
                case CONFLICTS -> {
                    // A mod may refuse to run beside the one it provides
                    if (inRange && present != mod) {
                        found.add(name(mod) + " conflicts with " + dependency.id() + " " + present.version()
                                        + (dependency.range().equals("*") ? "" : ", versions " + dependency.range())
                                        + why);
                    }
                }
                default -> { }
            }
        }
        String minecraft = minecraft(mod, scan);
        if (minecraft != null && !contains(minecraft, MINECRAFT)) {
            found.add(name(mod) + " runs on Minecraft " + minecraft + " only");
        }
        int running = Runtime.version().feature();
        if (mod.java() > running) {
            found.add(name(mod) + " needs Java " + mod.java() + " or newer, and Minecraft runs on Java " + running
                            + ". Update Java in the launcher");
        }
        if (cleanroom) {
            found.forEach(problem -> problems.add(problem + ". Source: " + scan.source()));
        } else {
            found.forEach(problem -> CleanroomLog.bedrock().warn("{}. Forge checks it again once mods load", problem));
        }
    }

    private static String name(ModDescriptor mod) {
        return mod.name() + " (" + mod.id() + ")";
    }

    /**
     * Forge's own aliases for {@code [1.12]} and {@code [1.12.1]} are applied, so an older 1.12 mod runs.
     */
    private static @Nullable String minecraft(ModDescriptor mod, SourceScan scan) {
        List<ModInfo> infos = scan.facet(Facets.FORGE_MOD);
        if (infos == null) {
            return null;
        }
        for (ModInfo info : infos) {
            if (info.id().equals(mod.id()) && info.minecraft() != null) {
                return switch (info.minecraft()) {
                    case "[1.12]", "[1.12.1]", "[1.12,1.12.1]" -> "[1.12,1.12.2]";
                    default -> range(info.minecraft()) == null ? null : info.minecraft();
                };
            }
        }
        return null;
    }

    private static boolean applies(Dependency dependency, boolean client) {
        return dependency.side() == EnabledSide.BOTH
                || dependency.side() == (client ? EnabledSide.CLIENT : EnabledSide.SERVER);
    }

    /**
     * A bare version is Maven's recommended version, which every version satisfies, as Forge reads it.
     */
    private static boolean contains(String range, String version) {
        if (range.equals("*")) {
            return true;
        }
        VersionRange parsed = range(range);
        return parsed == null || parsed.containsVersion(new DefaultArtifactVersion(version));
    }

    private static @Nullable VersionRange range(String range) {
        try {
            return VersionRange.createFromVersionSpec(range);
        } catch (InvalidVersionSpecificationException e) {
            return null;
        }
    }

    /**
     * {@code ModSorter}'s graph over descriptors. A built-in mod sorts before every other, and a rule against a mod that
     * isn't loaded is ignored. A cycle is left for Forge to report, and the declared order stays.
     */
    private static List<ModDescriptor> order(List<ModDescriptor> declared, ObjSet<String> builtIn,
            Obj2ObjMap<String, ModDescriptor> byId, Obj2ObjMap<String, String> injected, boolean client) {
        Graph graph = new Graph(declared.size() + 3);
        int beforeAll = graph.add(null);
        int before = graph.add(null);
        int after = graph.add(null);
        graph.edge(before, after);
        graph.edge(beforeAll, before);
        Obj2IntMap<ModDescriptor> nodes = Obj2IntMap.identity(declared.size());
        for (ModDescriptor mod : declared) {
            nodes.put(mod, graph.add(mod));
        }
        for (ModDescriptor mod : declared) {
            int node = nodes.get(mod);
            if (builtIn.contains(mod.id())) {
                graph.edge(beforeAll, node);
                graph.edge(node, before);
                continue;
            }
            List<String> loadsAfter = new ArrayList<>();
            List<String> loadsBefore = new ArrayList<>();
            for (Dependency dependency : mod.relations().dependencies()) {
                if (applies(dependency, client) && dependency.order() != Order.NONE) {
                    (dependency.order() == Order.AFTER ? loadsAfter : loadsBefore).add(dependency.id());
                }
            }
            loadsAfter.addAll(mod.relations().after());
            loadsBefore.addAll(mod.relations().before());
            String extra = injected.get(mod.id());
            if (extra != null) {
                List<Dependency> rules = new ArrayList<>();
                rules(mod.id(), extra, INJECTED_DEPENDENCIES_FILE, rules);
                rules.forEach(rule -> (rule.order() == Order.AFTER ? loadsAfter : loadsBefore).add(rule.id()));
            }
            graph.edge(before, node);
            graph.edge(node, after);
            for (String id : loadsAfter) {
                ModDescriptor other = byId.get(id);
                int target = other == null ? -1 : nodes.getOrDefault(other, -1);
                if (target >= 0) {
                    graph.edge(target, node);
                }
            }
            for (String id : loadsBefore) {
                ModDescriptor other = byId.get(id);
                int target = other == null ? -1 : nodes.getOrDefault(other, -1);
                if (target >= 0) {
                    graph.edge(node, target);
                }
            }
        }
        List<ModDescriptor> sorted = graph.sort();
        if (sorted == null) {
            CleanroomLog.bedrock().warn("The mods order each other in a cycle, which Forge reports once mods load");
            return declared;
        }
        return sorted;
    }

    /**
     * In load order, each mod once.
     */
    public List<ModDescriptor> all() {
        return mods;
    }

    @Override
    public Iterator<ModDescriptor> iterator() {
        return mods.iterator();
    }

    /**
     * @param id a mod id, or an id a Cleanroom mod {@code provides}
     * @return null when no source declares the id
     */
    public @Nullable ModDescriptor get(String id) {
        return byId.get(id);
    }

    /**
     * Whether a source declares the mod, or a mod {@code provides} the id.
     */
    public boolean isLoaded(String id) {
        return byId.containsKey(id);
    }

    /**
     * A library by its Maven key, a nested jar without a descriptor of its own or one a library file declares. A mod
     * that is the library answers with its own descriptor, whose id is the mod's.
     */
    public @Nullable ModDescriptor library(String key) {
        return libraries.get(key);
    }

    /**
     * The mod ids and library keys that nest the library or require it, in scan order.
     */
    public List<String> requesters(String key) {
        return requesters.getOrDefault(key, List.of());
    }

    /**
     * Every library by its Maven key, the nested ones in precedence order, then the ones only a library file declares,
     * then the mods that are libraries too.
     */
    public Obj2ObjMap<String, ModDescriptor> libraries() {
        return libraries;
    }

    /**
     * The source that declares the mod. A built-in mod answers with the source of Cleanroom's own jar.
     */
    public @Nullable SourceScan source(String id) {
        ModDescriptor mod = get(id);
        return mod == null ? null : sources.get(mod.id());
    }

    /**
     * The source that holds the library, or the mod that is the library.
     */
    public @Nullable SourceScan librarySource(String key) {
        return libraries.containsKey(key) ? sources.get(key) : null;
    }

    /**
     * The mods the source declares, in load order. Empty for Cleanroom's own jar, a skipped source and a hidden one.
     */
    public List<ModDescriptor> of(Source source) {
        return bySource.getOrDefault(source, List.of());
    }

    /**
     * An {@code @API} id no mod declares. It is checked and sorted like a mod, and never loads.
     */
    public @Nullable ModDescriptor api(String id) {
        return apis.get(id);
    }

    public boolean builtIn(String id) {
        return builtIn.contains(id);
    }

    /**
     * Whether the source declares a mod Cleanroom ships itself, or holds a plugin it skips, so its mods and plugin are
     * left out.
     */
    public boolean skipped(Source source) {
        return skipped.contains(source);
    }

    /**
     * Whether Forge leaves the source out of mod discovery, see {@link #hides}.
     */
    public boolean hidden(Source source) {
        return hidden.contains(source);
    }

    /**
     * The {@code before} and {@code after} rules {@value #INJECTED_DEPENDENCIES_FILE} adds to a Forge mod, as a
     * dependency string, empty when it adds none.
     */
    public String injected(String id) {
        return injected.getOrDefault(id, "");
    }

    /**
     * An entry of {@code overridden-mods.json}.
     *
     * @param key    the mod id or the {@code FMLCorePlugin} class the entry matches
     * @param name   the mod's name in the problem a removed copy raises, which every such entry gives
     * @param remove whether a matching source is a problem until the player removes it, instead of skipped
     */
    private record Overridden(String key, @Nullable String name, boolean remove) { }

    /**
     * {@code TopologicalSort} as Forge runs it. It keeps each node's edges in insertion order and explores the reversed
     * graph depth first.
     */
    private static final class Graph {

        private final List<@Nullable ModDescriptor> nodes;
        private final List<IntSortedSet> edges;

        Graph(int size) {
            nodes = new ArrayList<>(size);
            edges = new ArrayList<>(size);
        }

        int add(@Nullable ModDescriptor mod) {
            nodes.add(mod);
            edges.add(IntSortedSet.create());
            return nodes.size() - 1;
        }

        void edge(int from, int to) {
            edges.get(from).add(to);
        }

        /**
         * @return null on a cycle
         */
        @Nullable
        List<ModDescriptor> sort() {
            List<IntSortedSet> reversed = new ArrayList<>(nodes.size());
            nodes.forEach(_ -> reversed.add(IntSortedSet.create()));
            for (int from = 0; from < nodes.size(); from++) {
                for (IntIterator it = edges.get(from).iterator(); it.hasNext();) {
                    reversed.get(it.nextInt()).add(from);
                }
            }
            List<ModDescriptor> out = new ArrayList<>(nodes.size());
            byte[] state = new byte[nodes.size()];
            for (int node = 0; node < nodes.size(); node++) {
                if (!explore(node, reversed, state, out)) {
                    return null;
                }
            }
            return out;
        }

        private boolean explore(int node, List<IntSortedSet> reversed, byte[] state, List<ModDescriptor> out) {
            if (state[node] == 2) {
                return true;
            }
            if (state[node] == 1) {
                return false;
            }
            state[node] = 1;
            for (IntIterator it = reversed.get(node).iterator(); it.hasNext();) {
                if (!explore(it.nextInt(), reversed, state, out)) {
                    return false;
                }
            }
            state[node] = 2;
            ModDescriptor mod = nodes.get(node);
            if (mod != null) {
                out.add(mod);
            }
            return true;
        }

    }

}
