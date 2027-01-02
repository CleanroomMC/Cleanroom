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

import com.cleanroommc.cleanroom.boot.bedrock.Facets;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor;
import com.cleanroommc.cleanroom.boot.bedrock.SourceIndex;
import com.cleanroommc.cleanroom.boot.bedrock.SourceScan;
import com.cleanroommc.cleanroom.mod.forge.ForgeLifecycle;
import com.cleanroommc.cleanroom.strata.dialect.JsonDialect;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.Walk;
import com.cleanroommc.cleanroom.util.ZipEntries;
import com.cleanroommc.vectra.api.map.objs.Obj2IntMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjCursor;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;
import com.cleanroommc.vectra.api.multimap.objs.Obj2ObjMultimap;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import org.jspecify.annotations.Nullable;

import net.minecraft.launchwrapper.Launch;
import net.minecraft.server.MinecraftServer;
import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraftforge.fml.common.ModContainer;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * The providers behind the DATA root, which read live game state.
 */
public final class StratumProviders {

    public static final String PACKS_DIR = "strata";

    /**
     * The DATA root's stack, with the instance then the world {@code order.json} applied.
     */
    public static final StratumProvider DATA = () -> {
        Path instance = strataPacksDir();
        Path overrides = worldPacksDir(FMLCommonHandler.instance().getMinecraftServerInstance());
        Supplier<List<Stratum>> mods = mods();
        return () -> {
            List<Stratum> strata = new ArrayList<>();
            try {
                strata.addAll(vanilla());
                strata.addAll(mods.get());
                strata.addAll(packs(Stratum.Band.STRATA_PACKS, instance));
                strata.addAll(packs(Stratum.Band.WORLD_OVERRIDES, overrides));
                Map<String, String> aliases = dropAliases(strata);
                List<Stratum> ordered = PackOrder.read(instance)
                        .resolve(strata, aliases)
                        .then(PackOrder.read(overrides).resolve(strata, aliases))
                        .apply(strata);
                // A disabled pack is never read, so it may be newer
                for (Stratum stratum : ordered) {
                    if (stratum.isPack() && stratum.source() != null) {
                        checkSchema(stratum.source());
                    }
                }
                return ordered;
            } catch (Throwable t) {
                new Strata(strata).close();
                throw t;
            }
        };
    };

    private StratumProviders() { }

    /**
     * One stratum per mod source in mod order, holding every mod id the source provides.
     */
    public static Supplier<List<Stratum>> mods() {
        SourceIndex bedrock = SourceIndex.current();
        // A source keeps its place after the first of its mods
        Obj2ObjOrderedMap<File, List<String>> modsByFile = Obj2ObjMap.linked();
        for (ModContainer mod : ForgeLifecycle.current().active()) {
            if (mod.getResource() != null) {
                modsByFile.computeIfAbsent(mod.getResource(), _ -> new ArrayList<>()).add(mod.getModId());
            }
        }
        Function<Set<String>, Set<String>> after = loadsAfter();
        return () -> {
            Path vanilla = vanillaPath();
            Obj2ObjMap<Path, SourceScan> scans = Obj2ObjMap.create();
            Obj2ObjOrderedMap<Path, List<String>> modsBySource = Obj2ObjMap.linked();
            modsByFile.forEach((file, ids) -> {
                Path path = file.exists() ? canonical(file) : null;
                if (path != null && !path.equals(vanilla)) {
                    modsBySource.computeIfAbsent(path, _ -> new ArrayList<>()).addAll(ids);
                    if (bedrock != null) {
                        SourceScan scan = bedrock.source(file.toPath());
                        if (scan != null) {
                            scans.putIfAbsent(path, scan);
                        }
                    }
                }
            });
            List<Stratum> strata = new ArrayList<>(modsBySource.size());
            modsBySource.forEach((path, modIds) -> {
                try {
                    StratumIndex source = StratumIndex.open(path);
                    SourceScan scan = scans.get(path);
                    boolean aware = scan == null
                            ? source.has(ModDescriptor.STRATUM_FILE) || source.has(ModDescriptor.MOD_FILE)
                            : scan.facet(Facets.STRATA_PACK) != null;
                    Set<String> ids = Set.copyOf(modIds);
                    strata.add(Stratum.mod(modIds.getFirst(), ids, source, !aware, after.apply(ids)));
                } catch (IOException e) {
                    CleanroomLog.strata()
                            .warn("Skipping unreadable source {} of mod '{}': {}", path, modIds.getFirst(),
                                    e.toString());
                }
            });
            return strata;
        };
    }

