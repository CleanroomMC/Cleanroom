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

import com.cleanroommc.cleanroom.boot.util.Parallelism;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.vectra.api.map.ints.Int2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2IntMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.set.ints.IntSet;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.annotation.Annotation;
import java.lang.ref.SoftReference;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.function.UnaryOperator;

/**
 * Every source of the run and which one each class loads from. Frozen once, never changed.
 * <p>
 * {@link #annotated} and {@link #classes} search every class without loading one:
 *
 * <pre>{@code
 * SourceIndex.current().annotated(Plugin.class).onClasses().forEach(found -> register(found.type().name()));
 * }</pre>
 *
 * {@link #info} answers for one class, and {@link #uses(String)} for what its code uses.
 */
public final class SourceIndex {

    static final String SIDE_ONLY = "Lnet/minecraftforge/fml/relauncher/SideOnly;";

    private static final String WORLD = "net/minecraft/world/World";
    private static final Set<IndexPart> SHAPE = EnumSet.of(IndexPart.MEMBERS, IndexPart.NEST);
    private static final Set<IndexPart> ANNOTATED = EnumSet.of(IndexPart.ANNOTATIONS, IndexPart.MEMBERS);
    private static final String KOTLIN_PROVIDER = "io.github.chaosunity.forgelin.preloader.ForgelinPlugin";

    private static volatile @Nullable SourceIndex current;

    private final List<SourceScan> sources;
    private final List<SourceScan> precedence;
    private final Obj2ObjMap<Path, SourceScan> paths = Obj2ObjMap.create();
    private final Holders holders;
    private final boolean deobfuscated;
    private final boolean development;
    private final @Nullable BinPatches patches;
    private final boolean client;
    /**
     * By {@link Held#place}
     */
    private final List<Held> held;
    private final ScanLoader scanLoader;
    private final List<List<DeclaredPrimer>> primers;
    private final DeclaredMods mods;
    private final Obj2ObjMap<Source, SourceFiles> files = Obj2ObjMap.concurrent();
    /**
     * By {@link Held#place}, for the sources whose code index leaves them out
     */
    private final Int2ObjMap<SoftReference<CodeIndex>> uses = Int2ObjMap.concurrent();

    private volatile @Nullable Game game;

    private SourceIndex(List<SourceScan> sources, List<SourceScan> precedence, Holders holders, List<Held> held,
            boolean deobfuscated, boolean development, @Nullable BinPatches patches, boolean client,
            ScanLoader scanLoader, DeclaredMods mods, List<List<DeclaredPrimer>> primers) {
        this.sources = sources;
        this.precedence = precedence;
        for (SourceScan scan : sources) {
            for (Path path : scan.source().paths()) {
                paths.putIfAbsent(path.toAbsolutePath().normalize(), scan);
                // Strata looks sources up by their canonical path
                try {
                    paths.putIfAbsent(path.toRealPath(), scan);
                } catch (IOException ignored) { }
            }
        }
        this.holders = holders;
        this.held = held;
        this.deobfuscated = deobfuscated;
        this.development = development;
        this.patches = patches;
        this.client = client;
        this.scanLoader = scanLoader;
        this.mods = mods;
        this.primers = primers;
    }

    /**
     * The index of this launch.
     *
     * @return null before the scan
     */
    public static @Nullable SourceIndex current() {
        return current;
    }

    /**
     * The package of an internal class name, with slashes. Empty for the unnamed package.
     */
    public static String packageOf(String className) {
        int at = className.lastIndexOf('/');
        return at < 0 ? "" : className.substring(0, at);
    }

