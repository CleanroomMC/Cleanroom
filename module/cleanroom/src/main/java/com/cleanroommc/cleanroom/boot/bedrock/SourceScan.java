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
import com.cleanroommc.cleanroom.marshal.MarshalException;
import com.cleanroommc.cleanroom.util.BytesReader;
import com.cleanroommc.cleanroom.util.BytesWriter;
import com.cleanroommc.cleanroom.util.Named;
import com.cleanroommc.cleanroom.util.Walk;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjSortedMap;
import com.cleanroommc.vectra.api.set.objs.ObjSet;
import com.cleanroommc.vectra.api.set.objs.ObjSortedSet;
import zone.rong.imaginebreaker.Index;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.jar.Manifest;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * What one source holds, read from bytes without loading anything from it. It never changes.
 */
public final class SourceScan {

    static final String MAVEN_ARTIFACT = "Maven-Artifact";

    private static final String MANIFEST = "META-INF/MANIFEST.MF";
    private static final String MODULE_INFO = "module-info.class";
    private static final String VERSIONS = "META-INF/versions/";

    static {
        // A pack's nested jars hold coordinates, and can be read before anything else registers their marshal
        Index.get().ensureInitialized(MavenArtifact.class);
    }

    private static final Marshal<List<Nested>> NESTED = Marshal.of(new Marshal.Type<>() { });

    private final Source source;
    private final @Nullable Key key;
    private final NamePool resources;
    private final NamePool classes;
    private final Obj2ObjMap<String, String> manifest;
    private final Map<String, Facet> facets;
    private final CodeIndex code;
    private final @Nullable List<Nested> nested;
    private final boolean toolRan;
    private final boolean patched;

    /**
     * @param key     what the source is persisted under, null for directories, which always rescan
     * @param facets  what the {@link SourceDigestService}s attached, by facet id, empty until the collect stage
     * @param code    {@link CodeIndex#EMPTY} until the collect stage
     * @param nested  the jars it nests, null until the expand stage opens it
     * @param toolRan whether this launch's scan already ran the Bansoukou this source holds. Never persisted
     * @param patched whether Bansoukou swapped the source for this patched copy during this launch's scan. Never
     *                persisted
     */
    SourceScan(Source source, @Nullable Key key, NamePool resources, NamePool classes,
            Obj2ObjMap<String, String> manifest, Map<String, Facet> facets, CodeIndex code,
            @Nullable List<Nested> nested, boolean toolRan, boolean patched) {
        this.source = source;
        this.key = key;
        this.resources = resources;
        this.classes = classes;
        this.manifest = manifest;
        this.facets = facets;
        this.code = code;
        this.nested = nested;
        this.toolRan = toolRan;
        this.patched = patched;
    }

    /**
     * Scans a source outside the index, such as a pack Strata opens on a reload. Nothing is persisted.
     */
    public static SourceScan of(Source source) throws IOException {
        return read(source, null);
    }