    public static List<Set<String>> modOrder() {
        if (ForgeLifecycle.current() == null) {
            return List.of();
        }
        List<Stratum> mods = mods().get();
        PackOrder order = PackOrder.read(strataPacksDir()).resolve(mods, Map.of());
        try (Strata stack = new Strata(order.place(mods))) {
            return stack.layers().stream().map(Stratum::modIds).toList();
        }
    }

    /**
     * Every folder or {@code .zip} directly under {@code dir}, sorted by name with {@link String#compareTo}, so the
     * order is the same on every OS. Hidden folders and {@code __MACOSX} are skipped.
     */
    public static List<Stratum> packs(Stratum.Band band, @Nullable Path dir) {
        List<Path> children = children(dir);
        List<Stratum> strata = new ArrayList<>(children.size());
        for (int i = 0; i < children.size(); i++) {
            Path child = children.get(i);
            String name = child.getFileName().toString();
            try {
                StratumIndex source = StratumIndex.openPack(child.toRealPath(), false);
                // A data pack ships pack.mcmeta too, and 1.12 resource packs never held data/
                boolean legacy = !source.has(ModDescriptor.STRATUM_FILE)
                        && source.has("pack.mcmeta")
                        && source.directories("data").isEmpty();
                // The migrated world data sits under every pack the player adds unless order.json lists it
                int position = band == Stratum.Band.WORLD_OVERRIDES && name.equals(WorldMigration.PACK) ? -1 : i;
                strata.add(Stratum.pack(band, name, source, legacy, position));
            } catch (IOException e) {
                CleanroomLog.strata().warn("Skipping unreadable pack {}: {}", child, e.toString());
            }
        }
        return strata;
    }

    /**
     * The packs in {@code dir}, lowest first, ranked by its {@code order.json} as the DATA root ranks them. A
     * world's own {@code order.json} changes data only, because assets load before a world does. Links to one pack count
     * once, under the last name, ranked by whichever of its names {@code order.json} puts highest, as {@link #DATA}
     * keeps and ranks them.
     */
    public static List<Path> strataPacks(@Nullable Path dir) {
        PackOrder packOrder = PackOrder.read(dir);
        List<String> order = packOrder.order();
        Set<String> disabled = packOrder.disabled();
        Obj2ObjOrderedMap<Path, Path> kept = Obj2ObjMap.linked();
        ObjSet<Path> disabledPaths = ObjSet.create();
        Obj2IntMap<Path> ranks = Obj2IntMap.create();
        for (Path pack : children(dir)) {
            Path real = canonical(pack.toFile());
            String name = "strata/" + pack.getFileName();
            if (disabled.contains(name)) {
                disabledPaths.add(real);
            }
            kept.remove(real);
            kept.put(real, pack);
            ranks.merge(real, order.lastIndexOf(name), Math::max);
        }
        kept.removeIf((real, _) -> disabledPaths.contains(real));
        kept.keyStream().forEach(StratumProviders::checkSchema);
        return kept.keyStream().sorted(Comparator.comparingInt(real -> ranks.get(real))).map(kept::get).toList();
    }

    /**
     * Changes when a pack in {@code dir} or its {@code order.json} changes on disk, read from file names, sizes and
     * modification times.
     */
    public static long stamp(@Nullable Path dir) {
        if (dir == null) {
            return 0;
        }
        long stamp = stamp(dir, dir.resolve(PackOrder.FILE));
        for (Path pack : children(dir)) {
            try (Stream<Path> files = Walk.walk(pack)) {
                // The walk lists a folder in the order its file system does
                for (Path file : files.sorted(Comparator.comparing(file -> name(dir, file))).toList()) {
                    stamp = 31 * stamp + stamp(dir, file);
                }
            } catch (IOException e) {
                stamp = 31 * stamp + name(dir, pack).hashCode();
            }
        }
        return stamp;
    }

