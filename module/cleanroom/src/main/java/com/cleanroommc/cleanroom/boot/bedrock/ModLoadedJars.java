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

import com.cleanroommc.cleanroom.boot.bedrock.Source.Origin;
import com.cleanroommc.cleanroom.cache.Cache;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.Walk;
import com.cleanroommc.cleanroom.util.ZipEntries;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import zone.rong.imaginebreaker.Index;
import zone.rong.imaginebreaker.api.ImagineBreaker;

import com.google.common.hash.Hashing;
import com.google.common.io.MoreFiles;
import org.tukaani.xz.LZMAInputStream;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.CRC32;
import java.util.zip.CheckedInputStream;
import java.util.zip.ZipFile;

/**
 * Jars that legacy mods add to {@code LaunchClassLoader} themselves, found here so the index holds them from the start.
 * Each mod's own copy then matches an indexed source, or a compatibility patch skips the step that made it.
 * <p>
 * A nested name with {@code !/} is decoded rather than copied. The part before it is the entry in the parent, and the
 * last part after it is the file name the copy is stored as.
 */
final class ModLoadedJars {

    private static final String JS_MACROS_DEPS = "JsMacrosDeps";
    private static final String LIB_LOADER = "LibLoader-";
    private static final String JAR_IN_JAR_CORE = "core.jar.lzma";
    private static final String JAR_IN_JAR_PLUGIN = ".jarInJar.JarInJarLoaderCoreMod";
    private static final String FE_TWEAKER = "com.forgeessentials.core.preloader.FELaunchHandler";
    private static final String FE_LIBRARIES = "libraries.zip";
    private static final String CSL_INSTALLER = "customskinloader/bootstrap/installer/CommonJarInstaller.class";
    private static final String CSL_COMMON = "META-INF/jar-jar/CustomSkinLoader-Common.jar";
    // Raise when the remapped common jar changes for the same CustomSkinLoader jar
    private static final String CSL_REMAP_VERSION = "1";
    private static final Source.Nest LOOSE = new Source.Nest(null, null, List.of(), false);

    private ModLoadedJars() { }

    /**
     * Entries the parent holds as they are, beside its {@code ContainedDeps}.
     * <ul>
     *     <li>jsMacros extracts its {@code JsMacrosDeps} from {@code META-INF/jars/}.</li>
     *     <li>LibLoader extracts each {@code LibLoader-file<n>} from the root.</li>
     *     <li>anatawa12's Jar-in-Jar decodes {@code core.jar.lzma}.</li>
     * </ul>
     */
    static List<String> entries(SourceScan parent) {
        List<String> names = new ArrayList<>();
        Obj2ObjMap<String, String> manifest = parent.manifest();
        String deps = manifest.get(JS_MACROS_DEPS);
        if (deps != null) {
            for (String dep : deps.split("\\s+")) {
                if (!dep.isBlank() && parent.has("META-INF/jars/" + dep)) {
                    names.add("META-INF/jars/" + dep);
                }
            }
        }
        manifest.forEach((key, value) -> {
            if (key.startsWith(LIB_LOADER + "file") && parent.has(value)) {
                names.add(value);
            }
        });
        String plugin = manifest.get(ManifestKeys.CORE_PLUGIN);
        if (plugin != null && plugin.endsWith(JAR_IN_JAR_PLUGIN) && parent.has(JAR_IN_JAR_CORE)) {
            names.add(JAR_IN_JAR_CORE + "!/core.jar");
        }
        return names;
    }

    /**
     * Entries only known once the parent is open: ForgeEssentials extracts the jars of its {@code libraries.zip}.
     */
    static List<String> opened(SourceScan parent, ZipFile zip, Cache cache) throws IOException {
        if (!FE_TWEAKER.equals(parent.manifest().get(ManifestKeys.TWEAK_CLASS)) || !parent.has(FE_LIBRARIES)) {
            return List.of();
        }
        List<String> names = new ArrayList<>();
        try (ZipFile libraries = new ZipFile(Bedrock.extractNested(zip, zip.getEntry(FE_LIBRARIES), cache, null)
                        .toFile())) {
            libraries.stream()
                    .filter(entry -> !entry.isDirectory() && entry.getName().endsWith(".jar"))
                    .forEach(entry -> names.add(FE_LIBRARIES + "!/" + entry.getName()));
        }
        return names;
    }

