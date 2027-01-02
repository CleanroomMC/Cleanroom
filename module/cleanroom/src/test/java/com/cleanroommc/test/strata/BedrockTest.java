/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.test.strata;

import com.cleanroommc.cleanroom.boot.GameLoader;
import com.cleanroommc.cleanroom.boot.args.LaunchContext;
import com.cleanroommc.cleanroom.boot.bedrock.Bedrock;
import com.cleanroommc.cleanroom.boot.bedrock.ClassInfo;
import com.cleanroommc.cleanroom.boot.bedrock.CodeIndex;
import com.cleanroommc.cleanroom.boot.bedrock.Content;
import com.cleanroommc.cleanroom.boot.bedrock.FacetType;
import com.cleanroommc.cleanroom.boot.bedrock.Facets;
import com.cleanroommc.cleanroom.boot.bedrock.IndexPart;
import com.cleanroommc.cleanroom.boot.bedrock.MavenArtifact;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor;
import com.cleanroommc.cleanroom.boot.bedrock.ScanReport;
import com.cleanroommc.cleanroom.boot.bedrock.Source;
import com.cleanroommc.cleanroom.boot.bedrock.SourceDigestService;
import com.cleanroommc.cleanroom.boot.bedrock.SourceIndex;
import com.cleanroommc.cleanroom.boot.bedrock.SourceScan;
import com.cleanroommc.cleanroom.boot.scala.provider.ScalaProvider;
import com.cleanroommc.cleanroom.marshal.Marshal;
import com.cleanroommc.cleanroom.marshal.Marshals;
import com.cleanroommc.test.TestZips;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.lang.classfile.Annotation;
import java.lang.classfile.AnnotationElement;
import java.lang.classfile.AnnotationValue;
import java.lang.classfile.ClassBuilder;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.attribute.ConstantValueAttribute;
import java.lang.classfile.attribute.RuntimeInvisibleAnnotationsAttribute;
import java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static com.cleanroommc.test.TestZips.zip;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

public class BedrockTest {

    private static final String MOD = "Lnet/minecraftforge/fml/common/Mod;";
    private static final List<String> KEYS = List.of("cleanroom.bedrock.roots", "cleanroom.bedrock.depth",
            "cleanroom.bedrock.skip", "fml.skipContainedDeps", "cleanroom.bedrock.index");
    private static final String CACHE = "cleanroom.bedrock.cache";

    @TempDir Path dir;