    /**
     * When several sources hold a class, the first by {@link Source.Origin}, then Forgelin-Continuous, then by locate
     * order keeps it. Forgelin-Continuous is the Kotlin every mod gets, whichever older copies other jars bundle.
     * Each source that loses a class is reported once, with the packages it lost.
     * <p>
     * Classes the patches add load from the patches' holder, and classes they remove are dropped.
     * <p>
     * Each source's code index resolves through the merged pools.
     *
     * @param scans    by origin, then in locate order
     * @param frozen   the pools of {@code scans}
     * @param gameDir  where {@link DeclaredMods} reads the player's mod states and injected dependencies
     * @param requesters who asked for each nested jar, by its key
     * @param problems joined by what checking the mods and ordering their primers find
     */
    static SourceIndex freeze(List<SourceScan> scans, CodeIndex.Frozen frozen, boolean development,
            @Nullable BinPatches patches, Set<IndexPart> parts, ScanLoader scanLoader, Path gameDir, boolean client,
            Obj2ObjMap<String, List<String>> requesters, List<String> problems) {
        List<SourceScan> ordered = new ArrayList<>(scans.size());
        List<Held> held = new ArrayList<>(scans.size() + 1);
        for (int i = 0; i < scans.size(); i++) {
            SourceScan scan = scans.get(i).with(scans.get(i).facets(), frozen.bind(i, scans.get(i).code()));
            ordered.add(scan);
            held.add(new Held(i, scan, scan.code()));
        }
        Set<String> removed = patches == null ? Set.of() : patches.removed();
        if (patches != null) {
            try {
                held.add(new Held(scans.size(), patches.holder(), CodeIndex.of(parts, patches.addedClasses().asMap())));
            } catch (IOException e) {
                throw new UncheckedIOException("Bedrock could not read the classes binary patches add", e);
            }
        }
        Holders holders = new Holders(held.stream().map(each -> each.code.classes()).toList());
        if (patches != null) {
            // First, since they load over any source's copy
            int id = 0;
            for (String name : held.getLast().code.classes()) {
                if (!removed.contains(name)) {
                    holders.putIfAbsent(name, scans.size(), id);
                }
                id++;
            }
        }
        List<SourceScan> precedence = ordered.stream()
                .sorted(Comparator.<SourceScan, Source.Origin>comparing(scan -> scan.source().origin())
                                .thenComparing(scan -> !KOTLIN_PROVIDER.equals(scan.manifest()
                                                .get(ManifestKeys.CORE_PLUGIN))))
                .toList();
        Obj2IntMap<SourceScan> places = Obj2IntMap.identity(ordered.size());
        for (int i = 0; i < ordered.size(); i++) {
            places.put(ordered.get(i), i);
        }
        for (SourceScan scan : precedence) {
            ObjSet<String> lost = ObjSet.create();
            ObjSet<Source> winners = ObjSet.create();
            int source = places.get(scan);
            int id = 0;
            for (String name : scan.classes()) {
                int holder = removed.contains(name) ? -1 : holders.putIfAbsent(name, source, id);
                id++;
                if (holder >= 0 && holder < ordered.size()) {
                    lost.add(packageOf(name).replace('/', '.'));
                    winners.add(ordered.get(holder).source());
                }
            }
            if (!lost.isEmpty()) {
                CleanroomLog.bedrock().warn("{} loses its classes in {} to {}", scan.source(), lost, winners);
            }
        }
        DeclaredMods mods = DeclaredMods.of(ordered, gameDir, client, development, requesters, problems);
        List<List<DeclaredPrimer>> primers = DeclaredPrimer.resolve(mods.all(), problems);
        for (List<DeclaredPrimer> stage : primers) {
            for (DeclaredPrimer primer : stage) {
                SourceScan declaring = mods.source(primer.id());
                SourceScan holder = source(held, holders, primer.className());
                if (declaring != null && holder != null && !holder.source().equals(declaring.source())) {
                    problems.add("The primer of '" + primer.id() + "', " + primer.className() + ", is declared by "
                                    + declaring.source() + " and loads from " + holder.source()
                                    + ", which holds the same " + "class. Rename one of them");
                }
            }
        }
        return new SourceIndex(Collections.unmodifiableList(ordered), precedence, holders, List.copyOf(held),
                deobfuscated(ordered), development, patches, client, scanLoader, mods, primers);
    }

    static void publish(SourceIndex index) {
        current = index;
    }

    static String descriptor(String type) {
        return "L" + type.replace('.', '/') + ";";
    }

    private static boolean deobfuscated(List<SourceScan> scans) {
        return scans.stream()
                .anyMatch(scan -> scan.source().origin() == Source.Origin.GAME && scan.classes().contains(WORLD));
    }

    private static @Nullable SourceScan source(List<Held> held, Holders holders, String className) {
        int holder = holders.get(className);
        return holder < 0 ? null : held.get(holder).scan;
    }

    /**
     * By origin, then in locate order.
     */
    public List<SourceScan> sources() {
        return sources;
    }

    /**
     * The order in which sources keep a class or resource that several of them hold.
     */
    public List<SourceScan> precedence() {
        return precedence;
    }

    /**
     * The source {@code className} loads from, by internal name.
     */
    public @Nullable SourceScan source(String className) {
        long found = findClass(className);
        return found < 0 ? null : held.get((int) (found >>> 32)).scan;
    }

    /**
     * The source {@code type} loads from, or null when no source holds it.
     */
    public @Nullable SourceScan source(Class<?> type) {
        return source(type.getName().replace('.', '/'));
    }

    public @Nullable SourceScan source(Path path) {
        return paths.get(path.toAbsolutePath().normalize());
    }

