/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata.client;

import com.cleanroommc.cleanroom.strata.source.AssetPacks;
import com.cleanroommc.cleanroom.strata.source.AssetPacks.AssetPack;
import com.cleanroommc.cleanroom.strata.source.Strata;
import com.cleanroommc.cleanroom.strata.source.Stratum;
import com.cleanroommc.cleanroom.strata.source.StratumIndex;
import zone.rong.imaginebreaker.Index;
import zone.rong.imaginebreaker.api.ImagineBreaker;

import com.google.gson.JsonDeserializationContext;
import com.google.gson.JsonElement;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.FallbackResourceManager;
import net.minecraft.client.resources.FileResourcePack;
import net.minecraft.client.resources.FolderResourcePack;
import net.minecraft.client.resources.IResource;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.client.resources.IResourcePack;
import net.minecraft.client.resources.LegacyV2Adapter;
import net.minecraft.client.resources.SimpleReloadableResourceManager;
import net.minecraft.client.resources.data.IMetadataSection;
import net.minecraft.client.resources.data.IMetadataSectionSerializer;
import net.minecraft.client.resources.data.MetadataSerializer;
import net.minecraft.util.ResourceLocation;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static com.cleanroommc.cleanroom.strata.StrataFixture.folder;
import static com.cleanroommc.cleanroom.strata.StrataFixture.zip;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIOException;

/**
 * Lookups must match vanilla's over the same packs, whatever mods do to its lists.
 */
@Timeout(60)
class StrataResourceManagerTest {

    private static final ResourceLocation X = new ResourceLocation("alpha", "textures/x.png");
    private static final ResourceLocation Y = new ResourceLocation("alpha", "textures/y.png");
    private static final String Y_FILE = "assets/alpha/textures/y.png";
    private static final Map<String, String> LOW = Map.of("assets/alpha/textures/x.png", "low x",
            "assets/alpha/textures/x.png.mcmeta", "{\"test\":{\"v\":\"low\"}}", Y_FILE, "low y",
            "assets/minecraft/textures/shared.png", "low shared");
    private static final Map<String, String> FOLDER = Map.of("assets/alpha/textures/x.png", "folder x",
            "assets/alpha/textures/y.png.mcmeta", "{\"test\":{\"v\":\"folder\"}}", "assets/beta/sounds.json", "{}");
    private static final Map<String, String> HIGH = Map.of(Y_FILE, "high y", "assets/minecraft/textures/shared.png",
            "high shared");

    private final MetadataSerializer serializer = new MetadataSerializer();
    private final Map<String, FallbackResourceManager> vanilla = new ConcurrentHashMap<>();
    private final StrataResourceManager strata = new StrataResourceManager(vanilla, serializer);

    @TempDir Path dir;

    private FileResourcePack low;
    private FolderResourcePack folder;
    private FileResourcePack high;

    @SuppressWarnings("unchecked")
    private static List<IResourcePack> packs(Map<String, FallbackResourceManager> domains, String domain) {
        return (List<IResourcePack>) Index.get()
                .get(domains.get(domain), Index.get().declaredField(FallbackResourceManager.class, "resourcePacks"));
    }

    private static boolean open(StratumIndex files) throws IOException {
        try {
            files.borrow().close();
            return true;
        } catch (IllegalStateException e) {
            return false;
        }
    }

    private static String view(IResource resource) throws IOException {
        try (resource) {
            Raw metadata = resource.getMetadata("test");
            return resource.getResourcePackName() + "=" + new String(resource.getInputStream().readAllBytes(), UTF_8)
                    + (metadata == null ? "" : metadata.json());
        }
    }

    /**
     * The resource on top, then every one of them from the bottom up, or what the lookup threw.
     */
    private static List<String> view(IResourceManager manager, ResourceLocation location) {
        List<String> out = new ArrayList<>();
        try {
            out.add(view(manager.getResource(location)));
            for (IResource resource : manager.getAllResources(location)) {
                out.add(view(resource));
            }
        } catch (IOException e) {
            out.add(e.getClass().getSimpleName());
        }
        return out;
    }