    private static long stamp(Path dir, Path file) {
        long stamp = name(dir, file).hashCode();
        try {
            BasicFileAttributes attributes = Files.readAttributes(file, BasicFileAttributes.class);
            return (31 * stamp + attributes.size()) * 31 + attributes.lastModifiedTime().toMillis();
        } catch (IOException e) {
            return stamp;
        }
    }

    public static @Nullable Path strataPacksDir() {
        return Launch.minecraftHome == null ? null : Launch.minecraftHome.toPath().resolve(PACKS_DIR);
    }

    /**
     * Found through the save format, since no world exists before worlds load.
     */
    public static @Nullable Path worldPacksDir(@Nullable MinecraftServer server) {
        // Dedicated server exists during mod loading but only names its world afterwards
        if (server == null || server.getFolderName() == null) {
            return null;
        }
        return server.getActiveAnvilConverter().getFile(server.getFolderName(), PACKS_DIR).toPath();
    }

    /**
     * Keeps the highest of the packs that resolve to one physical source and closes the rest.
     *
     * @return each dropped pack's name to the kept pack's name
     */
    public static Map<String, String> dropAliases(List<Stratum> strata) {
        Obj2ObjMap<Path, Stratum> kept = Obj2ObjMap.create();
        Obj2ObjMap<String, String> aliases = Obj2ObjMap.create();
        for (Stratum pack : List.copyOf(strata)) {
            if (!pack.isPack()) {
                continue;
            }
            Path path = pack.source().path();
            Stratum other = kept.putIfAbsent(path, pack);
            if (other == null) {
                continue;
            }
            Stratum high = Stratum.LAYER_ORDER.compare(pack, other) >= 0 ? pack : other;
            Stratum low = high == pack ? other : pack;
            kept.put(path, high);
            for (Obj2ObjCursor<String, String> cursor = aliases.cursor(); cursor.hasNext();) {
                cursor.next();
                if (cursor.value().equals(low.name())) {
                    cursor.value(high.name());
                }
            }
            aliases.put(low.name(), high.name());
            strata.remove(low);
            CleanroomLog.strata()
                    .warn("Packs '{}' ({}) and '{}' ({}) are the same pack at {}, so only '{}' is read", low.name(),
                            linkKind(low), high.name(), linkKind(high), path, high.name());
            close(low);
        }
        return aliases.asMap();
    }

    public static Path canonical(File file) {
        try {
            return file.getCanonicalFile().toPath();
        } catch (IOException e) {
            return file.getAbsoluteFile().toPath();
        }
    }

    /**
     * The game jar, found through vanilla's own asset marker, or nothing without one.
     */
    static List<Stratum> vanilla() {
        Path path = vanillaPath();
        if (path == null) {
            return List.of();
        }
        try {
            return List.of(Stratum.vanilla(StratumIndex.open(path)));
        } catch (IOException e) {
            CleanroomLog.strata()
                    .warn("Couldn't open the game jar {}, so it contributes no Strata data: {}", path, e.toString());
            return List.of();
        }
    }

    /**
     * Closes a pack nothing reads.
     */
    static void close(Stratum pack) {
        try {
            if (pack.source() != null) {
                pack.source().close();
            }
        } catch (IOException e) {
            CleanroomLog.strata().warn("Could not close pack '{}': {}", pack.name(), e.toString());
        }
    }

    /**
     * Maps a source's mod ids to the mod ids it loads after, from its own rules and from other mods' {@code before}.
     */
    static Function<Set<String>, Set<String>> loadsAfter() {
        Obj2ObjMultimap<String, String> after = Obj2ObjMultimap.set();
        List<ModContainer> mods = ForgeLifecycle.current() == null ? List.of() : ForgeLifecycle.current().active();
        for (ModContainer mod : mods) {
            mod.getDependencies().forEach(dep -> after.put(mod.getModId(), dep.getLabel()));
            mod.getDependants().forEach(dep -> after.put(dep.getLabel(), mod.getModId()));
        }
        return modIds -> {
            ObjSet<String> out = ObjSet.create();
            modIds.forEach(id -> after.get(id).forEach(out::add));
            return out.asSet();
        };
    }