    /**
     * The first mod of the source {@code className} loads from, by internal name.
     *
     * @return null for a class of Minecraft, Forge, Cleanroom or a library, and for one no source holds
     */
    public @Nullable ModDescriptor owner(String className) {
        SourceScan scan = source(className);
        return scan == null || scan.source().origin() == Source.Origin.GAME ? null : owner(scan);
    }

    /**
     * The first mod of the source {@code type} loads from.
     *
     * @return null for a class of Minecraft, Forge, Cleanroom or a library, and for one no source holds
     */
    public @Nullable ModDescriptor owner(Class<?> type) {
        SourceScan scan = source(type);
        return scan == null || scan.source().origin() == Source.Origin.GAME ? null : owner(scan);
    }

    /**
     * The first mod the source declares, or null when it declares none.
     */
    public @Nullable ModDescriptor owner(@Nullable SourceScan scan) {
        List<ModDescriptor> declared = scan == null ? List.of() : mods.of(scan.source());
        return declared.isEmpty() ? null : declared.getFirst();
    }

    /**
     * The source's files, opened once and held for the run, since its classes load until the game exits. Nobody outside
     * the index can close them.
     */
    public SourceFiles files(SourceScan scan) {
        return files.computeIfAbsent(scan.source(), source -> {
            try {
                return SourceFiles.open(source.paths());
            } catch (IOException e) {
                throw new UncheckedIOException("Could not open " + source, e);
            }
        });
    }

    /**
     * A class's header as it loads before any transformer, binary patches applied, by internal name.
     *
     * @return null when no source holds the class, or it could not be read
     */
    public ClassInfo.@Nullable Header header(String className) {
        long found = findClass(className);
        return found < 0 ? null : code(found).header((int) found);
    }

    /**
     * Whether {@link #info} holds every part {@link ClassInfo#shape} records for the class, which an index built
     * without {@link IndexPart#MEMBERS} or {@link IndexPart#NEST} leaves out.
     */
    public boolean holdsShape(String className) {
        long found = findClass(className);
        return found >= 0 && code(found).parts().containsAll(SHAPE);
    }

    /**
     * Whether the class carries {@code annotationDescriptor} on itself, a member, a parameter, a record component or a
     * type use, as recorded before any transformer with binary patches applied.
     *
     * @return null when no source holds the class, it could not be read, or the index lacks annotation data for it
     */
    public @Nullable Boolean hasAnnotation(String className, String annotationDescriptor) {
        long found = findClass(className);
        if (found < 0) {
            return null;
        }
        CodeIndex code = code(found);
        int at = (int) found;
        return !code.parts().containsAll(ANNOTATED) || !code.isRead(at)
                ? null
                : code.hasAnnotation(at, annotationDescriptor);
    }

    /**
     * A class as the code index recorded it before any transformer, binary patches applied, by internal name.
     *
     * @return null when no source holds the class, or it could not be read
     */
    public @Nullable ClassInfo info(String className) {
        long found = findClass(className);
        return found < 0 ? null : code(found).info((int) found);
    }

    /**
     * Finds where the annotation is, in every source and without loading a class. {@link AnnotationQuery} narrows it.
     */
    public AnnotationQuery annotated(Class<? extends Annotation> type) {
        return annotated(type.getName());
    }

    /**
     * @param type the annotation type's binary or internal name, for one that may be missing
     */
    public AnnotationQuery annotated(String type) {
        return new AnnotationQuery(this, descriptor(type));
    }

    /**
     * Finds classes in every source without loading one. {@link ClassQuery} narrows it.
     */
    public ClassQuery classes() {
        return new ClassQuery(this);
    }

    /**
     * The annotation with the default of every element it doesn't set, as reflection would answer. The defaults come from
     * the annotation type's class, so one no source holds, such as a JDK annotation, stays as it is.
     */
    public ClassInfo.Annotation complete(ClassInfo.Annotation annotation) {
        String descriptor = annotation.descriptor();
        ClassInfo type = info(descriptor.substring(1, descriptor.length() - 1));
        if (type == null) {
            return annotation;
        }
        Map<String, Object> values = new LinkedHashMap<>(annotation.values());
        for (ClassInfo.Member element : type.methods()) {
            if (element.constant() != null) {
                values.putIfAbsent(element.name(), element.constant());
            }
        }
        return new ClassInfo.Annotation(descriptor, annotation.visible(), Collections.unmodifiableMap(values));
    }

    /**
     * What the class's code uses, by internal name, see {@link #uses(SourceScan)}.
     *
     * @return null when no source holds the class
     */
    public @Nullable ClassUses uses(String className) {
        long found = findClass(className);
        return found < 0 ? null : uses(held.get((int) (found >>> 32))).uses((int) found);
    }