    static boolean nests(SourceScan parent) {
        return !entries(parent).isEmpty()
                || FE_TWEAKER.equals(parent.manifest().get(ManifestKeys.TWEAK_CLASS)) && parent.has(FE_LIBRARIES);
    }

    static SourceScan.Nested nested(ZipFile zip, String name, Cache cache) throws IOException {
        Path path = extract(zip, name, cache);
        CRC32 crc = new CRC32();
        try (InputStream in = new CheckedInputStream(Files.newInputStream(path), crc)) {
            in.transferTo(OutputStream.nullOutputStream());
        }
        return new SourceScan.Nested(name, crc.getValue(), Files.size(path), path.getParent().getFileName().toString(),
                LOOSE);
    }

    static Path extract(ZipFile zip, String name, Cache cache) throws IOException {
        int split = name.indexOf("!/");
        String outer = name.substring(0, split);
        String inner = name.substring(split + 2);
        if (outer.endsWith(".lzma")) {
            byte[] bytes;
            try (InputStream in = new LZMAInputStream(zip.getInputStream(zip.getEntry(outer)))) {
                bytes = in.readNBytes(ZipEntries.MAX_BYTES);
                if (in.read() != -1) {
                    throw new IOException(zip.getName() + "!/" + outer + " decodes to more than the "
                                    + ZipEntries.MAX_BYTES + " byte limit");
                }
            }
            CRC32 crc = new CRC32();
            crc.update(bytes);
            return cache.store(null, inner, bytes.length, crc.getValue(), () -> new ByteArrayInputStream(bytes));
        }
        try (ZipFile archive = new ZipFile(Bedrock.extractNested(zip, zip.getEntry(outer), cache, null).toFile())) {
            return Bedrock.extractNested(archive, archive.getEntry(inner), cache, null);
        }
    }

    /**
     * Jars from folders a mod reads, and jars a mod builds from its own, as nested sources of that mod.
     * <ul>
     *     <li>Railcraft adds the emblem packages in {@code mods/railcraft/emblems/}, on the client.</li>
     *     <li>ModularWarfare adds the addons in {@code addons_mwf/}.</li>
     *     <li>DynamX adds the jars inside each content pack folder of {@code DynamX/}.</li>
     *     <li>ForgeEssentials adds the modules in {@code ForgeEssentials/modules/}.</li>
     *     <li>LibLoader adds the libraries it downloaded into {@code libraries/}. They are no longer downloadable,
     *         so only a copy an earlier launch left is found.</li>
     *     <li>CustomSkinLoader remaps its common jar for the running Minecraft, which runs here on its own code.</li>
     * </ul>
     */
    static List<Source> sources(List<SourceScan> scans, Path gameDir, boolean client, Cache global) {
        List<Source> sources = new ArrayList<>();
        for (SourceScan scan : scans) {
            Origin origin = scan.source().origin();
            if (origin == Origin.GAME || origin == Origin.PACK || !Files.isRegularFile(scan.source().path())) {
                continue;
            }
            List<Path> jars = new ArrayList<>();
            if (client && scan.has("mods/railcraft/client/emblems/EmblemPackageManager.class")) {
                jars.addAll(jars(gameDir.resolve("mods/railcraft/emblems"), 1));
            }
            if (scan.has("com/modularwarfare/addon/AddonLoaderManager.class")) {
                jars.addAll(jars(gameDir.resolve("addons_mwf"), 1));
            }
            if (scan.has("fr/dynamx/common/contentpack/ContentPackLoader.class")) {
                jars.addAll(jars(gameDir.resolve("DynamX"), 2)
                                .stream()
                                .filter(jar -> !jar.getParent().equals(gameDir.resolve("DynamX")))
                                .toList());
            }
            if (FE_TWEAKER.equals(scan.manifest().get(ManifestKeys.TWEAK_CLASS))) {
                jars.addAll(jars(gameDir.resolve("ForgeEssentials/modules"), 1));
            }
            jars.addAll(libLoader(scan, gameDir.resolve("libraries")));
            if (scan.has(CSL_INSTALLER) && scan.has(CSL_COMMON)) {
                jars.add(customSkinLoader(scan.source().path(), global.namespace("customskinloader")));
            }
            jars.forEach(jar -> sources.add(new Source(jar.toAbsolutePath().normalize(), Origin.NESTED, scan.source(),
                    LOOSE)));
        }
        return sources;
    }