    /**
     * A {@code @Mod} class with a field and a method carrying annotations of every value kind.
     */
    public static byte[] exampleMod() {
        return type("com/example/ExampleMod", builder -> builder
                        .withVersion(ClassFile.JAVA_8_VERSION, 0)
                        .withInterfaceSymbols(ClassDesc.of("java.lang.Runnable"))
                        .with(RuntimeVisibleAnnotationsAttribute.of(Annotation.of(ClassDesc.ofDescriptor(MOD),
                                AnnotationElement.ofString("modid", "example"), AnnotationElement.ofString("name",
                                        "Example"),
                                AnnotationElement.ofString("version", "1.0"), AnnotationElement.ofString("dependencies",
                                        "required-after:forge@[14,);after:jei"))))
                        .withField("count", ConstantDescs.CD_int,
                                field -> field
                                        .withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC | ClassFile.ACC_FINAL)
                                        .with(ConstantValueAttribute.of(7))
                                        .with(RuntimeInvisibleAnnotationsAttribute.of(Annotation.of(
                                                ClassDesc.of("com.example.Config"), AnnotationElement.of("ints",
                                                        AnnotationValue.ofArray(AnnotationValue.ofInt(1),
                                                                AnnotationValue.ofInt(2))),
                                                AnnotationElement.of("side", AnnotationValue.ofEnum(
                                                                ClassDesc.of("com.example.Side"), "CLIENT")),
                                                AnnotationElement.of("type",
                                                        AnnotationValue.ofClass(ConstantDescs.CD_String)),
                                                AnnotationElement.of("nested",
                                                        AnnotationValue.ofAnnotation(Annotation.of(
                                                                ClassDesc.of("com.example.Nested"),
                                                                AnnotationElement.ofBoolean("flag", true)))),
                                                AnnotationElement.of("names",
                                                        AnnotationValue.ofArray(AnnotationValue.ofString("a"))),
                                                AnnotationElement.of("empty", AnnotationValue.ofArray())))))
                        .withMethod("run", MethodTypeDesc.of(ConstantDescs.CD_void), ClassFile.ACC_PUBLIC,
                                method -> method
                                        .withCode(CodeBuilder::return_)
                                        .with(RuntimeVisibleAnnotationsAttribute.of(Annotation.of(
                                                ClassDesc.of("com.example.Handler"))))));
    }

    public static LaunchContext launch(Path gameDir, String... args) {
        return LaunchContext.parse(Stream.concat(Stream.of("--gameDir", gameDir.toString()), Stream.of(args))
                        .toArray(String[]::new));
    }

    /**
     * @return a loader of the game jar and the mods in {@code dir}, with no class left to the parent
     */
    public static GameLoader loader(Path dir, Path game) {
        return new GameLoader(Bedrock.scan(launch(dir), List.of(game), ScalaProvider::provide), dir, Set.of(),
                BedrockTest.class.getClassLoader(), _ -> false);
    }

    /**
     * Where Bedrock extracts a nested jar, under its SHA-256.
     */
    public static Path extracted(String file, byte[] jar) throws NoSuchAlgorithmException {
        String sha256 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(jar));
        return Path.of(System.getProperty("cleanroom.cache.root.global"), "bedrock/nested", sha256, file)
                .toAbsolutePath()
                .normalize();
    }

    /**
     * Flips a byte of an entry's data in place, leaving the central directory, the size and the modification time alone.
     */
    public static void corrupt(Path jar, String entry) throws IOException {
        FileTime time = Files.getLastModifiedTime(jar);
        byte[] bytes = Files.readAllBytes(jar);
        byte[] name = entry.getBytes(UTF_8);
        for (int at = 0; at + 30 < bytes.length; at++) {
            if (bytes[at] == 'P'
                    && bytes[at + 1] == 'K'
                    && bytes[at + 2] == 3
                    && bytes[at + 3] == 4
                    && Arrays.equals(bytes, at + 30, at + 30 + name.length, name, 0, name.length)) {
                int extra = bytes[at + 28] & 0xFF | (bytes[at + 29] & 0xFF) << 8;
                int data = at + 30 + name.length + extra;
                for (int i = 0; i < 8; i++) {
                    bytes[data + i] ^= (byte) 0xFF;
                }
                Files.write(jar, bytes);
                Files.setLastModifiedTime(jar, time);
                return;
            }
        }
        throw new IllegalArgumentException(entry);
    }

    public static SourceScan scan(SourceIndex index, String name) {
        return index.sources()
                .stream()
                .filter(scan -> scan.source().path().getFileName().toString().equals(name))
                .findFirst()
                .orElseThrow();
    }

    private static byte[] type(String name, Consumer<ClassBuilder> body) {
        return ClassFile.of().build(ClassDesc.ofInternalName(name), body);
    }

    private static void assertSameIndex(SourceIndex actual, SourceIndex expected) {
        assertThat(actual.sources()).hasSameSizeAs(expected.sources());
        for (int i = 0; i < expected.sources().size(); i++) {
            SourceScan a = actual.sources().get(i);
            SourceScan e = expected.sources().get(i);
            assertThat(a.source()).isEqualTo(e.source());
            assertThat(a.resources()).isEqualTo(e.resources());
            assertThat(a.classes()).isEqualTo(e.classes());
            assertThat(a.manifest().asMap()).isEqualTo(e.manifest().asMap());
            assertThat(a.facet(Facets.FORGE_MOD)).isEqualTo(e.facet(Facets.FORGE_MOD));
            assertThat(a.facet(Facets.ASSETS)).isEqualTo(e.facet(Facets.ASSETS));
            assertThat(a.code().annotations()).isEqualTo(e.code().annotations());
            for (String name : e.classes()) {
                assertThat(a.code().info(name)).isEqualTo(e.code().info(name));
            }
        }
    }

    private static byte[] info(String id, String version) {
        return ("[{\"modid\": \"" + id + "\", \"name\": \"" + id + "\", \"version\": \"" + version
                + "\"}]").getBytes(UTF_8);
    }

    private static Path jar(Path path, String... entries) throws IOException {
        Files.createDirectories(path.getParent());
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(path))) {
            for (String entry : entries) {
                entry(out, entry, "");
            }
        }
        return path;
    }

    private static Path file(Path root, String name) throws IOException {
        Path path = root.resolve(name);
        Files.createDirectories(path.getParent());
        Files.writeString(path, "");
        return root;
    }

    private static void entry(ZipOutputStream out, String name, String content) throws IOException {
        out.putNextEntry(new ZipEntry(name));
        out.write(content.getBytes(UTF_8));
        out.closeEntry();
    }

    @AfterEach
    void clearProperties() {
        KEYS.forEach(System::clearProperty);
        System.setProperty(CACHE, "false");
    }

    @Test
    void locatesInPrecedenceAndNameOrder() throws IOException {
        Path game = jar(dir.resolve("libraries/game.jar"));
        Path onBoth = jar(dir.resolve("mods/a.jar"));
        jar(dir.resolve("mods/C.zip"));
        jar(dir.resolve("mods/b.jar"));
        jar(dir.resolve("mods/skipped.jar"));
        jar(dir.resolve("mods/nested/deep.jar"));
        Files.writeString(dir.resolve("mods/notes.txt"), "");
        jar(dir.resolve("mods/1.12.2/versioned.jar"));
        jar(dir.resolve("extra/argument.jar"));
        System.setProperty("cleanroom.bedrock.skip", "skipped.jar");

        SourceIndex index = Bedrock.scan(launch(dir, "--mods", "extra/argument.jar,extra/absent.jar"), List.of(game,
                        onBoth),
                ScalaProvider::provide);

        assertThat(index.sources())
                .extracting(scan -> dir.relativize(scan.source().path()).toString().replace(File.separatorChar, '/'))
                .containsExactly("libraries/game.jar", "mods/a.jar", "mods/b.jar", "mods/C.zip",
                        "mods/1.12.2/versioned.jar", "extra/argument.jar");
        assertThat(index.sources())
                .extracting(scan -> scan.source().origin())
                .containsExactly(Source.Origin.GAME, Source.Origin.GAME, Source.Origin.MOD, Source.Origin.MOD,
                        Source.Origin.MOD, Source.Origin.MOD);
    }

    @Test
    void followsLinkedModsFolders() throws IOException {
        Path store = dir.resolve("store");
        jar(store.resolve("mods/shared.jar"));
        jar(store.resolve("extra/linked.jar"));
        Files.createSymbolicLink(store.resolve("mods/extra"), store.resolve("extra"));
        Files.createSymbolicLink(store.resolve("mods/loop"), store.resolve("mods"));
        Files.createSymbolicLink(store.resolve("mods/zcopy.jar"), store.resolve("mods/shared.jar"));
        Files.createSymbolicLink(dir.resolve("mods"), store.resolve("mods"));
        System.setProperty("cleanroom.bedrock.depth", "2");
        SourceIndex index = Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide);

        assertThat(index.sources())
                .extracting(scan -> scan.source().path().getFileName().toString())
                .containsExactlyInAnyOrder("shared.jar", "linked.jar");
        assertThat(index.source(store.resolve("extra/linked.jar").toRealPath())).isNotNull();
        assertThat(index.source(dir.resolve("mods/extra/linked.jar"))).isNotNull();
    }

    @Test
    void devDirectoriesJoinBySourceSet() throws IOException {
        Path build = dir.resolve("project/build");
        Path java = file(build.resolve("classes/java/main"), "com/example/Mod.class");
        Path kotlin = file(build.resolve("classes/kotlin/main"), "com/example/Extra.class");
        Path resources = file(build.resolve("resources/main"), "mcmod.info");
        Path test = file(build.resolve("classes/java/test"), "com/example/ModTest.class");
        Path other = file(dir.resolve("other/build/resources/main"), "pack.mcmeta");

        SourceIndex index = Bedrock.scan(launch(dir), List.of(resources, java, test, other, kotlin),
                ScalaProvider::provide);

        assertThat(index.sources())
                .extracting(scan -> scan.source().paths())
                .containsExactly(List.of(java, kotlin, resources), List.of(test), List.of(other));
        assertThat(index.sources().getFirst().classes()).containsExactly("com/example/Extra", "com/example/Mod");
        assertThat(index.sources().getFirst().resources()).containsExactly("mcmod.info");
    }

    @Test
    void gameKeepsClassesThenLocateOrder() throws IOException {
        Path game = jar(dir.resolve("game.jar"), "net/minecraft/Shared.class", "net/minecraft/Game.class");
        Path first = jar(dir.resolve("mods/a.jar"), "net/minecraft/Shared.class", "com/a/Lib.class");
        Path second = jar(dir.resolve("mods/b.jar"), "com/a/Lib.class", "com/b/Own.class");

        SourceIndex index = Bedrock.scan(launch(dir), List.of(game), ScalaProvider::provide);

        assertThat(index.size()).isEqualTo(4);
        assertThat(Objects.requireNonNull(index.source("net/minecraft/Shared")).source().path()).isEqualTo(game);
        assertThat(Objects.requireNonNull(index.source("com/a/Lib")).source().path()).isEqualTo(first);
        assertThat(Objects.requireNonNull(index.source("com/b/Own")).source().path()).isEqualTo(second);
        assertThat(index.source("com/absent/Nothing")).isNull();
    }

    @Test
    void containedDepsExtractAndNest() throws Exception {
        byte[] deepest = zip(Map.of("com/deep/Deep.class", new byte[0]));
        byte[] inner = zip(Map.of("META-INF/MANIFEST.MF",
                "Manifest-Version: 1.0\nContainedDeps: deepest.jar\n\n".getBytes(UTF_8), "deepest.jar", deepest));
        Path outer = dir.resolve("mods/outer.jar");
        Files.createDirectories(outer.getParent());
        Files.write(outer, zip(Map.of("META-INF/MANIFEST.MF",
                        "Manifest-Version: 1.0\nContainedDeps: inner.jar lib.jar skipped.jar missing.jar\n\n".getBytes(UTF_8),
                        "inner.jar", inner, "META-INF/libraries/lib.jar", zip(Map.of("com/lib/Lib.class", new byte[0])),
                        "skipped.jar", zip(Map.of("com/skip/Skip.class", new byte[0])))));
        System.setProperty("fml.skipContainedDeps", "skipped.jar");

        SourceIndex index = Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide);

        assertThat(index.sources())
                .extracting(scan -> scan.source().origin())
                .containsExactly(Source.Origin.MOD, Source.Origin.NESTED, Source.Origin.NESTED, Source.Origin.NESTED);
        SourceScan innerScan = Objects.requireNonNull(index.source("com/deep/Deep"));
        assertThat(Objects.requireNonNull(innerScan.source().parent()).path()).isEqualTo(extracted("inner.jar", inner));
        assertThat(Objects.requireNonNull(index.source("com/lib/Lib")).source().parent()).isEqualTo(index.sources()
                        .getFirst()
                        .source());
        assertThat(index.source("com/skip/Skip")).isNull();
        assertThat(Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide).sources())
                .extracting(scan -> scan.source().path())
                .isEqualTo(index.sources().stream().map(scan -> scan.source().path()).toList());
    }

    @Test
    void containedDepsWithAnIdentityExtractByContentAndTheNewestWins() throws Exception {
        byte[] child = zip(Map.of("com/child/Child.class", new byte[0]));
        byte[] old = zip(Map.of("META-INF/MANIFEST.MF",
                "Manifest-Version: 1.0\nMaven-Artifact: com.example:lib:1.0\nContainedDeps: child.jar\n\n".getBytes(UTF_8),
                "child.jar", child, "com/example/Lib.class", new byte[0]));
        byte[] current = zip(Map.of("com/example/Lib.class", new byte[0], "com/example/Added.class", new byte[0]));
        Files.createDirectories(dir.resolve("mods"));
        Files.write(dir.resolve("mods/a.jar"), zip(Map.of("META-INF/MANIFEST.MF",
                        "Manifest-Version: 1.0\nContainedDeps: lib.jar\n\n".getBytes(UTF_8), "lib.jar", old)));
        Files.write(dir.resolve("mods/b.jar"), zip(Map.of("META-INF/MANIFEST.MF",
                        "Manifest-Version: 1.0\nContainedDeps: lib.jar\n\n".getBytes(UTF_8),
                        "META-INF/libraries/lib.jar", current, "META-INF/libraries/lib.jar.meta",
                        "Manifest-Version: 1.0\nMaven-Artifact: com.example:lib:1.2\n\n".getBytes(UTF_8))));

        SourceIndex index = Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide);

        SourceScan lib = Objects.requireNonNull(index.source("com/example/Lib"));
        assertThat(lib.source().path()).isEqualTo(extracted("lib.jar", current));
        assertThat(lib.source().artifact()).hasToString("com.example:lib:1.2");
        assertThat(index.source("com/child/Child")).isNull();
        assertThat(Files.isRegularFile(extracted("lib.jar", old))).isTrue();
        assertThat(index.sources()).hasSize(3);
    }

    @Test
    void modListFileResolvesASnapshotToItsNewestListedBuild() throws IOException {
        Path folder = dir.resolve("libraries/com/example/snap/1.0-SNAPSHOT");
        jar(folder.resolve("snap-1.0-SNAPSHOT.jar"), "com/snap/Plain.class");
        jar(folder.resolve("snap-1.0-SNAPSHOT-20180101.010000-dev.jar"), "com/snap/Old.class");
        Path newest = jar(folder.resolve("snap-1.0-SNAPSHOT-20180202.010000-dev.jar"), "com/snap/New.class");
        Files.writeString(folder.resolve("maven-metadata.json"),
                "{\"latest\": \"20180101.010000\", \"versions\": [{\"timestamp\": \"20180101.010000\"}, "
                        + "{\"timestamp\": \"20180303.010000\"}, {\"timestamp\": \"20180202.010000\"}]}");
        jar(dir.resolve("libraries/com/example/bare/1.0-SNAPSHOT/bare-1.0-SNAPSHOT.jar"), "com/bare/Bare.class");
        Files.writeString(dir.resolve("list.json"),
                "{\"modRef\": [\"com.example:snap:1.0-SNAPSHOT:dev\", \"com.example:bare:1.0-SNAPSHOT\"]}");

        SourceIndex index = Bedrock.scan(launch(dir, "--modListFile", "list.json"), List.of(), ScalaProvider::provide);

        assertThat(index.sources()).extracting(scan -> scan.source().path()).containsExactly(newest);
    }

    @Test
    void modListFileKeepsTheHighestVersionAndLooksInEveryRepository() throws IOException {
        jar(dir.resolve("libraries/com/example/lib/1.0/lib-1.0.jar"), "com/lib/Old.class");
        Path lib = jar(dir.resolve("libraries/com/example/lib/2.0/lib-2.0.jar"), "com/lib/New.class");
        Path other = jar(dir.resolve("repo/com/example/other/1.0/other-1.0.jar"), "com/other/Other.class");
        Path linked = jar(dir.resolve("mods/memory_repo/com/example/linked/1.0/linked-1.0.jar"), "com/linked/L.class");
        Files.writeString(dir.resolve("parent.json"),
                "{\"modRef\": [\"com.example:lib:1.0\", \"com.example:other:1.0\", \"com.example:linked:1.0\"]}");
        Files.writeString(dir.resolve("list.json"),
                "{\"repositoryRoot\": \"repo\", \"parentList\": \"parent.json\", \"modRef\": "
                        + "[\"com.example:lib:2.0\"]}");

        SourceIndex index = Bedrock.scan(launch(dir, "--modListFile", "list.json"), List.of(), ScalaProvider::provide);

        assertThat(index.sources()).extracting(scan -> scan.source().path()).containsExactly(lib, other, linked);
    }

    @Test
    void autoMovedModsAreCopiedBackAndTheListDeleted() throws IOException {
        Path moved = jar(dir.resolve("libraries/com/example/moved/1.0/moved-1.0.jar"), "com/moved/Moved.class");
        Files.createDirectories(dir.resolve("mods"));
        Files.writeString(dir.resolve("mods/mod_list.json"), "{\"modRef\": [\"com.example:moved:1.0\"]}");

        SourceIndex index = Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide);

        assertThat(Objects.requireNonNull(index.source("com/moved/Moved")).source().path()).isEqualTo(
                dir.resolve("mods/moved-1.0.jar"));
        assertThat(Files.exists(dir.resolve("mods/mod_list.json"))).isFalse();
        assertThat(Files.exists(moved)).isTrue();
    }

    @Test
    void forgesExtractedCopiesStayOnDiskButOnlyTheNestedJarLoads() throws IOException {
        byte[] lib = zip(Map.of("com/lib/Lib.class", new byte[0]));
        Files.createDirectories(dir.resolve("mods/memory_repo/com/lib/lib/1.0"));
        Files.write(dir.resolve("mods/outer.jar"), zip(Map.of("META-INF/MANIFEST.MF",
                        "Manifest-Version: 1.0\nContainedDeps: lib.jar\n\n".getBytes(UTF_8), "lib.jar", lib)));
        Files.write(dir.resolve("mods/lib.jar"), lib);
        Files.write(dir.resolve("mods/memory_repo/com/lib/lib/1.0/lib-1.0.jar"), lib);
        Files.writeString(dir.resolve("mods/memory_repo/com/lib/lib/1.0/lib-1.0.jar.meta"), "");
        Path own = jar(dir.resolve("mods/own.jar"), "com/own/Own.class");

        SourceIndex index = Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide);

        assertThat(Files.readAllBytes(dir.resolve("mods/lib.jar"))).isEqualTo(lib);
        assertThat(Files.readAllBytes(dir.resolve("mods/memory_repo/com/lib/lib/1.0/lib-1.0.jar"))).isEqualTo(lib);
        assertThat(Files.exists(dir.resolve("mods/memory_repo/com/lib/lib/1.0/lib-1.0.jar.meta"))).isTrue();
        assertThat(index.source(dir.resolve("mods/lib.jar"))).isNull();
        assertThat(Files.exists(own)).isTrue();
        assertThat(Objects.requireNonNull(index.source("com/lib/Lib"))
                        .source()
                        .origin()).isEqualTo(Source.Origin.NESTED);
    }

    @Test
    void mavenArtifactsParseSafely() {
        assertThat(MavenArtifact.parse("com.example:lib:1.0:sources@zip")
                        .path()).isEqualTo("com/example/lib/1.0/lib-1.0-sources.zip");
        assertThat(MavenArtifact.parse("com.example:lib:1.0:sources").key()).isEqualTo("com.example:lib:sources");
        assertThat(MavenArtifact.parse("com.example:lib")).isNull();
        assertThat(MavenArtifact.parse("com.example:lib:../../evil")).isNull();
        assertThat(MavenArtifact.parse(".hidden:lib:1.0")).isNull();
    }

    @Test
    void unreadableSourceIsLeftOut() throws IOException {
        jar(dir.resolve("mods/good.jar"), "com/good/Mod.class");
        Files.writeString(dir.resolve("mods/corrupt.jar"), "not a zip");

        SourceIndex index = Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide);

        assertThat(index.sources())
                .extracting(scan -> scan.source().path().getFileName().toString())
                .containsExactly("good.jar");
        assertThat(index.source("com/good/Mod")).isNotNull();
    }

    @Test
    void readersAttachFacets() throws IOException {
        Files.createDirectories(dir.resolve("mods"));
        Files.write(dir.resolve("mods/mod.jar"), zip(Map.of("META-INF/MANIFEST.MF",
                        "Manifest-Version: 1.0\nModType: CRL\nMixinConfigs: a.json, b.json\nFMLAT: mod_at.cfg\n\n".getBytes(UTF_8),
                        "META-INF/mod_at.cfg", "public net.minecraft.A\n".getBytes(UTF_8), "mcmod.info",
                        "\uFEFF{\"modList\": [{\"modid\": \"example\", \"name\": \"Ex\nample\", \"requiredMods\": [\"forge@[14,)\"]}]}".getBytes(UTF_8),
                        "assets/example/lang/en_us.lang", new byte[0], "data/example/recipes/a.json", new byte[0])));
        Files.write(dir.resolve("mods/broken.jar"), zip(Map.of("mcmod.info", "[{".getBytes(UTF_8))));

        SourceIndex index = Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide);
        SourceScan mod = scan(index, "mod.jar");

        assertThat(mod.facet(Facets.FORGE_MOD)).containsExactly(new Facets.ModInfo("example", "Ex\nample", null,
                List.of("forge"), null));
        assertThat(mod.facet(Facets.PRE_BEDROCK_MOD)).isTrue();
        assertThat(mod.cleanroomMod()).isTrue();
        assertThat(mod.facet(Facets.MIXIN_CONTAINER)).isEqualTo(new Facets.MixinContainer(List.of("a.json", "b.json"),
                null));
        assertThat(mod.facet(Facets.ACCESS_TRANSFORMERS)).containsExactly(Map.entry("META-INF/mod_at.cfg",
                "public net.minecraft.A\n"));
        assertThat(mod.facet(Facets.ASSETS)).containsExactly("example");
        assertThat(mod.facet(Facets.STRATA_PACK)).isNull();
        assertThat(scan(index, "broken.jar").facet(Facets.FORGE_MOD)).isNull();
    }

    @Test
    void providedReadersReadOnlyChangedSourcesOnAWarmLaunch() throws IOException {
        System.setProperty(CACHE, "true");
        provider("provider.jar", Map.of());
        Path marked = dir.resolve("mods/marked.jar");
        Files.write(marked, zip(Map.of("com/example/Marked.class", type("com/example/Marked",
                                builder -> builder.withInterfaceSymbols(ClassDesc.ofInternalName("test/Marker"))),
                        "com/example/Plain.class", type("com/example/Plain", builder -> { }))));

        SourceIndex index = Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide);
        assertThat(index.scanLoader().packages()).containsExactly(TestReader.class.getPackageName().replace('.', '/'));
        assertThat(index.scanLoader().readers())
                .extracting(SourceDigestService::id)
                .contains("test:seen", "cleanroom:forge_mod");
        Bedrock.persisted().join();
        int cold = TestReader.reads();

        SourceIndex warm = Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide);
        Bedrock.persisted().join();
        assertThat(TestReader.reads()).isEqualTo(cold);
        assertThat(scan(warm, "provider.jar").facet(TestReader.SEEN)).isTrue();
        assertThat(scan(warm, "marked.jar").facet(TestReader.MARKED)).containsExactly("com/example/Marked");
        assertThat(scan(warm, "marked.jar").code().parts()).contains(IndexPart.SIGNATURES);
        assertThat(Objects.requireNonNull(warm.info("com/example/Marked"))
                        .header()
                        .interfaces()).containsExactly("test/Marker");

        Files.write(marked, zip(Map.of("com/example/Other.class", type("com/example/Other",
                                builder -> builder.withInterfaceSymbols(ClassDesc.ofInternalName("test/Marker"))))));
        SourceIndex changed = Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide);
        Bedrock.persisted().join();
        assertThat(TestReader.reads()).isEqualTo(cold + 1);
        assertThat(scan(changed, "marked.jar").facet(TestReader.MARKED)).containsExactly("com/example/Other");

        provider("provider.jar", Map.of("changed.txt", new byte[0]));
        Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide);
        Bedrock.persisted().join();
        assertThat(TestReader.reads()).isEqualTo(cold + 3);
    }

    @Test
    void codeIndexRecordsClassesOnceAndReadsModFromIt() throws IOException {
        Files.createDirectories(dir.resolve("mods"));
        Files.write(dir.resolve("mods/mod.jar"), zip(Map.of("mcmod.info",
                        "[{\"modid\": \"example\", \"name\": \"Info\", \"version\": \"0.1\", \"requiredMods\": [\"baubles\"]}]".getBytes(UTF_8),
                        "com/example/ExampleMod.class", exampleMod(), "com/example/Broken.class",
                        "not a class".getBytes(UTF_8))));

        SourceIndex index = Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide);
        SourceScan mod = scan(index, "mod.jar");
        CodeIndex code = mod.code();
        ClassInfo type = Objects.requireNonNull(code.info("com/example/ExampleMod"));

        assertThat(code.header("com/example/Broken")).isNull();
        assertThat(index.header("com/example/ExampleMod")).isEqualTo(type.header());
        assertThat(type.header().superName()).isEqualTo("java/lang/Object");
        assertThat(type.header().interfaces()).containsExactly("java/lang/Runnable");
        assertThat(type.header().major()).isEqualTo(ClassFile.JAVA_8_VERSION);
        assertThat(type.annotations()).extracting(ClassInfo.Annotation::descriptor).containsExactly(MOD);
        assertThat(type.fields()).extracting(ClassInfo.Member::name).containsExactly("count");
        assertThat(type.methods())
                .extracting(ClassInfo.Member::name, ClassInfo.Member::descriptor)
                .containsExactly(tuple("run", "()V"));
        ClassInfo.Annotation config = type.fields().getFirst().annotations().getFirst();
        assertThat(config.visible()).isFalse();
        assertThat(config.values()).containsExactly(Map.entry("ints", List.of(1, 2)), Map.entry("side",
                        new ClassInfo.EnumValue("Lcom/example/Side;", "CLIENT")),
                Map.entry("type", new ClassInfo.TypeValue("Ljava/lang/String;")), Map.entry("nested",
                        new ClassInfo.Annotation("Lcom/example/Nested;", false, Map.of("flag", true))),
                Map.entry("names", List.of("a")), Map.entry("empty", List.of()));
        assertThat(code.annotated("Lcom/example/Config;")).containsExactly("com/example/ExampleMod");
        assertThat(code.annotated("Lcom/example/Nested;")).containsExactly("com/example/ExampleMod");
        assertThat(type.innerClasses()).isEmpty();
        assertThat(type.signature()).isNull();
        assertThat(mod.facet(Facets.FORGE_MOD)).containsExactly(new Facets.ModInfo("example", "Example", "1.0", List.of(
                        "baubles", "forge", "jei"),
                "com/example/ExampleMod", "required-after:forge@[14,);after:jei", null,
                ModDescriptor.EnabledSide.BOTH));
    }

    @Test
    void multiReleaseJarsIndexTheBytesTheLoaderDefines() throws IOException {
        Files.createDirectories(dir.resolve("mods"));
        Files.write(dir.resolve("mods/mod.jar"), zip(Map.of("META-INF/MANIFEST.MF",
                        "Manifest-Version: 1.0\nMulti-Release: true\n\n".getBytes(), "com/example/A.class", type(
                                "com/example/A", _ -> { }),
                        "META-INF/versions/9/com/example/A.class", type("com/example/A",
                                builder -> builder.withSuperclass(ClassDesc.of("com.example.Base"))))));

        SourceIndex index = Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide);

        assertThat(index.header("com/example/A").superName()).isEqualTo("com/example/Base");
    }

    @Test
    void duplicateModIdsJoinBrokenFilesInOneReport() throws IOException {
        Files.createDirectories(dir.resolve("mods"));
        Files.write(dir.resolve("mods/old.jar"), zip(Map.of("mcmod.info", info("example", "1.0"))));
        Files.write(dir.resolve("mods/new.jar"), zip(Map.of("mcmod.info", info("example", "1.1"))));
        Files.write(dir.resolve("mods/other.jar"), zip(Map.of("mcmod.info", info("other", "1.0"))));
        jar(dir.resolve("mods/download.jar.zip"));
        SourceIndex published = SourceIndex.current();

        assertThatThrownBy(() -> Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide)).isInstanceOfSatisfying(
                ScanReport.class,
                report -> {
                    assertThat(SourceIndex.current()).isSameAs(published);
                    assertThat(report.problems()).hasSize(2);
                    assertThat(report.problems().getFirst()).contains("download.jar.zip");
                    assertThat(report.problems().getLast())
                            .contains("'example'", "old.jar, version 1.0", "new.jar, version 1.1")
                            .doesNotContain("other");
                });
    }

    @Test
    void mcmodInfoEntriesWithoutAModClassAreDroppedBesideOneOrInACoremod() throws IOException {
        Files.createDirectories(dir.resolve("mods"));
        for (String id : List.of("first", "second")) {
            Files.write(dir.resolve("mods/" + id + ".jar"), zip(Map.of("mcmod.info", info("examplemod", "1.0"),
                            "com/" + id + "/Mod.class", type("com/" + id + "/Mod",
                                    builder -> builder.with(RuntimeVisibleAnnotationsAttribute.of(Annotation.of(
                                            ClassDesc.ofDescriptor(MOD), AnnotationElement.ofString("modid", id))))))));
        }
        Files.write(dir.resolve("mods/info.jar"), zip(Map.of("mcmod.info", info("info", "1.0"))));
        Files.write(dir.resolve("mods/coremod.jar"), zip(Map.of("META-INF/MANIFEST.MF",
                        "Manifest-Version: 1.0\nFMLCorePlugin: com.example.Plugin\n\n".getBytes(UTF_8), "mcmod.info",
                        info("examplemod", "1.0"))));

        SourceIndex index = Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide);

        assertThat(List.of("first", "second", "info")).allMatch(index.mods()::isLoaded);
        assertThat(index.mods().isLoaded("examplemod")).isFalse();
    }

    @Test
    void nestedModIdsKeepTheNewestAndTopLevelWinsTies() throws IOException {
        Files.createDirectories(dir.resolve("mods"));
        Files.write(dir.resolve("mods/newer.jar"), zip(Map.of("META-INF/MANIFEST.MF",
                        "Manifest-Version: 1.0\nContainedDeps: example.jar\n\n".getBytes(UTF_8), "example.jar",
                        zip(Map.of("mcmod.info", info("example", "2.0"))))));
        Files.write(dir.resolve("mods/same.jar"), zip(Map.of("META-INF/MANIFEST.MF",
                        "Manifest-Version: 1.0\nContainedDeps: same-inner.jar\n\n".getBytes(UTF_8), "same-inner.jar",
                        zip(Map.of("mcmod.info", info("same", "1.0"))))));
        Files.write(dir.resolve("mods/example.jar"), zip(Map.of("mcmod.info", info("example", "1.0"))));
        // An extra entry, so it isn't taken for a copy Forge extracted of the nested jar
        Files.write(dir.resolve("mods/top.jar"), zip(Map.of("mcmod.info", info("same", "1.0"), "top.txt",
                        new byte[0])));

        SourceIndex index = Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide);

        assertThat(index.sources())
                .extracting(scan -> scan.source().path().getFileName().toString())
                .contains("newer.jar", "same.jar", "top.jar", "example.jar")
                .noneMatch(name -> name.endsWith("same-inner.jar"));
        assertThat(index.source(dir.resolve("mods/example.jar"))).isNull();
    }

    @Test
    void otherSideSourcesDropBeforeDuplicatesAreCounted() throws IOException {
        Files.createDirectories(dir.resolve("mods"));
        Files.write(dir.resolve("mods/client.jar"), zip(Map.of("META-INF/MANIFEST.MF",
                        "Manifest-Version: 1.0\nModSide: CLIENT\n\n".getBytes(UTF_8), "mcmod.info", info("example",
                                "1.0"))));
        Files.write(dir.resolve("mods/server.jar"), zip(Map.of("META-INF/MANIFEST.MF",
                        "Manifest-Version: 1.0\nModSide: SERVER\n\n".getBytes(UTF_8), "mcmod.info", info("example",
                                "1.0"))));

        assertThat(Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide).sources())
                .extracting(scan -> scan.source().path().getFileName().toString())
                .contains("client.jar")
                .doesNotContain("server.jar");
        assertThat(Bedrock.scan(launch(dir, "--tweakClass", "net.minecraftforge.fml.common.launcher.FMLServerTweaker"),
                        List.of(), ScalaProvider::provide)
                        .sources())
                .extracting(scan -> scan.source().path().getFileName().toString())
                .contains("server.jar")
                .doesNotContain("client.jar");
    }

    @Test
    void persistedIndexServesTheNextLaunch() throws IOException {
        System.setProperty(CACHE, "true");
        Files.createDirectories(dir.resolve("mods"));
        Path mod = dir.resolve("mods/mod.jar");
        Files.write(mod, zip(Map.of("mcmod.info", "[{\"modid\": \"example\", \"name\": \"Info\"}]".getBytes(UTF_8),
                        "com/example/ExampleMod.class", exampleMod(), "assets/example/lang/en_us.lang", new byte[0])));
        Path other = dir.resolve("mods/other.jar");
        Files.write(other, zip(Map.of("com/other/Other.class", type("com/other/Other",
                                builder -> builder.withSuperclass(ClassDesc.of("com.example.ExampleMod"))))));

        SourceIndex first = Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide);
        Bedrock.persisted().join();
        assertThat(dir.resolve(".cleanroom/cache/bedrock")).isDirectoryRecursivelyContaining("glob:**/index.pack");

        // A fresh read would fail on the class bytes, but the key only sees the central directory, size and time
        corrupt(mod, "com/example/ExampleMod.class");
        SourceIndex warm = Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide);
        Bedrock.persisted().join();
        assertSameIndex(warm, first);

        Files.write(other, zip(Map.of("com/other/Changed.class", type("com/other/Changed",
                                builder -> builder.withSuperclass(ClassDesc.of("com.example.ExampleMod"))))));
        SourceIndex changed = Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide);
        Bedrock.persisted().join();
        assertThat(scan(changed, "other.jar").classes()).containsExactly("com/other/Changed");
        assertThat(changed.header("com/other/Changed").superName()).isEqualTo("com/example/ExampleMod");
        assertThat(scan(changed, "mod.jar").code().info("com/example/ExampleMod")).isEqualTo(scan(first, "mod.jar")
                        .code()
                        .info("com/example/ExampleMod"));

        SourceIndex again = Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide);
        assertSameIndex(again, changed);

        System.setProperty("cleanroom.bedrock.index", "strings");
        SourceIndex reindexed = Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide);
        assertThat(scan(reindexed, "other.jar").code().parts()).contains(IndexPart.STRINGS);
        assertThat(reindexed.header("com/example/ExampleMod")).isNull();
        Bedrock.persisted().join();
    }

    @Test
    void readingAPackFirstStillRegistersTheCoordinates() throws Exception {
        List<URL> classpath = new ArrayList<>();
        for (String entry : System.getProperty("java.class.path").split(File.pathSeparator)) {
            classpath.add(Path.of(entry).toUri().toURL());
        }
        String bedrock = Bedrock.class.getPackageName();
        try (URLClassLoader fresh = new URLClassLoader(classpath.toArray(URL[]::new),
                ClassLoader.getPlatformClassLoader())) {
            Class.forName(bedrock + ".SourceScan", true, fresh);
            Class<?> artifact = Class.forName(bedrock + ".MavenArtifact", false, fresh);
            Object found = fresh.loadClass(Marshal.class.getName())
                    .getMethod("record", Class.class)
                    .invoke(null, artifact);
            assertThat(found).isSameAs(artifact.getField("MARSHAL").get(null));
        }
    }

    /**
     * Writes a mod jar that provides {@link TestReader}.
     */
    private void provider(String jar, Map<String, byte[]> extra) throws IOException {
        String reader = TestReader.class.getName();
        Map<String, byte[]> entries = new HashMap<>(extra);
        entries.put("META-INF/services/" + SourceDigestService.class.getName(), reader.getBytes(UTF_8));
        entries.put(TestZips.entry(TestReader.class), TestZips.bytes(TestReader.class));
        Files.createDirectories(dir.resolve("mods"));
        Files.write(dir.resolve("mods").resolve(jar), zip(entries));
    }

    public static final class TestReader implements SourceDigestService {

        static final FacetType<Boolean> SEEN = new FacetType<>("test:seen", Marshals.BOOL);
        static final FacetType<List<String>> MARKED = new FacetType<>("test:marked",
                Marshal.of(new Marshal.Type<>() { }));

        private static final String READS = "test.seen.reads";

        /**
         * The scan loader defines its own copy of this class, so the count lives in the system properties.
         */
        static int reads() {
            return (int) System.getProperties().getOrDefault(READS, 0);
        }

        @Override
        public String id() {
            return "test:seen";
        }

        @Override
        public void read(Content content) {
            System.getProperties().merge(READS, 1, (a, b) -> (int) a + (int) b);
            content.attach(SEEN, true);
            if (content.has("bad.txt")) {
                throw new IllegalStateException("bad");
            }
        }

        @Override
        public Set<String> classStrings() {
            return Set.of("test/Marker");
        }

        @Override
        public void readClass(ClassModel model, Content content) {
            List<String> marked = content.facet(MARKED);
            if (marked == null) {
                marked = new ArrayList<>();
                content.attach(MARKED, marked);
            }
            marked.add(model.thisClass().asInternalName());
        }

        @Override
        public Set<IndexPart> parts() {
            return Set.of(IndexPart.SIGNATURES);
        }

    }

}