    /**
     * The source's classes with what their code uses, for {@link CodeIndex#uses(int)}, {@link CodeIndex#referencing},
     * {@link CodeIndex#using} and {@link CodeIndex#mentioning}. Class indices are the same as in
     * {@link SourceScan#code()}.
     * <p>
     * The scan leaves these parts out unless a reader or {@code cleanroom.bedrock.index} asks for them. The first call
     * reads the source's classes again, and the result is kept while memory allows.
     */
    CodeIndex uses(SourceScan source) {
        for (Held held : held) {
            if (held.scan.source().equals(source.source())) {
                return uses(held);
            }
        }
        throw new IllegalArgumentException(source.source() + " is not in the index");
    }

    CodeIndex uses(Held held) {
        if (held.code.parts().containsAll(IndexPart.USES)) {
            return held.code;
        }
        CodeIndex[] out = new CodeIndex[1];
        uses.compute(held.place, (_, kept) -> {
            out[0] = kept == null ? null : kept.get();
            if (out[0] != null) {
                return kept;
            }
            try (Content.Opened content = new Content.Opened(held.scan, patches)) {
                out[0] = held.place == sources.size()
                        ? CodeIndex.of(IndexPart.USES, patches.addedClasses().asMap())
                        : CodeIndex.read(content, IndexPart.USES, List.of());
            } catch (IOException e) {
                throw new UncheckedIOException("Could not read the classes of " + held.scan.source(), e);
            }
            return new SoftReference<>(out[0]);
        });
        return out[0];
    }

    /**
     * Ties the index to the loader its classes load through and to the names they load under.
     *
     * @param stored from the internal name a class loads under to the one its source holds it under
     * @param named  the inverse of {@code stored}
     */
    public void game(ClassLoader loader, UnaryOperator<String> stored, UnaryOperator<String> named) {
        game = new Game(loader, stored, named);
    }

    /**
     * @return one list per {@link ModDescriptor.PrimerOrder.Stage}, each in start order
     */
    public List<List<DeclaredPrimer>> primers() {
        return primers;
    }

    /**
     * Every mod the sources declare, in load order, known before any mod class loads.
     */
    public DeclaredMods mods() {
        return mods;
    }

    /**
     * How many classes can load, each counted once.
     */
    public int size() {
        return holders.size();
    }

    /**
     * Whether the game runs on MCP names. Production ships {@code World} obfuscated, and a dev workspace doesn't.
     */
    public boolean deobfuscated() {
        return deobfuscated;
    }

    /**
     * Whether this is a dev workspace, whose classpath holds a project's compiled classes as directories.
     * Launchers only put jars on the classpath.
     */
    public boolean development() {
        return development;
    }

    /**
     * Null in a dev workspace, or when no game source holds them.
     */
    public @Nullable BinPatches patches() {
        return patches;
    }

    /**
     * The game loader's parent.
     */
    public ScanLoader scanLoader() {
        return scanLoader;
    }

    /**
     * Resolves {@code internal} from a runtime name to the stored name in its source.
     */
    public String stored(String internal) {
        Game game = this.game;
        return game == null ? internal : game.stored.apply(internal);
    }

    /**
     * Resolves {@code stored} from a stored source name to its runtime name.
     */
    String named(String stored) {
        Game game = this.game;
        return game == null ? stored : game.named.apply(stored);
    }

    /**
     * Reads what the code of several sources uses at once, so {@link #uses(Held)} finds it.
     */
    void readUses(List<Held> wanted) {
        List<Held> missing = wanted.stream()
                .filter(held -> !held.code.parts().containsAll(IndexPart.USES))
                .filter(held -> {
                    SoftReference<CodeIndex> kept = uses.get(held.place);
                    return kept == null || kept.get() == null;
                })
                .toList();
        if (missing.size() < 2 || Parallelism.serial()) {
            return;
        }
        try (ExecutorService pool = Parallelism.pool("cleanroom-bedrock-uses", Math.min(missing.size(),
                        Parallelism.threads()))) {
            missing.stream()
                    .map(held -> pool.submit(() -> uses(held)))
                    .toList()
                    .forEach(task -> Parallelism.join(task, "Could not read what the sources' classes use"));
        }
    }

    /**
     * Every source, and the patches' holder again for the classes only the patches add.
     */
    List<Held> held() {
        return held;
    }

    /**
     * Whether the class at {@code at} is the copy that loads.
     */
    boolean loads(Held held, int at, String stored) {
        return holders.find(stored) == ((long) held.place << 32 | at);
    }