    private static List<Path> jars(Path root, int depth) {
        if (!Files.isDirectory(root)) {
            return List.of();
        }
        try (Stream<Path> walk = Walk.walk(root, depth)) {
            return walk.filter(path -> Files.isRegularFile(path) && path.getFileName().toString().endsWith(".jar"))
                    .sorted()
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException("Bedrock could not list " + root, e);
        }
    }

    /**
     * LibLoader stores a library as {@code <group>/<name>-<version>/<name>-<version>[-<classifier>].jar}, and adds the
     * first 16 characters of its SHA-512 to the folder for versions it can't order.
     */
    private static List<Path> libLoader(SourceScan scan, Path libraries) {
        Obj2ObjMap<String, String> manifest = scan.manifest();
        List<Path> jars = new ArrayList<>();
        Path root = libraries.toAbsolutePath().normalize();
        for (int i = 0; manifest.containsKey(LIB_LOADER + "group" + i); i++) {
            String sha512 = manifest.get(LIB_LOADER + "sha512hash" + i);
            if (sha512 == null || manifest.containsKey(LIB_LOADER + "file" + i)) {
                continue;
            }
            String name = manifest.get(LIB_LOADER + "name" + i);
            String version = manifest.get(LIB_LOADER + "version" + i);
            String classifier = manifest.get(LIB_LOADER + "classifier" + i);
            if (name == null || version == null || sha512.length() < 16) {
                CleanroomLog.bedrock()
                        .warn("Skipping LibLoader library {} of {}, because its manifest entry is incomplete", i,
                                scan.source());
                continue;
            }
            String file = name + '-' + version + (classifier == null ? "" : '-' + classifier) + ".jar";
            Path group = root.resolve(manifest.get(LIB_LOADER + "group" + i).replace('.', '/'));
            Path jar = Stream.of(group.resolve(name + '-' + version).resolve(file),
                    group.resolve(name + '-' + version + '-' + sha512.substring(0, 16)).resolve(file))
                    .map(Path::normalize)
                    .filter(path -> path.startsWith(root) && Files.isRegularFile(path))
                    .findFirst()
                    .orElse(null);
            if (jar == null) {
                CleanroomLog.bedrock()
                        .warn("{} needs {}, which LibLoader downloaded from a repository that is gone. Place it at {}",
                                scan.source(), file, group.resolve(name + '-' + version).resolve(file));
            } else {
                jars.add(jar);
            }
        }
        return jars;
    }

    private static Path customSkinLoader(Path jar, Cache cache) {
        try {
            String hash = MoreFiles.asByteSource(jar).hash(Hashing.sha256()).toString();
            // An older build would take a newer build's jar at the same path, so each version has its own
            return cache.fromBytes(() -> remapCommon(jar))
                    .get("remap-" + CSL_REMAP_VERSION + "/" + hash + "/CustomSkinLoader-Common.jar");
        } catch (IOException e) {
            throw new UncheckedIOException("Bedrock could not remap CustomSkinLoader's common jar in " + jar, e);
        }
    }

    private static byte[] remapCommon(Path jar) throws Exception {
        try (URLClassLoader loader = new URLClassLoader("customskinloader", new URL[] { jar.toUri().toURL() },
                Bedrock.class.getClassLoader()); InputStream mapping = loader.getResourceAsStream("customskinloader/mapping.xml"); InputStream common = loader.getResourceAsStream(CSL_COMMON)) {
            Class<?> parser = loader.loadClass("customskinloader.bootstrap.mapping.Parser");
            Object mappings = parser.getMethod("parse", InputStream.class, String.class)
                    .invoke(parser.getConstructor().newInstance(), mapping, "srg");
            Class<?> remapper = loader.loadClass("customskinloader.bootstrap.installer.NestedJarRemapper");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImagineBreaker breaker = Index.get();
            Object instance = breaker.newInstance(breaker.declaredConstructor(remapper, mappings.getClass()), mappings);
            breaker.invoke(instance, breaker.declaredMethod(remapper, "remapJar", InputStream.class,
                            OutputStream.class),
                    common, out);
            return out.toByteArray();
        }
    }

}