    private static Strata assets() {
        return new Strata(AssetPacks.ASSETS.capture().get());
    }

    /**
     * Runs {@code edits} here while three workers repeat {@code lookup}, and fails with whatever either throws.
     */
    private static void whileLookingUp(Callable<?> lookup, Callable<?> edits) throws Exception {
        AtomicBoolean done = new AtomicBoolean();
        CountDownLatch looking = new CountDownLatch(3);
        try (ExecutorService workers = Executors.newFixedThreadPool(3)) {
            List<Future<?>> lookups = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                lookups.add(workers.submit(() -> {
                    looking.countDown();
                    while (!done.get()) {
                        lookup.call();
                    }
                    return null;
                }));
            }
            try {
                looking.await();
                edits.call();
            } finally {
                done.set(true);
            }
            for (Future<?> worker : lookups) {
                worker.get();
            }
        }
    }

    @BeforeEach
    void start() throws IOException {
        serializer.registerMetadataSectionType(new IMetadataSectionSerializer<Raw>() {

                    @Override
                    public String getSectionName() {
                        return "test";
                    }

                    @Override
                    public Raw deserialize(JsonElement json, Type type, JsonDeserializationContext context) {
                        return new Raw(json.toString());
                    }

                },
                Raw.class);
        low = new FileResourcePack(zip(dir.resolve("low.zip"), LOW).toFile());
        folder = new FolderResourcePack(folder(dir.resolve("folder"), FOLDER).toFile());
        high = new FileResourcePack(zip(dir.resolve("high.zip"), HIGH).toFile());
    }

    @AfterEach
    void end() {
        reload();
        AssetPacks.update(List.of(), null);
    }

    @Test
    void lookupsMatchVanillasAndKnowWhichPacksTheyCannotList() throws IOException {
        IResourcePack legacy = new LegacyV2Adapter(new FileResourcePack(zip(dir.resolve("legacy.zip"), Map.of(
                                "assets/alpha/lang/en_US.lang", "legacy lang", "assets/alpha/lang/en_us.lang",
                                "unreachable")).toFile()));
        // One jar twice, as mods sometimes give it
        reload(high, low, folder, legacy, high, new Foreign("foreign", "alpha/textures/x.png"));
        assertMatchesVanilla();
        assertThat(view(strata, new ResourceLocation("alpha", "lang/en_us.lang")))
                .first()
                .isEqualTo("legacy.zip=legacy lang");
        assertThat(strata.assetPacks())
                .extracting(AssetPack::name)
                .containsExactly("low.zip", "folder", "legacy.zip", "high.zip");
        assertThatIOException()
                .isThrownBy(() -> strata.getResource(new ResourceLocation("alpha", "../textures/x.png")))
                .withMessageContaining("Invalid relative path");

        assertThat(strata.foreignDomains()).containsExactly("alpha");
        assertThat(strata.foreignHolds(X)).isTrue();
        assertThat(strata.foreignHolds(Y)).isFalse();
    }

    @Test
    void aSubclassIsListedUnlessItChangesHowFilesAreRead() {
        IResourcePack renamed = new FolderResourcePack(dir.resolve("folder").toFile()) {

            @Override
            public String getPackName() {
                return "renamed";
            }

        };
        reload(renamed);
        assertThat(strata.foreignDomains()).isEmpty();
        assertThat(view(strata, X)).first().isEqualTo("renamed=folder x");
        IResourcePack rerouted = new FolderResourcePack(dir.resolve("folder").toFile()) {

            @Override
            protected InputStream getInputStreamByName(String name) throws IOException {
                return super.getInputStreamByName(name);
            }

        };
        reload(rerouted);
        assertThat(strata.foreignDomains()).containsExactlyInAnyOrder("alpha", "beta");
    }

    @Test
    void namespaceFoldersInTheGameDirectorySitBelowAndAboveTheOtherPacks() throws IOException {
        folder(dir, Map.of("resources/pack.mcmeta", "{}", "resources/alpha/textures/z.png", "resources z",
                        "resources/alpha/textures/y.png", "resources y", "oresources/alpha/textures/y.png",
                        "overriding y"));
        List<IResourcePack> packs = new ArrayList<>(List.of(low, folder));
        NamespaceFolderPack.addTo(packs, 1, dir.toFile());
        reload(packs.toArray(IResourcePack[]::new));
        assertThat(strata.assetPacks())
                .extracting(AssetPack::name)
                .containsExactly("low.zip", "resources", "folder", "oresources");
        assertMatchesVanilla("folders", X, Y, new ResourceLocation("alpha", "textures/z.png"));

        // A mod's own pack on the same folder, which the folder pack already serves
        strata.add(new FolderResourcePack(dir.resolve("resources").toFile()) {

                    @Override
                    protected InputStream getInputStreamByName(String name) throws IOException {
                        return super.getInputStreamByName(name.replace("assets/", ""));
                    }

                },
                Set.of("alpha"));
        assertThat(strata.foreignDomains()).isEmpty();
    }

    @Test
    void aDirectoryAnswersForListedPacksAndMayHoldAnythingInOthers() {
        reload(low);
        assertThat(strata.hasUnder("alpha", "textures/")).isTrue();
        assertThat(strata.hasUnder("alpha", "armatures/")).isFalse();
        assertThat(strata.hasUnder("gamma", "textures/")).isFalse();
        add(new Foreign("runtime"));
        assertThat(strata.hasUnder("alpha", "armatures/")).isTrue();
    }

    /**
     * Mods write to vanilla's lists by reflection.
     */
    @Test
    void everyEditOfVanillasListsShowsInTheNextLookup() {
        reload(low, folder);
        ResourceLocation shared = new ResourceLocation("textures/shared.png");
        ResourceLocation made = new ResourceLocation("made", "textures/x.png");
        List<IResourcePack> alpha = packs(vanilla, "alpha");
        Foreign foreign = new Foreign("foreign", "alpha/textures/x.png", "made/textures/x.png");
        Foreign other = new Foreign("other", "alpha/textures/x.png");
        List<IResourcePack> replaced = new ArrayList<>();
        List<Runnable> edits = List.of(() -> alpha.add(alpha.indexOf(folder), foreign), () -> alpha.add(high),
                () -> alpha.set(alpha.indexOf(foreign), other), () -> alpha.remove(folder),
                // A pack added outside a reload keeps what mods changed before it
                () -> add(folder),
                // Out and back on top between two lookups
                () -> {
                    alpha.remove(low);
                    alpha.add(low);
                },
                () -> packs(vanilla, "minecraft").clear(), () -> packs(vanilla, "minecraft").add(high),
                () -> vanilla
                        .computeIfAbsent("made", _ -> new FallbackResourceManager(serializer))
                        .addResourcePack(foreign),
                () -> {
                    replaced.addAll(alpha);
                    Index.get()
                            .set(vanilla.get("alpha"), Index.get()
                                            .declaredField(FallbackResourceManager.class, "resourcePacks"),
                                    replaced);
                    replaced.add(foreign);
                },
                () -> replaced.addFirst(replaced.removeLast()), () -> vanilla.put("alpha",
                        new FallbackResourceManager(serializer)),
                () -> packs(vanilla, "alpha").add(other));
        for (int i = 0; i < edits.size(); i++) {
            long published = strata.published();
            edits.get(i).run();
            assertMatchesVanilla("edit " + i, X, Y, shared, made);
            assertThat(strata.published()).as("edit " + i).isGreaterThan(published);
        }
        long published = strata.published();
        assertMatchesVanilla("no edit", X, Y, shared, made);
        assertThat(strata.published()).isEqualTo(published);
        reload(low);
        assertMatchesVanilla("reload", X, Y, shared, made);
    }

    /**
     * Mods may use any method of {@code List}, or a view of it.
     */
    @Test
    void theListVanillaHoldsActsAsAnArrayListAndNeverChangesAHeldSnapshot() {
        IResourcePack[] packs = IntStream.range(0, 8)
                .mapToObj(i -> new Foreign("pack" + i))
                .toArray(IResourcePack[]::new);
        Comparator<IResourcePack> byName = Comparator.comparing(IResourcePack::getPackName);
        List<Consumer<List<IResourcePack>>> edits = List.of(list -> list.add(packs[0]), list -> list.add(0, packs[1]),
                list -> list.addAll(List.of(packs[2], packs[3])), list -> list.addAll(1, List.of(packs[4], packs[5])),
                list -> list.addFirst(packs[6]), list -> list.addLast(packs[7]), list -> list.set(2, packs[0]),
                list -> list.sort(byName.reversed()), Collections::reverse, list -> list.sort(byName),
                list -> list.remove(1), list -> list.remove(packs[7]), list -> list.subList(1, 3).set(0, packs[7]),
                list -> list.subList(1, 3).removeIf(pack -> pack == packs[7]), list -> list.reversed().add(packs[1]),
                List::removeFirst, List::removeLast,
                list -> {
                    Iterator<IResourcePack> iterator = list.iterator();
                    iterator.next();
                    iterator.remove();
                },
                list -> list.addAll(List.of(packs)), list -> list.listIterator(1).add(packs[3]),
                list -> list.removeAll(Set.of(packs[3], packs[4])), list -> list.retainAll(Set.of(packs[0], packs[1])),
                list -> list.replaceAll(_ -> packs[5]), List::clear);
        DomainPacks domain = new DomainPacks();
        List<IResourcePack> reference = new ArrayList<>();
        for (int i = 0; i < edits.size(); i++) {
            IResourcePack[] before = DomainPacks.snapshot(domain);
            List<IResourcePack> held = List.of(before);
            edits.get(i).accept(domain);
            edits.get(i).accept(reference);
            assertThat(DomainPacks.snapshot(domain))
                    .as("edit " + i)
                    .isNotSameAs(before)
                    .containsExactlyElementsOf(reference);
            assertThat(domain).as("edit " + i).isEqualTo(reference);
            assertThat(before).as("edit " + i).containsExactlyElementsOf(held);
        }
        assertThatExceptionOfType(IndexOutOfBoundsException.class).isThrownBy(() -> domain.add(1, packs[0]));
    }

    @Test
    void anOpenResourceKeepsItsPackAcrossReloads() throws IOException {
        reload(low);
        StratumIndex owner = files("low.zip");
        IResource resource = strata.getResource(Y);
        reload();
        assertThat(resource.getInputStream().readAllBytes()).asString(UTF_8).isEqualTo("low y");
        assertThat(open(owner)).isTrue();
        resource.close();
        assertThatIOException().isThrownBy(() -> resource.getInputStream().read());
        assertThat(open(owner)).isFalse();
    }

    @Test
    void aDroppedResourceReleasesItsPackOnceCollected() throws Exception {
        reload(low);
        StratumIndex owner = files("low.zip");
        strata.getResource(Y);
        reload();
        for (int i = 0; i < 100 && open(owner); i++) {
            System.gc();
            Thread.sleep(20);
        }
        assertThat(open(owner)).isFalse();
    }

    @Test
    void aLookupInFlightKeepsItsPacksOpen() throws Exception {
        CountDownLatch checking = new CountDownLatch(1);
        CountDownLatch reloaded = new CountDownLatch(1);
        reload(low, new Foreign("pause") {

            @Override
            public boolean resourceExists(ResourceLocation location) {
                checking.countDown();
                try {
                    return !reloaded.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
            }

        });
        StratumIndex owner = files("low.zip");
        try (ExecutorService worker = Executors.newSingleThreadExecutor()) {
            Future<String> lookup = worker.submit(() -> view(strata.getResource(Y)));
            assertThat(checking.await(5, TimeUnit.SECONDS)).isTrue();
            reload();
            reloaded.countDown();
            assertThat(lookup.get(5, TimeUnit.SECONDS)).isEqualTo("low.zip=low y");
        }
        assertThat(open(owner)).isFalse();
    }

    @Test
    void anAssetsSnapshotKeepsItsPacksAcrossReloads() throws IOException {
        strata.begin();
        add(low);
        strata.publish(true);
        StratumIndex owner = files("low.zip");
        try (Strata before = assets()) {
            strata.begin();
            add(high);
            strata.publish(true);
            assertThat(before.layers().getLast().source().read(Y_FILE)).asString(UTF_8).isEqualTo("low y");
            try (Strata after = assets()) {
                assertThat(after.layers()).extracting(Stratum::name).contains("high.zip").doesNotContain("low.zip");
            }
        }
        assertThat(open(owner)).isFalse();
    }

    @Test
    void aPackThatFailsToOpenIsAskedFileByFile() throws IOException {
        Path broken = Files.writeString(dir.resolve("broken.zip"), "no archive");
        reload(low, new FileResourcePack(broken.toFile()) {

            @Override
            public Set<String> getResourceDomains() {
                return Set.of("alpha");
            }

            @Override
            public String getPackName() {
                return "broken";
            }

        });
        assertThat(strata.assetPacks()).extracting(AssetPack::name).containsExactly("low.zip");
        assertThat(strata.foreignDomains()).containsExactly("alpha");
    }

    /**
     * Model workers look resources up while a mod edits the list on the client thread, which has to see its own edit.
     */
    @Test
    void everyEditShowsWhileOtherThreadsLookUp() throws Exception {
        IResourcePack base = new Foreign("base", "alpha/textures/x.png");
        List<IResourcePack> mods = IntStream.range(0, 24)
                .<IResourcePack>mapToObj(i -> new Foreign("mod" + i, "alpha/textures/x.png"))
                .toList();
        reload(base);
        List<IResourcePack> packs = packs(vanilla, "alpha");
        Random random = new Random(29);
        whileLookingUp(() -> {
            strata.published();
            assertThat(strata.has(X)).isTrue();
            for (IResource resource : strata.getAllResources(X)) {
                resource.close();
            }
            return null;
        }, () -> {
            for (int i = 0; i < 20_000; i++) {
                IResourcePack mod = mods.get(random.nextInt(mods.size()));
                int at = random.nextInt(packs.size());
                switch (random.nextInt(5)) {
                    case 0 -> packs.add(at, mod);
                    case 1 -> packs.addAll(mods.subList(0, 4));
                    case 2 -> packs.set(at, packs.get(at) == base ? base : mod);
                    case 3 -> packs.removeIf(pack -> pack == mod);
                    default -> packs.subList(packs.indexOf(base) + 1, packs.size()).clear();
                }
                List<String> names = new ArrayList<>();
                for (IResource resource : strata.getAllResources(X)) {
                    names.add(resource.getResourcePackName());
                    resource.close();
                }
                assertThat(names).as("edit " + i).isEqualTo(packs.stream().map(IResourcePack::getPackName).toList());
            }
            return null;
        });
    }

    @Test
    void aPackAddedDuringALookupIsNeverMissedAfterwards() throws Exception {
        IResourcePack armatures = new FolderResourcePack(folder(dir.resolve("mod"), Map.of(
                                "assets/alpha/armatures/x.json", "{}")).toFile());
        for (int round = 0; round < 200; round++) {
            reload(low);
            assertThat(strata.hasUnder("alpha", "armatures/")).isFalse();
            whileLookingUp(() -> strata.hasUnder("alpha", "armatures/"), () -> {
                add(armatures);
                return null;
            });
            assertThat(strata.hasUnder("alpha", "armatures/")).as("round " + round).isTrue();
        }
    }

    @Test
    void lookupsNeverFailWhileVanillasManagerReloads() throws Exception {
        ImagineBreaker breaker = Index.get();
        Field game = breaker.declaredField(Minecraft.class, "instance");
        Object before = breaker.get(null, game);
        breaker.set(null, game, breaker.allocate(Minecraft.class));
        try {
            Set<String> namespaces = IntStream.range(0, 200).mapToObj(i -> "mod" + i).collect(Collectors.toSet());
            namespaces.add("alpha");
            IResourcePack mods = new Foreign("mods", "alpha/textures/x.png") {

                @Override
                public Set<String> getResourceDomains() {
                    return namespaces;
                }

            };
            SimpleReloadableResourceManager manager = new SimpleReloadableResourceManager(serializer);
            manager.reloadResources(List.of(low, mods));
            whileLookingUp(() -> {
                assertThat(manager.strata().foreignDomains()).contains("alpha");
                assertThat(view(manager.getResource(Y))).isEqualTo("low.zip=low y");
                return null;
            }, () -> {
                for (int i = 0; i < 1_000; i++) {
                    boolean modsOnTop = i % 2 == 0;
                    manager.reloadResources(modsOnTop ? List.of(low, mods) : List.of(mods, low));
                    assertThat(view(manager, X).getFirst()).startsWith(modsOnTop ? "mods=" : "low.zip=");
                }
                return null;
            });
            manager.reloadResources(List.of());
        } finally {
            breaker.set(null, game, before);
        }
    }

    /**
     * What {@code SimpleReloadableResourceManager} does.
     */
    private void reload(IResourcePack... packs) {
        vanilla.clear();
        strata.begin();
        for (IResourcePack pack : packs) {
            add(pack);
        }
        strata.publish(false);
    }

    private void add(IResourcePack pack) {
        for (String domain : pack.getResourceDomains()) {
            vanilla.computeIfAbsent(domain, _ -> new FallbackResourceManager(serializer)).addResourcePack(pack);
        }
        strata.add(pack, pack.getResourceDomains());
    }

    private StratumIndex files(String pack) {
        return strata.assetPacks()
                .stream()
                .filter(listed -> listed.name().equals(pack))
                .findFirst()
                .orElseThrow()
                .files();
    }

    private void assertMatchesVanilla(String edit, ResourceLocation... locations) {
        for (ResourceLocation location : locations) {
            List<String> expected = view(new Vanilla(vanilla), location);
            assertThat(view(strata, location)).as(edit + ", " + location).isEqualTo(expected);
            assertThat(strata.has(location)).as(edit + ", " + location).isEqualTo(expected.size() > 1);
        }
    }

    private void assertMatchesVanilla() {
        assertMatchesVanilla("", X, new ResourceLocation("alpha", "textures/x.png.mcmeta"), Y, new ResourceLocation(
                        "beta", "sounds.json"),
                new ResourceLocation("textures/shared.png"), new ResourceLocation("alpha", "lang/en_us.lang"),
                new ResourceLocation("alpha", "textures/missing.png"), new ResourceLocation("gamma", "textures/x.png"));
    }

    public record Raw(String json) implements IMetadataSection { }

    /**
     * Vanilla's lookups over the same managers.
     */
    private record Vanilla(Map<String, FallbackResourceManager> domains) implements IResourceManager {

        @Override
        public Set<String> getResourceDomains() {
            return domains.keySet();
        }

        @Override
        public IResource getResource(ResourceLocation location) throws IOException {
            return domain(location).getResource(location);
        }

        @Override
        public List<IResource> getAllResources(ResourceLocation location) throws IOException {
            return domain(location).getAllResources(location);
        }

        private FallbackResourceManager domain(ResourceLocation location) throws IOException {
            FallbackResourceManager manager = domains.get(location.getNamespace());
            if (manager == null) {
                throw new FileNotFoundException(location.toString());
            }
            return manager;
        }

    }

    /**
     * A pack type Strata can't list, so it is asked as vanilla asks it. Each file holds the pack's name.
     */
    private static class Foreign implements IResourcePack {

        private final String name;
        private final Set<String> files;

        Foreign(String name, String... files) {
            this.name = name;
            this.files = Set.of(files);
        }

        @Override
        public InputStream getInputStream(ResourceLocation location) throws IOException {
            if (!files.contains(location.getNamespace() + '/' + location.getPath())) {
                throw new FileNotFoundException(location.toString());
            }
            return new ByteArrayInputStream(name.getBytes(UTF_8));
        }

        @Override
        public boolean resourceExists(ResourceLocation location) {
            return files.contains(location.getNamespace() + '/' + location.getPath());
        }

        @Override
        public Set<String> getResourceDomains() {
            return Set.of("alpha");
        }

        @Override
        public <T extends IMetadataSection> T getPackMetadata(MetadataSerializer serializer, String section) {
            return null;
        }

        @Override
        public BufferedImage getPackImage() {
            return null;
        }

        @Override
        public String getPackName() {
            return name;
        }

    }

}