    /**
     * @param sideOnly a {@code @SideOnly}, or null without one
     */
    boolean loadsHere(ClassInfo.@Nullable Annotation sideOnly) {
        String side = sideOnly == null ? null : sideOnly.constant("value");
        return side == null || side.equals(client ? "CLIENT" : "SERVER");
    }

    /**
     * The classes below {@code type}, by {@link Held#place}. Links run through the copies that load.
     */
    List<BitSet> subtypes(String type, boolean indirect) {
        List<BitSet> out = held.stream().map(held -> new BitSet(held.code.classes().size())).toList();
        String root = type.replace('.', '/');
        ObjSet<String> types = ObjSet.of(root);
        while (!types.isEmpty()) {
            ObjSet<String> names = ObjSet.create();
            types.forEach(name -> {
                names.add(name);
                names.add(stored(name));
            });
            ObjSet<String> next = ObjSet.create();
            CodeIndex resolved = null;
            IntSet wanted = null;
            for (Held held : held) {
                if (resolved == null || !held.code.sharesNames(resolved)) {
                    resolved = held.code;
                    wanted = resolved.nameIds(names.asSet());
                }
                BitSet known = out.get(held.place);
                BitSet found = held.code.extending(wanted);
                found.andNot(known);
                known.or(found);
                found.stream().forEach(at -> {
                    String stored = held.code.classes().get(at);
                    if (indirect && loads(held, at, stored)) {
                        next.add(named(stored));
                    }
                });
            }
            types = next;
        }
        return out;
    }

    ClassLoader gameLoader() {
        Game game = this.game;
        if (game == null) {
            throw new IllegalStateException("No class of the index loads before the game loader exists");
        }
        return game.loader;
    }

    private long findClass(String className) {
        long found = holders.find(className);
        if (found >= 0) {
            return found;
        }
        String mapped = stored(className);
        return mapped.equals(className) ? -1 : holders.find(mapped);
    }

    /**
     * The code index of the source {@link Holders#find} found, whose classes are in the source's order.
     */
    private CodeIndex code(long found) {
        return held.get((int) (found >>> 32)).code;
    }

    /**
     * One source's classes, or the ones only the binary patches add.
     *
     * @param place the source's place in {@link #sources}, or the one past them for the patches
     */
    record Held(int place, SourceScan scan, CodeIndex code) { }

    private record Game(ClassLoader loader, UnaryOperator<String> stored, UnaryOperator<String> named) { }

    /**
     * Which source each class loads from, kept as the source's place and the class's place in that source's pool, so
     * no class name is held twice.
     */
    static final class Holders {

        private final List<NamePool> pools;
        private final int[] hashes;
        /**
         * The source's place + 1, 0 for an empty slot
         */
        private final int[] holders;
        private final int[] ids;

        private int size;

        /**
         * @param pools each source's classes, by place
         */
        Holders(List<NamePool> pools) {
            this.pools = pools;
            int capacity = pools.stream().mapToInt(NamePool::size).sum();
            int length = Integer.highestOneBit(Math.max(2, capacity + capacity / 2) - 1) << 1;
            this.hashes = new int[length];
            this.holders = new int[length];
            this.ids = new int[length];
        }

        private static int mix(int hash) {
            return hash ^ hash >>> 16;
        }

        int size() {
            return size;
        }

        /**
         * @return the place of the source that already holds {@code name}, or -1 once it is put
         */
        int putIfAbsent(String name, int source, int id) {
            int hash = name.hashCode();
            int mask = holders.length - 1;
            int slot = mix(hash) & mask;
            for (; holders[slot] != 0; slot = slot + 1 & mask) {
                if (hashes[slot] == hash && holds(slot, name)) {
                    return holders[slot] - 1;
                }
            }
            hashes[slot] = hash;
            holders[slot] = source + 1;
            ids[slot] = id;
            size++;
            return -1;
        }

        /**
         * @return the place of the source holding {@code name}, or -1
         */
        int get(String name) {
            long found = find(name);
            return found < 0 ? -1 : (int) (found >>> 32);
        }

        /**
         * @return the holding source's place over the class's place in that source's pool, or -1
         */
        long find(String name) {
            int hash = name.hashCode();
            int mask = holders.length - 1;
            for (int slot = mix(hash) & mask; holders[slot] != 0; slot = slot + 1 & mask) {
                if (hashes[slot] == hash && holds(slot, name)) {
                    return (long) (holders[slot] - 1) << 32 | ids[slot];
                }
            }
            return -1;
        }

        private boolean holds(int slot, String name) {
            return pools.get(holders[slot] - 1).matches(ids[slot], name);
        }

    }

}