    /**
     * Stops the load for a pack whose {@code stratum.json} is of a newer schema, which covers its data and assets too.
     * One that can't be read is left for its opener to report.
     */
    private static void checkSchema(StratumIndex source) {
        if (!source.has(ModDescriptor.STRATUM_FILE)) {
            return;
        }
        JsonElement json;
        try {
            json = JsonDialect.parse(source.read(ModDescriptor.STRATUM_FILE));
        } catch (IOException | JsonParseException e) {
            return;
        }
        if (json instanceof JsonObject object) {
            ModDescriptor.SCHEMA.read(object, ModDescriptor.STRATUM_FILE + " in " + source.path());
        }
    }

    private static void checkSchema(Path pack) {
        JsonElement json;
        try {
            if (Files.isDirectory(pack)) {
                Path file = pack.resolve(ModDescriptor.STRATUM_FILE);
                if (!Files.isRegularFile(file) || Files.size(file) > ZipEntries.MAX_BYTES) {
                    return;
                }
                json = JsonDialect.parse(Files.readAllBytes(file));
            } else {
                try (ZipFile zip = new ZipFile(pack.toFile())) {
                    ZipEntry entry = zip.getEntry(ModDescriptor.STRATUM_FILE);
                    if (entry == null) {
                        return;
                    }
                    json = JsonDialect.parse(ZipEntries.read(zip, entry));
                }
            }
        } catch (IOException | JsonParseException e) {
            return;
        }
        if (json instanceof JsonObject object) {
            ModDescriptor.SCHEMA.read(object, ModDescriptor.STRATUM_FILE + " in " + pack);
        }
    }

    private static String name(Path dir, Path file) {
        return dir.relativize(file).toString().replace(File.separatorChar, '/');
    }

    private static List<Path> children(@Nullable Path root) {
        if (root == null || !Files.isDirectory(root)) {
            return List.of();
        }
        try (Stream<Path> list = Files.list(root)) {
            return list.filter(child -> {
                String name = child.getFileName().toString();
                String lower = name.toLowerCase(Locale.ROOT);
                if (lower.endsWith(".jar") && Files.isRegularFile(child)) {
                    CleanroomLog.strata()
                            .warn("Skipping {}, since a jar belongs in mods/ and strata/ holds folders and .zip packs",
                                    child);
                }
                return !name.startsWith(".")
                        && !name.equals("__MACOSX")
                        && (Files.isDirectory(child) || lower.endsWith(".zip") && Files.isRegularFile(child));
            }).sorted((a, b) -> a.getFileName().toString().compareTo(b.getFileName().toString())).toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static @Nullable Path vanillaPath() {
        URL marker = MinecraftServer.class.getResource("/assets/.mcassetsroot");
        if (marker == null) {
            CleanroomLog.strata()
                    .warn("Couldn't find /assets/.mcassetsroot, so the game jar contributes no Strata data");
            return null;
        }
        try {
            return switch (marker.getProtocol()) {
                case "jar" -> {
                    String file = marker.getPath();
                    yield canonical(new File(URI.create(file.substring(0, file.indexOf("!/")))));
                }
                case "file" -> canonical(new File(marker.toURI()).getParentFile().getParentFile());
                default -> {
                    CleanroomLog.strata()
                            .warn("Unsupported scheme {} for the game jar, so it contributes no Strata data", marker);
                    yield null;
                }
            };
        } catch (URISyntaxException | RuntimeException e) {
            CleanroomLog.strata().warn("Couldn't resolve the game jar from {}: {}", marker, e.toString());
            return null;
        }
    }

    private static String linkKind(Stratum pack) {
        Path dir = pack.band() == Stratum.Band.STRATA_PACKS
                ? strataPacksDir()
                : worldPacksDir(FMLCommonHandler.instance().getMinecraftServerInstance());
        if (dir == null) {
            return "unknown";
        }
        Path path = dir.resolve(pack.name().substring(pack.name().indexOf('/') + 1)).toAbsolutePath().normalize();
        try {
            BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS);
            if (attributes.isSymbolicLink()) {
                return "a symbolic link at " + path;
            }
            // Windows reports a junction as neither a link nor a directory
            if (attributes.isOther()) {
                return "a junction at " + path;
            }
        } catch (IOException e) {
            return "unreadable at " + path;
        }
        return path.equals(pack.source().path()) ? "the pack itself at " + path : "inside a linked folder at " + path;
    }

}