    static SourceScan read(Source source, @Nullable Key key) throws IOException {
        ObjSortedSet<String> entries = ObjSet.tree();
        Obj2ObjMap<String, String> manifest = Obj2ObjMap.of();
        boolean jar = false;
        for (Path path : source.paths()) {
            if (Files.isDirectory(path)) {
                try (Stream<Path> walk = Walk.walk(path)) {
                    walk.filter(Files::isRegularFile)
                            .forEach(file -> entries.add(path.relativize(file)
                                            .toString()
                                            .replace(path.getFileSystem().getSeparator(), "/")));
                }
                Path file = path.resolve(MANIFEST);
                if (manifest.isEmpty() && Files.isRegularFile(file)) {
                    try (InputStream in = Files.newInputStream(file)) {
                        manifest = attributes(in);
                    }
                }
            } else {
                jar = true;
                try (ZipFile zip = new ZipFile(path.toFile())) {
                    zip.stream().filter(entry -> !entry.isDirectory()).forEach(entry -> entries.add(entry.getName()));
                    ZipEntry entry = zip.getEntry(MANIFEST);
                    if (entry != null) {
                        try (InputStream in = zip.getInputStream(entry)) {
                            manifest = attributes(in);
                        }
                    }
                }
            }
        }
        // Only a multi-release jar is read through its versions, a directory is read as it lies
        boolean multiRelease = jar && "true".equalsIgnoreCase(manifest.get("Multi-Release"));
        ObjSortedSet<String> classes = ObjSet.tree();
        NamePool.Builder resources = new NamePool.Builder();
        for (String entry : entries) {
            boolean type = entry.endsWith(".class");
            if (type && multiRelease && entry.startsWith(VERSIONS)) {
                // A release may add classes the base has no copy of, which the game loader reads through a versioned jar
                int slash = entry.indexOf('/', VERSIONS.length());
                String release = slash < 0 ? "" : entry.substring(VERSIONS.length(), slash);
                int version = !release.isEmpty()
                        && release.length() < 4
                        && release.chars().allMatch(c -> c >= '0' && c <= '9')
                        ? Integer.parseInt(release)
                        : 0;
                // No JarFile reads a release before 9, nor META-INF under a release, so those are plain files
                if (version < 9 || entry.startsWith("META-INF/", slash + 1)) {
                    resources.add(entry);
                } else if (version <= Runtime.version().feature() && !entry.endsWith("/" + MODULE_INFO)) {
                    classes.add(entry.substring(slash + 1, entry.length() - ".class".length()));
                }
            } else if (type && !entry.startsWith("META-INF/") && !entry.equals(MODULE_INFO)) {
                classes.add(entry.substring(0, entry.length() - ".class".length()));
            } else {
                resources.add(entry);
            }
        }
        return new SourceScan(source, key, resources.build(), NamePool.of(classes), manifest, Map.of(), CodeIndex.EMPTY,
                null, false, false);
    }

    static SourceScan read(BytesReader in, Source source, Key key, Supplier<CodeIndex.Local> local) {
        NamePool resources = NamePool.read(in);
        NamePool classes = NamePool.read(in);
        Obj2ObjMap<String, String> manifest = Obj2ObjMap.tree(String.CASE_INSENSITIVE_ORDER);
        manifest.putAll(in.map(BytesReader::text, BytesReader::text));
        Map<String, Facet> facets = facets(in);
        List<Nested> nested = in.nullable(NESTED);
        CodeIndex code = CodeIndex.read(in, classes, local);
        return new SourceScan(source, key, resources, classes, Obj2ObjSortedMap.copyOf(manifest), facets, code, nested,
                false, false);
    }

    static Map<String, Facet> facets(BytesReader in) {
        return in.map(BytesReader::text, from -> new Facet(from.bytes(), null));
    }

    static void facets(BytesWriter out, Map<String, Facet> facets) {
        out.map(facets, BytesWriter::text, (to, facet) -> to.bytes(facet.bytes));
    }

    static Map<String, Facet> encode(Map<FacetType<?>, Object> facets) {
        Obj2ObjOrderedMap<String, Facet> out = Obj2ObjMap.linked();
        facets.forEach((type, value) -> out.put(type.id(), Facet.of(type, value)));
        return out.asMap();
    }

    private static Obj2ObjMap<String, String> attributes(InputStream in) throws IOException {
        // Manifest names are case-insensitive, as java.util.jar.Attributes reads them
        Obj2ObjMap<String, String> out = Obj2ObjMap.tree(String.CASE_INSENSITIVE_ORDER);
        new Manifest(in).getMainAttributes().forEach((key, value) -> out.put(key.toString(), value.toString()));
        return Obj2ObjSortedMap.copyOf(out);
    }

    public Source source() {
        return source;
    }

    /**
     * Every file entry that isn't a class, sorted. Classes under {@code META-INF/versions/} are left out.
     */
    public NamePool resources() {
        return resources;
    }

    /**
     * Internal class names, sorted. Entries under {@code META-INF/} and {@code module-info} are not classes, except a
     * multi-release jar's classes for releases up to the running one.
     */
    public NamePool classes() {
        return classes;
    }

    /**
     * The manifest's main attributes, whose names ignore case.
     */
    public Obj2ObjMap<String, String> manifest() {
        return manifest;
    }

    public CodeIndex code() {
        return code;
    }

    /**
     * The ids of every facet the source holds.
     */
    public Set<String> facetIds() {
        return Collections.unmodifiableSet(facets.keySet());
    }

    /**
     * Whether this launch's scan already ran the Bansoukou this source holds.
     */
    public boolean toolRan() {
        return toolRan;
    }

    @Override
    public String toString() {
        return source.toString();
    }

    /**
     * Whether the source is a Cleanroom mod, by its {@code mod.json} or by the older {@code ModType: CRL}. A stratum is not,
     * because it holds no code.
     */
    public boolean cleanroomMod() {
        ModDescriptor mod = facet(Facets.MOD);
        return mod == null ? facet(Facets.PRE_BEDROCK_MOD) != null : !mod.stratum();
    }

    /**
     * Whether the source is Cleanroom itself, carrying its {@code builtin-mods.json} table on the game classpath.
     */
    public boolean cleanroom() {
        return facet(Facets.BUILTIN_MODS) != null;
    }

    /**
     * A Bansoukou swap is known for every source. {@link ModDescriptor.Tamper#MODIFIED} needs a mod that asked for
     * {@code checkForTamper}, outside a development run. Published MCP jars and {@code DeobfuscateJar} output never
     * hold a valid digest.
     */
    public ModDescriptor.Tamper tamper(boolean development) {
        if (patched) {
            return ModDescriptor.Tamper.BANSOUKOU;
        }
        ModDescriptor mod = facet(Facets.MOD);
        return mod == null || development ? ModDescriptor.Tamper.NONE : mod.tamper();
    }

    /**
     * The mods the source holds, a Cleanroom mod's or stratum's descriptor as Forge's facet would name it.
     */
    public List<Facets.ModInfo> mods() {
        ModDescriptor mod = facet(Facets.MOD);
        if (mod != null) {
            return List.of(new Facets.ModInfo(mod.id(), mod.name(), mod.version(),
                    mod.relations().dependencies().stream().map(ModDescriptor.Dependency::id).toList(),
                    mod.code().entrypoints().mod()));
        }
        List<Facets.ModInfo> mods = facet(Facets.FORGE_MOD);
        return mods == null ? List.of() : mods;
    }

    /**
     * The manifest's mod types, Forge's when it names none.
     */
    public List<String> modTypes() {
        String modType = manifest.get(ManifestKeys.MOD_TYPE);
        return modType == null
                ? List.of(ManifestKeys.FORGE_MOD_TYPE)
                : Stream.of(modType.split(",")).map(String::strip).toList();
    }

    /**
     * Sorted names of every resource under {@code prefix}, which ends with {@code /}.
     */
    public List<String> files(String prefix) {
        return resources.under(prefix);
    }

    /**
     * Sorted names of the directories directly under {@code dir} that hold a resource, the root's when it is empty.
     */
    public List<String> directories(String dir) {
        return resources.directories(dir);
    }

    /**
     * Whether the source holds the file, a class or a resource.
     */
    public boolean has(String entry) {
        if (entry.endsWith(".class") && classes.contains(entry.substring(0, entry.length() - ".class".length()))) {
            return true;
        }
        return resources.contains(entry);
    }

    /**
     * The source's Maven identity, from its parent's sidecar, else its own manifest.
     */
    public @Nullable MavenArtifact artifact() {
        MavenArtifact artifact = source.artifact();
        return artifact != null ? artifact : MavenArtifact.parse(manifest.get(MAVEN_ARTIFACT));
    }

    public <T> @Nullable T facet(FacetType<T> type) {
        Facet facet = facets.get(type.id());
        return facet == null ? null : facet.value(type);
    }

    /**
     * Whether the source loads on the client or the server. A Cleanroom mod says so in its descriptor's {@code side},
     * any other source in its manifest's {@code ModSide}.
     */
    boolean loadsOn(boolean client) {
        ModDescriptor mod = facet(Facets.MOD);
        if (mod != null) {
            return mod.loadsOn(client);
        }
        String modSide = manifest.get("ModSide");
        return modSide == null || modSide.equals("BOTH") || modSide.equals(client ? "CLIENT" : "SERVER");
    }

    @Nullable
    Key key() {
        return key;
    }

    Map<String, Facet> facets() {
        return facets;
    }

    @Nullable
    List<Nested> nested() {
        return nested;
    }

    SourceScan with(Map<String, Facet> facets, CodeIndex code) {
        return new SourceScan(source, key, resources, classes, manifest, facets, code, nested, toolRan, patched);
    }

    SourceScan withSource(Source source) {
        return new SourceScan(source, key, resources, classes, manifest, facets, code, nested, toolRan, patched);
    }

    SourceScan withNested(List<Nested> nested) {
        return new SourceScan(source, key, resources, classes, manifest, facets, code, nested, toolRan, patched);
    }

    SourceScan ranTool() {
        return new SourceScan(source, key, resources, classes, manifest, facets, code, nested, true, patched);
    }

    SourceScan patchedCopy() {
        return new SourceScan(source, key, resources, classes, manifest, facets, code, nested, toolRan, true);
    }

    /**
     * Whether the collect stage has run, or the scan came from the pack, which holds it collected.
     */
    boolean collected() {
        return code != CodeIndex.EMPTY;
    }

    /**
     * Returns the scan without collected facets or a code index.
     */
    SourceScan uncollected() {
        return with(Map.of(), CodeIndex.EMPTY);
    }

    /**
     * Everything but the code index's own pools.
     */
    void write(BytesWriter out) {
        resources.write(out);
        classes.write(out);
        out.map(manifest.asMap(), BytesWriter::text, BytesWriter::text);
        facets(out, facets);
        out.nullable(nested, NESTED);
        code.write(out);
    }

    /**
     * An archive's path, size and modification time, with a CRC-32 over its central directory.
     */
    record Key(String path, long size, long modified, long crc) { }

    /**
     * A jar entry the source nests, with what its extraction needs, so a persisted source isn't opened to expand it.
     *
     * @param sha256 hex digest of the entry's bytes, which names its extracted copy
     * @param nest   from the entry's {@code .meta} sidecar, and its own manifest for a missing {@code Maven-Artifact}
     */
    record Nested(String name, long crc, long size, String sha256, Source.Nest nest) implements Named { }

    /**
     * A facet's encoded bytes, and its value once asked for. A persisted facet decodes on first use, so a facet
     * nobody asks for costs nothing to load.
     */
    static final class Facet {

        private final byte[] bytes;

        private volatile @Nullable Object value;

        Facet(byte[] bytes, @Nullable Object value) {
            this.bytes = bytes;
            this.value = value;
        }

        @SuppressWarnings("unchecked")
        static <T> Facet of(FacetType<T> type, Object value) {
            return new Facet(type.marshal().toBytes((T) value), value);
        }

        @SuppressWarnings("unchecked")
        <T> T value(FacetType<T> type) {
            Object decoded = value;
            if (decoded == null) {
                try {
                    decoded = type.marshal().fromBytes(bytes);
                } catch (MarshalException e) {
                    throw new MarshalException("Facet " + type.id() + " could not be decoded", e);
                }
                value = decoded;
            }
            return (T) decoded;
        }

    }

}
