/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.test.boot;

import com.cleanroommc.cleanroom.boot.GameLoader;
import com.cleanroommc.cleanroom.boot.bedrock.Bedrock;
import com.cleanroommc.cleanroom.boot.bedrock.ClassInfo;
import com.cleanroommc.cleanroom.boot.bedrock.SourceIndex;
import com.cleanroommc.cleanroom.boot.bedrock.SourceScan;
import com.cleanroommc.cleanroom.boot.scala.provider.ScalaProvider;
import com.cleanroommc.cleanroom.boot.transform.Access;
import com.cleanroommc.cleanroom.boot.transform.ByteTransformer;
import com.cleanroommc.cleanroom.boot.transform.ClassEditor;
import com.cleanroommc.cleanroom.boot.transform.ClassTarget;
import com.cleanroommc.cleanroom.boot.transform.ClassTransformer;
import com.cleanroommc.cleanroom.boot.transform.Descriptor;
import com.cleanroommc.cleanroom.boot.transform.LabelRef;
import com.cleanroommc.cleanroom.boot.transform.PoolFilter;
import com.cleanroommc.cleanroom.boot.util.Boot;
import com.cleanroommc.cleanroom.compatibility.CompatibilityHooks;
import com.cleanroommc.test.strata.BedrockTest;
import zone.rong.imaginebreaker.Index;
import zone.rong.imaginebreaker.api.ImagineBreaker;

import com.google.common.util.concurrent.Uninterruptibles;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.SimpleRemapper;

import net.minecraft.launchwrapper.IClassNameTransformer;
import net.minecraft.launchwrapper.IClassTransformer;
import net.minecraft.launchwrapper.LaunchClassLoader;
import net.minecraftforge.fml.common.asm.transformers.SideTransformer;
import net.minecraftforge.fml.common.asm.transformers.SoundEngineFixTransformer;
import net.minecraftforge.fml.common.eventhandler.Event;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.classfile.Annotation;
import java.lang.classfile.ClassBuilder;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.attribute.RuntimeInvisibleAnnotationsAttribute;
import java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.AccessFlag;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static com.cleanroommc.test.TestZips.bytes;
import static com.cleanroommc.test.TestZips.sign;
import static com.cleanroommc.test.TestZips.zip;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.argumentSet;

public class GameLoaderTest {

    private static final byte[] MOD_INFO = "[{\"modid\": \"odd\", \"name\": \"Odd\"}]".getBytes(StandardCharsets.UTF_8);

    @TempDir Path dir;

    private Path game;
    private Path mod;
    private GameLoader loader;

    private static ClassTransformer transformer(String id, Set<String> before, Set<String> after, List<String> calls,
            Consumer<ClassEditor> action) {
        return new ClassTransformer() {

            public String id() {
                return id;
            }

            public Set<String> before() {
                return before;
            }

            public Set<String> after() {
                return after;
            }

            public boolean handles(ClassTarget target) {
                return target.name().startsWith("game/");
            }

            public void transform(ClassTarget target, ClassEditor editor) {
                calls.add(id);
                action.accept(editor);
            }

        };
    }

    private static ByteTransformer step(String id, List<String> calls, Consumer<String> action) {
        return new ByteTransformer() {

            public String id() {
                return id;
            }

            public boolean handles(ClassTarget target) {
                return target.name().startsWith("game/");
            }

            public byte[] transform(String className, byte[] bytes) {
                calls.add(id);
                if (action != null) {
                    action.accept(className);
                }
                return bytes;
            }

        };
    }

    /**
     * A delta that inserts {@code result} whole, behind the hash of {@code original}.
     */
    private static byte[] patch(byte[] original, byte[] result) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(MessageDigest.getInstance("SHA-256").digest(original));
        out.write(1);
        int length = result.length;
        while (length >= 0x80) {
            out.write(length & 0x7F | 0x80);
            length >>>= 7;
        }
        out.write(length);
        out.write(result);
        return out.toByteArray();
    }

    private static byte[] type(String name, ClassDesc superclass, boolean isInterface) {
        return ClassFile.of().build(ClassDesc.ofInternalName(name), builder -> {
            builder.withSuperclass(superclass);
            builder.withFlags(isInterface
                            ? new AccessFlag[] { AccessFlag.PUBLIC, AccessFlag.INTERFACE, AccessFlag.ABSTRACT }
                            : new AccessFlag[] { AccessFlag.PUBLIC, AccessFlag.SUPER });
            if (!isInterface) {
                builder.withMethodBody(ConstantDescs.INIT_NAME, ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC,
                        code -> code.aload(0)
                                .invokespecial(superclass, ConstantDescs.INIT_NAME, ConstantDescs.MTD_void)
                                .return_());
            }
        });
    }

    /**
     * A class whose static initializer loads {@code needed}.
     */
    private static byte[] initializer(String name, String needed) {
        return ClassFile.of()
                .build(ClassDesc.of(name), builder -> builder.withMethodBody(ConstantDescs.CLASS_INIT_NAME,
                                ConstantDescs.MTD_void, ClassFile.ACC_STATIC,
                                code -> code.loadConstant(ClassDesc.of(needed)).pop().return_()));
    }

    private static Stream<Arguments> helpers() {
        ClassDesc helper = ClassDesc.of("game.Helper");
        ClassDesc base = ClassDesc.of("game.Base");
        ClassDesc left = ClassDesc.of("game.Left");
        Map<String, byte[]> initializes = Map.of("game.Helper", initializer("game.Helper", "game.Left"));
        Map<String, byte[]> inherits = Map.of("game.Helper", type("game/Helper", ClassDesc.of("game.Parent"), false),
                "game.Parent", initializer("game.Parent", "game.Left"));
        Map<String, byte[]> links = Map.of("game.Helper", ClassFile.of()
                        .build(helper, builder -> builder
                                        .withMethodBody("take", MethodTypeDesc.of(ConstantDescs.CD_void, base),
                                                ClassFile.ACC_STATIC, code -> code.return_())
                                        .withMethodBody("give", MethodTypeDesc.of(ConstantDescs.CD_void, left),
                                                ClassFile.ACC_STATIC, code -> code.aload(0)
                                                        .invokestatic(helper, "take", MethodTypeDesc.of(
                                                                        ConstantDescs.CD_void, base))
                                                        .return_())));
        return Stream.of(argumentSet("its initializer loads the class", initializes, true, false), argumentSet(
                        "its superclass loads the class", inherits, true, false),
                argumentSet("the verifier loads the class as it links", links, true, false), argumentSet(
                        "a child loader's helper", initializes, false, true),
                argumentSet("a child loader's helper with a superclass, both also in the game loader", inherits, true,
                        true));
    }

    private static Path jar(Path path, String manifest, Map<String, byte[]> entries) throws IOException {
        Files.createDirectories(path.getParent());
        Map<String, byte[]> all = new LinkedHashMap<>();
        if (manifest != null) {
            all.put("META-INF/MANIFEST.MF", manifest.getBytes(StandardCharsets.UTF_8));
        }
        all.putAll(entries);
        return Files.write(path, zip(all));
    }

    private static void await(CountDownLatch latch) {
        assertThat(Uninterruptibles.awaitUninterruptibly(latch, 5, TimeUnit.SECONDS)).isTrue();
    }

    private static void initialize(String name, ClassLoader loader) {
        try {
            Class.forName(name, true, loader);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String location(Class<?> type) {
        return type.getProtectionDomain().getCodeSource().getLocation().toString();
    }

    private static ClassTarget targetOf(SourceIndex index, String name) {
        return new ClassTarget() {

            @Override
            public String name() {
                return name;
            }

            @Override
            public SourceScan source() {
                return index.source(name);
            }

            @Override
            public SourceIndex index() {
                return index;
            }

            @Override
            public boolean mixinRead() {
                return false;
            }

        };
    }

    @BeforeEach
    void build() throws IOException {
        game = jar(dir.resolve("game.jar"), "Manifest-Version: 1.0\nImplementation-Version: 1.2.3\n\n", Map.of(
                        "game/Base.class", type("game/Base", ConstantDescs.CD_Object, false), "game/Left.class", type(
                                "game/Left", ClassDesc.ofInternalName("game/Base"), false),
                        "game/Shape.class", type("game/Shape", ConstantDescs.CD_Object, true), "data.txt",
                        "game".getBytes(StandardCharsets.UTF_8), "LICENSE", new byte[] { 1 }));
        mod = jar(dir.resolve("mods/mod.jar"), null, Map.of("game/Right.class", type("game/Right",
                                ClassDesc.ofInternalName("game/Base"), false),
                        "game/Left.class", type("game/Left", ConstantDescs.CD_Object, false), "java/util/Fake.class",
                        type("java/util/Fake", ConstantDescs.CD_Object, false),
                        "com/cleanroommc/test/boot/GameLoaderTest.class", type(
                                "com/cleanroommc/test/boot/GameLoaderTest", ConstantDescs.CD_Object, false),
                        "data.txt", "mod".getBytes(StandardCharsets.UTF_8)));
        loader = new GameLoader(Bedrock.scan(BedrockTest.launch(dir), List.of(game), ScalaProvider::provide), dir,
                Set.of(), getClass().getClassLoader(), name -> name.startsWith("com/cleanroommc/test/boot/"));
    }

    @Test
    void definesFromTheWinningSource() throws Exception {
        Class<?> left = Class.forName("game.Left", false, loader);
        assertThat(left.getClassLoader()).isSameAs(loader);
        assertThat(left.getSuperclass().getName()).isEqualTo("game.Base");
        assertThat(location(left)).isEqualTo(game.toFile().toURI().toString());
        assertThat(left.getPackage().getImplementationVersion()).isEqualTo("1.2.3");
        Class<?> right = Class.forName("game.Right", false, loader);
        assertThat(location(right)).isEqualTo(mod.toFile().toURI().toString());
        SourceIndex index = loader.index();
        assertThat(right.getProtectionDomain().getCodeSource()).isSameAs(index.files(index.source(mod)).codeSource());
    }

    /**
     * AgriSeasons and Controllable ship no {@code @Mod} class, and their coremods cut their location at the {@code !}.
     */
    @Test
    void onlyForgeModsAndCoremodsNameTheirClass(@TempDir Path root) throws Exception {
        Path mods = root.resolve("mods");
        Path coremod = jar(mods.resolve("coremod.jar"), "Manifest-Version: 1.0\nFMLCorePlugin: a.Plugin\n\n", Map.of(
                        "a/Plugin.class", type("a/Plugin", ConstantDescs.CD_Object, false)));
        Path tweaker = jar(mods.resolve("tweaker.jar"), "Manifest-Version: 1.0\nTweakClass: b.Tweaker\n\n", Map.of(
                        "b/Tweaker.class", type("b/Tweaker", ConstantDescs.CD_Object, false)));
        Path library = jar(mods.resolve("library.jar"), null, Map.of("c/Library.class", type("c/Library",
                                ConstantDescs.CD_Object, false)));
        Path cleanroom = jar(mods.resolve("cleanroom.jar"), null, Map.of("d/Mod.class", type("d/Mod",
                                ConstantDescs.CD_Object, false),
                        "mod.json", "{\"id\": \"example\", \"version\": \"1.0\"}".getBytes(StandardCharsets.UTF_8)));
        GameLoader loader = BedrockTest.loader(root, game);

        assertThat(location(Class.forName("a.Plugin", false, loader))).isEqualTo("jar:" + coremod.toFile().toURI()
                        + "!/a/Plugin.class");
        assertThat(location(Class.forName("b.Tweaker", false, loader))).isEqualTo("jar:" + tweaker.toFile().toURI()
                        + "!/b/Tweaker.class");
        assertThat(location(Class.forName("c.Library", false, loader))).isEqualTo(library.toFile().toURI().toString());
        assertThat(location(Class.forName("d.Mod", false, loader))).isEqualTo(cleanroom.toFile().toURI().toString());
    }

    @Test
    void aJarBelowAFolderEndingInAnExclamationMarkIsFound(@TempDir Path root) throws Exception {
        Path loud = Files.createDirectories(root.resolve("My Pack!"));
        Path inside = jar(loud.resolve("mods/mod.jar"), null, Map.of("odd/Mod.class", type("odd/Mod",
                                ConstantDescs.CD_Object, false),
                        "mcmod.info", MOD_INFO));
        GameLoader loader = BedrockTest.loader(loud, game);
        URL location = Class.forName("odd.Mod", false, loader).getProtectionDomain().getCodeSource().getLocation();
        assertThat(new File(CompatibilityHooks.toURI(location))).isEqualTo(inside.toFile());
        Path other = Files.createFile(loud.resolve("other.jar"));
        URL added = URI.create("jar:" + other.toUri() + "!/").toURL();
        assertThatExceptionOfType(UnsupportedOperationException.class).isThrownBy(() -> loader.addURL(added));
    }

    @Test
    void aSignedModKeepsItsSigners(@TempDir Path root) throws Exception {
        Path signed = jar(root.resolve("mods/signed.jar"), "Manifest-Version: 1.0\n\n", Map.of("odd/Mod.class", type(
                                "odd/Mod", ConstantDescs.CD_Object, false),
                        "mcmod.info", MOD_INFO));
        sign(signed);
        GameLoader loader = BedrockTest.loader(root, game);
        CodeSource source = Class.forName("odd.Mod", false, loader).getProtectionDomain().getCodeSource();
        assertThat(source.getLocation()).hasToString("jar:" + signed.toFile().toURI() + "!/odd/Mod.class");
        assertThat(source.getCertificates()).hasSize(1);
    }

    @Test
    void platformAndParentPackagesNeverLoadHere() throws Exception {
        assertThatExceptionOfType(ClassNotFoundException.class).isThrownBy(() -> Class.forName("java.util.Fake", false,
                loader));
        assertThat(Class.forName("com.cleanroommc.test.boot.GameLoaderTest", false,
                loader)).isSameAs(GameLoaderTest.class);
    }

    @Test
    void aLegacyTransformerCanForceTheForgeListenerLoop() throws Exception {
        String bus = "net.minecraftforge.fml.common.eventhandler.EventBus";
        String handler = "net.minecraftforge.fml.common.eventhandler.ASMEventHandler";
        loader.registerGeneratedClasses(Map.of(bus, type(bus.replace('.', '/'), ConstantDescs.CD_Object, false),
                handler, type(handler.replace('.', '/'), ConstantDescs.CD_Object, false)));
        loader.registerTransformer((IClassTransformer) (name, transformedName, bytes) -> {
                    if (!name.equals(bus) && !name.equals(handler)) {
                        return bytes;
                    }
                    var file = ClassFile.of();
                    return file.transformClass(file.parse(bytes),
                            ClassTransform.endHandler(builder -> builder.withMethodBody(name.equals(bus)
                                            ? "accessor"
                                            : "invoke",
                                    ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC, code -> code.return_())));
                });

        loader.loadClass(bus);
        assertThat(loader.dispatchChanged()).isFalse();
        loader.loadClass(handler);
        assertThat(loader.dispatchChanged()).isTrue();
    }

    @Test
    @SuppressWarnings("unchecked")
    void resourceCachePutsDefineClasses() throws Exception {
        var access = Index.get();
        Map<String, byte[]> cache = (Map<String, byte[]>) access.get(loader, access.declaredField(
                        LaunchClassLoader.class, "resourceCache"));
        cache.put("game.Cached", type("game/Cached", ConstantDescs.CD_Object, false));

        assertThat(loader.loadClass("game.Cached").getName()).isEqualTo("game.Cached");
    }

    @Test
    void indexedClassResourcesIncludeAllSourcesInOrder() {
        List<URL> urls = Collections.list(loader.findResources("game/Left.class"));
        assertThat(urls)
                .extracting(URL::toExternalForm)
                .containsExactly("jar:" + game.toFile().toURI() + "!/game/Left.class",
                        "jar:" + mod.toFile().toURI() + "!/game/Left.class");
        assertThat(loader.findResource("game/Left.class")).isEqualTo(urls.getFirst());
        assertThat(Collections.list(loader.findResources("LICENSE"))).containsExactly(loader.findResource("LICENSE"));
        assertThat(loader.findResource("missing.txt")).isNull();
        assertThat(loader.findResources("missing.txt").hasMoreElements()).isFalse();
    }

    @Test
    void commonSuperClassAnswersInTheNamesItWasAsked() {
        loader.installRename(new Rename(new CopyOnWriteArrayList<>(), Map.of("game/Base", "game/Root")));

        assertThat(loader.commonSuperClass("game/Left", "game/Right")).isEqualTo("game/Root");
        assertThat(loader.commonSuperClass("game/Root", "game/Right")).isEqualTo("game/Root");
        assertThat(loader.commonSuperClass("game/Base", "game/Right")).isEqualTo("game/Base");
        assertThat(loader.isClassOrSubclass("game/Left", "game/Root")).isTrue();
        assertThat(loader.isClassOrSubclass("game/Left", "game/Base")).isTrue();
    }

    @Test
    void classTransformersRunInOrder() throws Exception {
        List<String> calls = new CopyOnWriteArrayList<>();
        loader.register(transformer("b", Set.of(), Set.of("a"), calls, _ -> { }));
        loader.register(transformer("a", Set.of(), Set.of(), calls, editor -> editor.addField("added", Descriptor.INT,
                        Access.PUBLIC)));
        loader.register(transformer("c", Set.of("a"), Set.of(), calls, _ -> { }));

        Class<?> left = Class.forName("game.Left", false, loader);

        // `game.Left`, then its superclass `game.Base` as `Left` defines
        assertThat(calls).containsExactly("c", "a", "b", "c", "a", "b");
        assertThat(left.getField("added").getType()).isEqualTo(int.class);
    }

    @Test
    void groupedFiltersSeeConstantsIntroducedByEarlierEdits() throws Exception {
        loader.register(ClassTransformer.named("add")
                        .targets("game/Base")
                        .requirePool(PoolFilter.containsClass("game/Base"))
                        .edit(editor -> editor.addField("introduced", Descriptor.INT, Access.PRIVATE)));
        loader.register(ClassTransformer.named("expose")
                        .after("add")
                        .targets("game/Base")
                        .requirePool(PoolFilter.containsUtf8("introduced"))
                        .edit(editor -> editor.field("introduced").makePublic()));

        assertThat(loader.loadClass("game.Base").getField("introduced").getType()).isEqualTo(int.class);
    }

    @Test
    void classTransformersSeeTheCurrentModelOnEitherSideOfMixin() throws Exception {
        ClassFile classFile = ClassFile.of();
        loader.register(new ClassTransformer() {

            @Override
            public String id() {
                return "pre";
            }

            @Override
            public Stage stage() {
                return Stage.BEFORE_MIXIN;
            }

            @Override
            public boolean handles(ClassTarget target) {
                return target.name().equals("game/Base");
            }

            @Override
            public void transform(ClassTarget target, ClassEditor editor) {
                assertThat(editor.view().fields()).extracting(field -> field.name()).doesNotContain("mixed");
                editor.addField("pre", Descriptor.INT, Access.PUBLIC);
            }

        });
        loader.register(new ByteTransformer() {

                    @Override
                    public String id() {
                        return "test:mixin";
                    }

                    @Override
                    public boolean handles(ClassTarget target) {
                        return target.name().equals("game/Base");
                    }

                    @Override
                    public byte[] transform(String className, byte[] bytes) {
                        assertThat(classFile.parse(bytes).fields())
                                .extracting(field -> field.fieldName().stringValue())
                                .contains("pre");
                        try {
                            assertThat(loader.read(className)).isEqualTo(bytes);
                        } catch (IOException e) {
                            throw new UncheckedIOException(e);
                        }
                        return classFile.transformClass(classFile.parse(bytes),
                                ClassTransform.endHandler(builder -> builder.withField("mixed", ConstantDescs.CD_int,
                                        ClassFile.ACC_PUBLIC)));
                    }

                },
                ByteTransformer.Band.MIXIN, 0);
        loader.register(new ClassTransformer() {

            @Override
            public String id() {
                return "post";
            }

            @Override
            public boolean handles(ClassTarget target) {
                return target.name().equals("game/Base");
            }

            @Override
            public void transform(ClassTarget target, ClassEditor editor) {
                assertThat(editor.view().fields()).extracting(field -> field.name()).contains("pre", "mixed");
                editor.addField("post", Descriptor.INT, Access.PUBLIC);
            }

        });

        assertThatIllegalStateException()
                .isThrownBy(() -> loader.register(transformer("invalid", Set.of("pre"), Set.of(), new ArrayList<>(),
                        _ -> { })))
                .withMessageContaining("conflicts with the Mixin stage order");
        assertThat(Class.forName("game.Base", false, loader).getFields())
                .extracting(Field::getName)
                .containsExactlyInAnyOrder("pre", "mixed", "post");
    }

    @Test
    void targetedClassTransformersSkipUnrelatedClassesAndKeepOrderWithWildcards() throws Exception {
        List<String> order = new ArrayList<>();
        AtomicInteger unrelatedChecks = new AtomicInteger();
        record Recording(String id,
                ClassTransformer.Stage stage,
                @Nullable Set<String> targets,
                Set<String> after,
                Runnable checked,
                List<String> order) implements ClassTransformer {

            @Override
            public boolean handles(ClassTarget target) {
                checked.run();
                return target.name().equals("game/Left");
            }

            @Override
            public void transform(ClassTarget target, ClassEditor editor) {
                order.add(id + ":" + target.name());
            }

        }
        Set<String> left = Set.of("game/Left");
        loader.register(new Recording("targeted-pre", ClassTransformer.Stage.BEFORE_MIXIN, left, Set.of(),
                unrelatedChecks::incrementAndGet, order));
        loader.register(new Recording("wildcard-pre", ClassTransformer.Stage.BEFORE_MIXIN, null, Set.of("targeted-pre"),
                () -> { }, order));
        loader.register(new Recording("targeted-post", ClassTransformer.Stage.AFTER_MIXIN, left,
                Set.of("wildcard-post"), () -> { }, order));
        loader.register(new Recording("wildcard-post", ClassTransformer.Stage.AFTER_MIXIN, null, Set.of(), () -> { },
                order));

        Class.forName("game.Shape", false, loader);
        Class.forName("game.Right", false, loader);
        assertThat(unrelatedChecks.get()).isZero();

        Class.forName("game.Left", false, loader);
        assertThat(unrelatedChecks.get()).isEqualTo(1);
        assertThat(order).containsExactly("targeted-pre:game/Left", "wildcard-pre:game/Left", "wildcard-post:game/Left",
                "targeted-post:game/Left");
    }

    @Test
    void shapesFollowWhatThePipelineProduced() throws Exception {
        loader.register(transformer("shape", Set.of(), Set.of(), new ArrayList<>(), editor -> editor.addField("added",
                        Descriptor.INT, Access.PUBLIC)));
        assertThat(loader.shape("game/Left")).isNull();

        loader.read("game/Left");

        assertThat(loader.shape("game/Left").fields()).extracting(ClassInfo.Member::name).contains("added");
        assertThat(loader.shape("game/Left").header().superName()).isEqualTo("game/Base");
    }

    @Test
    void stackMapsResolveGameTypesFromBytes() throws Exception {
        String left = "game/Left";
        String right = "game/Right";
        loader.register(transformer("pick", Set.of(), Set.of(), new ArrayList<>(), editor -> editor.addMethod("pick",
                        Descriptor.method(Descriptor.OBJECT, Descriptor.BOOLEAN), Access.PUBLIC | Access.STATIC,
                        code -> {
                            LabelRef other = code.newLabel();
                            LabelRef end = code.newLabel();
                            code.iload(0)
                                    .ifEq(other)
                                    .newObject(left)
                                    .dup()
                                    .invokeConstructor(left, Descriptor.VOID_METHOD)
                                    .gotoLabel(end)
                                    .bind(other)
                                    .newObject(right)
                                    .dup()
                                    .invokeConstructor(right, Descriptor.VOID_METHOD)
                                    .bind(end)
                                    .areturn();
                        })));

        Class<?> base = Class.forName("game.Base", true, loader);

        assertThat(base.getMethod("pick", boolean.class)
                        .invoke(null, false)
                        .getClass()
                        .getName()).isEqualTo("game.Right");
    }

    @Test
    void failedTransformNamesTheTransformer() {
        loader.register(new ClassTransformer() {

            public String id() {
                return "broken";
            }

            public boolean handles(ClassTarget target) {
                return true;
            }

            public void transform(ClassTarget target, ClassEditor editor) {
                throw new IllegalStateException("boom");
            }

        });
        assertThatExceptionOfType(ClassNotFoundException.class)
                .isThrownBy(() -> Class.forName("game.Left", false, loader))
                .withMessageContaining("'broken'")
                .withMessageContaining("game.Left");
    }

    @Test
    void classStagesInterleaveWithByteStepsInBandOrder() throws Exception {
        List<String> calls = new CopyOnWriteArrayList<>();
        loader.register(ClassTransformer.named("default").edit((target, editor) -> calls.add("default")));
        loader.register(ClassTransformer.named("middle").beforeLast().edit((target, editor) -> calls.add("middle")));
        loader.register(step("last", calls, null), ByteTransformer.Band.LAST, 0);
        loader.register(step("in-mixin", calls, null), ByteTransformer.Band.MIXIN, 0);
        loader.register(step("late", calls, null), ByteTransformer.Band.BEFORE_MIXIN, 1001);
        loader.register(step("early", calls, null), ByteTransformer.Band.BEFORE_MIXIN, -10);
        loader.register(step("tied", calls, null), ByteTransformer.Band.AFTER_MIXIN, 0);
        loader.register(step("after", calls, null), ByteTransformer.Band.AFTER_MIXIN, 0);

        assertThatIllegalStateException()
                .isThrownBy(() -> loader.register(ClassTransformer.named("invalid")
                                .beforeLast()
                                .after("default")
                                .edit(editor -> { })))
                .withMessageContaining("default");

        Class.forName("game.Base", false, loader);
        assertThat(calls).containsExactly("early", "late", "in-mixin", "tied", "after", "middle", "last", "default");

        calls.clear();
        loader.read("game/Left");
        assertThat(calls).containsExactly("early", "late", "tied", "after", "middle", "last", "default");
    }

    @Test
    void parallelLoadsAgreeOnOneClassAndRunEachByteStepOnce() throws Exception {
        AtomicInteger runs = new AtomicInteger();
        loader.register(step("count", new ArrayList<>(), name -> {
                    if (name.equals("game/Right")) {
                        runs.incrementAndGet();
                    }
                }),
                ByteTransformer.Band.BEFORE_MIXIN, 0);
        Callable<Class<?>> load = () -> Class.forName("game.Right", false, loader);
        try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
            List<Future<Class<?>>> futures = pool.invokeAll(IntStream.range(0, 32).mapToObj(_ -> load).toList());
            Class<?> first = futures.getFirst().get();
            for (Future<Class<?>> future : futures) {
                assertThat(future.get()).isSameAs(first);
            }
        }
        assertThat(runs.get()).isEqualTo(1);
    }

    @Test
    void nestedLoadsWorkAndSelfLoadsFail() throws Exception {
        loader.register(step("nested", new ArrayList<>(), name -> {
                    if (name.equals("game/Right")) {
                        load("game.Base");
                    }
                    if (name.equals("game/Left")) {
                        load("game.Left");
                    }
                }),
                ByteTransformer.Band.BEFORE_MIXIN, 0);

        assertThat(Class.forName("game.Right", false, loader).getName()).isEqualTo("game.Right");
        assertThatExceptionOfType(ClassNotFoundException.class)
                .isThrownBy(() -> Class.forName("game.Left", false, loader))
                .withRootCauseInstanceOf(ClassCircularityError.class);
    }

    @Test
    void mixinReadsOfTheirOwnTargetSeeTheBytesMixinStartedFrom() throws Exception {
        byte[] stored = loader.read("game/Left");
        AtomicReference<byte[]> seen = new AtomicReference<>();
        loader.register(step("mixin", new ArrayList<>(), name -> {
                    if (name.equals("game/Left")) {
                        try {
                            seen.set(loader.read("game/Left"));
                        } catch (IOException e) {
                            throw new UncheckedIOException(e);
                        }
                    }
                }),
                ByteTransformer.Band.MIXIN, 0);

        assertThat(Class.forName("game.Left", false, loader).getName()).isEqualTo("game.Left");
        assertThat(seen.get()).isEqualTo(stored);
    }

    @Test
    void mixinCanReadAnEventSubclassWhileTransformingItsParent() throws Exception {
        String event = Event.class.getName().replace('.', '/');
        Path events = jar(dir.resolve("events.jar"), null, Map.of("game/BaseEvent.class", type("game/BaseEvent",
                                Event.class.describeConstable().orElseThrow(), false),
                        "game/ChildEvent.class", type("game/ChildEvent", ClassDesc.ofInternalName("game/BaseEvent"),
                                false)));
        GameLoader eventLoader = new GameLoader(Bedrock.scan(BedrockTest.launch(dir), List.of(events),
                        ScalaProvider::provide),
                dir, Set.of(), getClass().getClassLoader(), name -> !name.startsWith("game/"));
        eventLoader.legacySlot(ByteTransformer.Band.BEFORE_MIXIN, 0);

        // Asks the loader about the hierarchy mid-transform, as legacy event transformers in mods do
        eventLoader.registerTransformer((IClassTransformer) (name, transformedName, bytes) -> {
                    if (bytes == null || !name.startsWith("game.")) {
                        return bytes;
                    }
                    ClassModel model = ClassFile.of().parse(bytes);
                    String parent = model.superclass().orElseThrow().asInternalName();
                    if (!eventLoader.isClassOrSubclass(parent, event)) {
                        return bytes;
                    }
                    return ClassFile.of()
                            .transformClass(model, ClassTransform.endHandler(builder -> builder.withField("marker",
                                            ConstantDescs.CD_int, ClassFile.ACC_PUBLIC)));
                });
        AtomicReference<byte[]> seen = new AtomicReference<>();
        eventLoader.register(step("mixin", new ArrayList<>(), name -> {
                    if (name.equals("game/BaseEvent")) {
                        try {
                            seen.set(eventLoader.read("game/ChildEvent"));
                        } catch (IOException e) {
                            throw new UncheckedIOException(e);
                        }
                    }
                }),
                ByteTransformer.Band.MIXIN, 0);

        assertThat(Class.forName("game.BaseEvent", false, eventLoader).getSuperclass()).isSameAs(Event.class);
        assertThat(eventLoader.isClassLoaded("game.ChildEvent")).isFalse();
        assertThat(ClassFile.of().parse(seen.get()).fields()).anyMatch(field -> field.fieldName()
                .equalsString("marker"));
    }

    @Test
    void aLegacyTransformerCanProvideAMissingClass() throws Exception {
        Map<String, byte[]> written = new HashMap<>();
        loader.registerTransformer((IClassTransformer) (name, transformedName, bytes) -> bytes.clone());
        loader.registerTransformer((IClassTransformer) (name, transformedName, bytes) -> written.getOrDefault(name,
                        bytes));

        assertThatThrownBy(() -> loader.loadClass("game.Written")).isInstanceOf(ClassNotFoundException.class);
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, "game/Written", null, "java/lang/Object", null);
        MethodVisitor answer = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "answer", "()I", null, null);
        answer.visitIntInsn(Opcodes.BIPUSH, 42);
        answer.visitInsn(Opcodes.IRETURN);
        written.put("game.Written", writer.toByteArray());
        assertThat(loader.loadClass("game.Written").getMethod("answer").invoke(null)).isEqualTo(42);
    }

    @Test
    void legacyTransformersWithoutAVerdictRunOneAtATime() throws Exception {
        AtomicReference<Thread> owner = new AtomicReference<>();
        AtomicBoolean overlapped = new AtomicBoolean();
        ThreadLocal<int[]> depth = ThreadLocal.withInitial(() -> new int[1]);
        loader.registerTransformer((IClassTransformer) (name, transformedName, bytes) -> {
                    if (depth.get()[0]++ == 0 && !owner.compareAndSet(null, Thread.currentThread())) {
                        overlapped.set(true);
                    }
                    if (name.equals("game.Right")) {
                        // A nested load runs the transformer again on this thread, while another may wait on its class
                        load("game.Shape");
                    }
                    try {
                        Thread.sleep(20);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    if (--depth.get()[0] == 0) {
                        owner.compareAndSet(Thread.currentThread(), null);
                    }
                    return bytes;
                });

        try (ExecutorService pool = Executors.newFixedThreadPool(4)) {
            for (Future<Class<?>> future : pool.invokeAll(Stream.of("game.Left", "game.Right", "game.Base",
                            "game.Shape")
                            .<Callable<Class<?>>>map(name -> () -> Class.forName(name, false, loader))
                            .toList())) {
                future.get();
            }
        }

        assertThat(overlapped).isFalse();
    }

    /**
     * Mixin asks about every class in one monitor, and reads other classes while it is in there.
     */
    @Test
    void aThreadInMixinPassesALegacyTransformerThatWaitsForMixin() throws Exception {
        Object monitor = new Object();
        CountDownLatch inLegacy = new CountDownLatch(1);
        CountDownLatch inMixin = new CountDownLatch(1);
        loader.registerTransformer((IClassTransformer) (name, transformedName, bytes) -> {
                    if (name.equals("game.Left")) {
                        inLegacy.countDown();
                        await(inMixin);
                        // The thread in Mixin asks for the lock before this one blocks
                        LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(50));
                        load("game.Shape");
                    }
                    return bytes;
                });
        loader.register(new ByteTransformer() {

                    public String id() {
                        return "mixin";
                    }

                    public boolean handles(ClassTarget target) {
                        synchronized (monitor) {
                            return target.name().equals("game/Base");
                        }
                    }

                    public byte[] transform(String className, byte[] bytes) {
                        synchronized (monitor) {
                            inMixin.countDown();
                            try {
                                loader.read("game/Right");
                            } catch (IOException e) {
                                throw new UncheckedIOException(e);
                            }
                            return bytes;
                        }
                    }

                },
                ByteTransformer.Band.MIXIN, 0);

        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<Class<?>> legacy = pool.submit(() -> Class.forName("game.Left", false, loader));
            Future<Class<?>> mixin = pool.submit(() -> {
                await(inLegacy);
                return Class.forName("game.Base", false, loader);
            });
            assertThat(mixin.get(5, TimeUnit.SECONDS).getName()).isEqualTo("game.Base");
            assertThat(legacy.get(5, TimeUnit.SECONDS).getName()).isEqualTo("game.Left");
        }
    }

    /**
     * It blocks on a third thread's monitor, then waits for a class the other thread is transforming. Either thread may
     * transform that class, and the transformer sees it once.
     */
    @Test
    void aLegacyTransformerThatWaitsKeepsOtherThreadsOut() throws Exception {
        Object monitor = new Object();
        CountDownLatch inLegacy = new CountDownLatch(1);
        AtomicReference<Thread> holder = new AtomicReference<>();
        AtomicBoolean overlapped = new AtomicBoolean();
        AtomicInteger shapes = new AtomicInteger();
        loader.registerTransformer((IClassTransformer) (name, transformedName, bytes) -> {
                    if (name.equals("game.Left")) {
                        holder.set(Thread.currentThread());
                        inLegacy.countDown();
                        synchronized (monitor) {
                            load("game.Shape");
                        }
                        holder.set(null);
                    } else if (holder.get() != null && holder.get() != Thread.currentThread()) {
                        overlapped.set(true);
                    }
                    if (name.equals("game.Shape")) {
                        shapes.incrementAndGet();
                    }
                    return bytes;
                });

        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<Class<?>> left;
            Future<Class<?>> shape;
            synchronized (monitor) {
                left = pool.submit(() -> Class.forName("game.Left", false, loader));
                await(inLegacy);
                shape = pool.submit(() -> Class.forName("game.Shape", false, loader));
                Thread.sleep(100);
            }
            left.get();
            shape.get();
        }

        assertThat(overlapped).isFalse();
        assertThat(shapes).hasValue(1);
    }

    /**
     * One thread initializes a class that needs another one, whose transformer needs that initializer.
     */
    @Test
    void aDeadlockOverAClassInitializerEnds() throws Exception {
        loader.registerGeneratedClasses(Map.of("game.Config", initializer("game.Config", "game.Left")));
        CountDownLatch transforming = new CountDownLatch(1);
        FutureTask<Class<?>> left = new FutureTask<>(() -> Class.forName("game.Left", false, loader));
        FutureTask<Class<?>> config = new FutureTask<>(() -> {
            await(transforming);
            return Class.forName("game.Config", true, loader);
        });
        // Daemons, so a deadlock that stays fails this test and doesn't hold up the JVM
        Thread initializing = Thread.ofPlatform().daemon().unstarted(config);
        loader.register(step("config", new ArrayList<>(), name -> {
                    if (!name.equals("game/Left") || Thread.currentThread() == initializing) {
                        return;
                    }
                    transforming.countDown();
                    while (Arrays.stream(initializing.getStackTrace())
                            .noneMatch(frame -> frame.getClassName().equals("game.Config"))) {
                        LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
                    }
                    try {
                        Class.forName("game.Config", true, loader);
                    } catch (ClassNotFoundException e) {
                        throw new IllegalStateException(e);
                    }
                }),
                ByteTransformer.Band.BEFORE_MIXIN, 0);

        Thread.ofPlatform().daemon().start(left);
        initializing.start();

        assertThat(config.get(5, TimeUnit.SECONDS).getName()).isEqualTo("game.Config");
        assertThat(left.get(5, TimeUnit.SECONDS).getName()).isEqualTo("game.Left");
    }

    /**
     * A legacy transformer needs a class that another thread is initializing, and that initializer loads a class the same
     * transformer has to see.
     */
    @Test
    void aDeadlockOverALegacyTransformersHelperEnds() throws Exception {
        loader.registerGeneratedClasses(Map.of("game.Helper", initializer("game.Helper", "game.Left")));
        CountDownLatch transforming = new CountDownLatch(1);
        FutureTask<Class<?>> helper = new FutureTask<>(() -> {
            await(transforming);
            return Class.forName("game.Helper", true, loader);
        });
        Thread initializing = Thread.ofPlatform().daemon().unstarted(helper);
        loader.registerTransformer((IClassTransformer) (name, transformedName, bytes) -> {
                    if (name.equals("game.Shape")) {
                        load("game.Helper");
                        transforming.countDown();
                        while (Arrays.stream(initializing.getStackTrace())
                                .noneMatch(frame -> frame.getClassName().equals("game.Helper"))) {
                            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
                        }
                        initialize("game.Helper");
                    }
                    return bytes;
                });
        FutureTask<Class<?>> shape = new FutureTask<>(() -> Class.forName("game.Shape", false, loader));

        Thread.ofPlatform().daemon().start(shape);
        initializing.start();

        assertThat(helper.get(5, TimeUnit.SECONDS).getName()).isEqualTo("game.Helper");
        assertThat(shape.get(5, TimeUnit.SECONDS).getName()).isEqualTo("game.Shape");
    }

    /**
     * The transformer's helper loads a class while it initializes, which asks Mixin. The thread in Mixin runs the same
     * transformer and needs that helper.
     *
     * @param classes {@code game.Helper}, which loads {@code game.Left} before it is ready, and what it needs
     * @param known   whether the game loader holds the classes
     * @param child   whether a child of the game loader defines them
     */
    @ParameterizedTest
    @MethodSource("helpers")
    void aDeadlockOverAHelperAThreadInMixinNeedsEnds(Map<String, byte[]> classes, boolean known, boolean child)
            throws Exception {
        if (known) {
            loader.registerGeneratedClasses(classes);
        }
        ClassLoader helpers = child ? new Scripts(loader, classes, _ -> { }) : loader;
        CountDownLatch asking = new CountDownLatch(1);
        CountDownLatch inMixin = new CountDownLatch(1);
        FutureTask<Class<?>> shape = new FutureTask<>(() -> Class.forName("game.Shape", false, loader));
        Thread ahead = Thread.ofPlatform().daemon().unstarted(shape);
        loader.registerTransformer((IClassTransformer) (name, transformedName, bytes) -> {
                    if (name.equals("game.Shape") || name.equals("game.Right")) {
                        initialize("game.Helper", helpers);
                    }
                    return bytes;
                });
        loader.register(new ByteTransformer() {

                    public String id() {
                        return "early";
                    }

                    public boolean handles(ClassTarget target) {
                        if (Thread.currentThread() == ahead
                                && !Set.of("game/Shape", "game/Helper", "game/Parent").contains(target.name())) {
                            asking.countDown();
                            GameLoaderTest.await(inMixin);
                        }
                        return false;
                    }

                    public byte[] transform(String className, byte[] bytes) {
                        return bytes;
                    }

                },
                ByteTransformer.Band.BEFORE_MIXIN, 0);
        loader.register(step("mixin", new CopyOnWriteArrayList<>(), null), ByteTransformer.Band.MIXIN, 0);
        FutureTask<Class<?>> right = new FutureTask<>(() -> {
            await(asking);
            loader.inMixin(() -> {
                inMixin.countDown();
                load("game.Right");
            });
            return Class.forName("game.Right", false, loader);
        });

        // Daemons, so a deadlock that stays fails this test and doesn't hold up the JVM
        ahead.start();
        Thread.ofPlatform().daemon().start(right);

        assertThat(right.get(5, TimeUnit.SECONDS).getName()).isEqualTo("game.Right");
        assertThat(shape.get(5, TimeUnit.SECONDS).getName()).isEqualTo("game.Shape");
    }

    /**
     * One thread initializes a child loader's class and waits for Mixin. The thread in Mixin waits for another class of that
     * loader, which a third thread initializes.
     */
    @Test
    void aThreadWaitsForMixinWhileTheOtherNeedsAThirdThreadsInitializer() throws Exception {
        List<String> calls = new CopyOnWriteArrayList<>();
        loader.register(step("mixin", calls, null), ByteTransformer.Band.MIXIN, 0);
        CountDownLatch slow = new CountDownLatch(1);
        CountDownLatch initializing = new CountDownLatch(1);
        CountDownLatch inMixin = new CountDownLatch(1);
        ClassLoader scripts = new Scripts(loader, Map.of("script.Mine", initializer("script.Mine", "game.Shape"),
                        "script.Other", initializer("script.Other", "script.Slow"), "script.Slow", type("script/Slow",
                                ConstantDescs.CD_Object, false)),
                name -> {
                    if (name.equals("script.Slow")) {
                        initializing.countDown();
                        await(slow);
                    }
                });
        Callable<Class<?>> other = () -> Class.forName("script.Other", true, scripts);

        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<Class<?>> third = pool.submit(other);
            await(initializing);
            Future<?> mixin = pool.submit(() -> loader.inMixin(() -> {
                inMixin.countDown();
                try {
                    other.call();
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }));
            await(inMixin);
            FutureTask<Class<?>> mine = new FutureTask<>(() -> Class.forName("script.Mine", true, scripts));
            Thread waiting = Thread.ofPlatform().daemon().start(mine);
            while (Arrays.stream(waiting.getStackTrace())
                    .noneMatch(frame -> frame.getMethodName().equals("acquireMixin"))) {
                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
            }
            // Long enough for two checks
            Thread.sleep(500);
            assertThat(waiting.getStackTrace())
                    .filteredOn(frame -> frame.getMethodName().equals("acquireMixin"))
                    .hasSize(1);
            slow.countDown();
            third.get(5, TimeUnit.SECONDS);
            mixin.get(5, TimeUnit.SECONDS);
            mine.get(5, TimeUnit.SECONDS);
        } finally {
            slow.countDown();
        }

        assertThat(calls).containsExactly("mixin");
    }

    @Test
    void legacyTransformersSkipExcludedClasses() throws Exception {
        List<String> calls = new CopyOnWriteArrayList<>();
        loader.registerTransformer((IClassTransformer) (name, transformedName, bytes) -> {
                    calls.add(name);
                    return bytes;
                });
        loader.addTransformerExclusion("game.Ri");

        Class.forName("game.Left", false, loader);
        Class.forName("game.Right", false, loader);

        assertThat(calls).containsExactly("game.Left", "game.Base");
        assertThat(loader.getTransformers()).hasSize(1);
        assertThat(loader.isExcluded("game.Right")).isTrue();
    }

    @Test
    @SuppressWarnings("unchecked")
    void reflectedExclusionSetsAreLiveViews() {
        ImagineBreaker breaker = Index.get();
        Set<String> transformer = (Set<String>) breaker.get(loader, breaker.declaredField(LaunchClassLoader.class,
                        "transformerExceptions"));
        Set<String> classLoader = (Set<String>) breaker.get(loader, breaker.declaredField(LaunchClassLoader.class,
                        "classLoaderExceptions"));

        loader.addTransformerExclusion("game.Ri");
        assertThat(transformer).contains("game.Ri");
        assertThat(transformer.remove("game.Ri")).isTrue();
        assertThat(loader.isExcluded("game.Right")).isFalse();

        assertThat(transformer.add("game.Le")).isTrue();
        assertThat(loader.isExcluded("game.Left")).isTrue();

        loader.addTransformerExclusion("game.Lo", "game.Owner", true);
        assertThat(transformer.remove("game.Lo")).isFalse();
        assertThat(loader.isExcluded("game.Lock")).isTrue();

        assertThat(classLoader.add("game.Sh")).isTrue();
        assertThat(classLoader).containsExactly("game.Sh");
        assertThat(classLoader.remove("game.Sh")).isFalse();
        assertThat(loader.isClassLoaderExcluded("game.Shape")).isTrue();
    }

    @Test
    @SuppressWarnings("unchecked")
    void soundEngineAndSideTransformersTargetOnlyRelevantClasses() throws Exception {
        ClassDesc sideOnly = SideOnly.class.describeConstable().orElseThrow();
        ClassDesc sideEnum = Side.class.describeConstable().orElseThrow();
        Annotation clientOnly = Annotation.of(sideOnly, java.lang.classfile.AnnotationElement.of("value",
                        java.lang.classfile.AnnotationValue.ofEnum(sideEnum, "CLIENT")));
        byte[] classAnnotated = ClassFile.of()
                .build(ClassDesc.ofInternalName("game/ClassSided"),
                        builder -> builder.with(RuntimeVisibleAnnotationsAttribute.of(clientOnly)));
        byte[] memberAnnotated = ClassFile.of()
                .build(ClassDesc.ofInternalName("game/MemberSided"), builder -> builder.withMethod("clientHook",
                                ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC,
                                method -> method.with(RuntimeVisibleAnnotationsAttribute.of(clientOnly))
                                        .withCode(code -> code.return_())));
        byte[] plain = type("game/Plain", ConstantDescs.CD_Object, false);
        Path jarFile = jar(dir.resolve("sided.jar"), null, Map.of("game/ClassSided.class", classAnnotated,
                        "game/MemberSided.class", memberAnnotated, "game/Plain.class", plain));
        SourceIndex index = Bedrock.scan(BedrockTest.launch(dir), List.of(jarFile), ScalaProvider::provide);
        GameLoader loader = new GameLoader(index, dir, Set.of(), getClass().getClassLoader(),
                name -> !name.startsWith("game/"));

        Method defaultFilter = GameLoader.class.getDeclaredMethod("defaultFilter", IClassTransformer.class);
        defaultFilter.setAccessible(true);

        Predicate<ClassTarget> soundFilter = (Predicate<ClassTarget>) defaultFilter.invoke(loader,
                new SoundEngineFixTransformer());
        assertThat(soundFilter.test(targetOf(index, "paulscode/sound/Source"))).isTrue();
        assertThat(soundFilter.test(targetOf(index, "paulscode/sound/Library"))).isTrue();
        assertThat(soundFilter.test(targetOf(index, "paulscode/sound/StreamThread"))).isTrue();
        assertThat(soundFilter.test(targetOf(index, "paulscode/sound/Other"))).isFalse();
        assertThat(soundFilter.test(targetOf(index, "game/Plain"))).isFalse();

        Predicate<ClassTarget> sideFilter = (Predicate<ClassTarget>) defaultFilter.invoke(loader,
                new SideTransformer());
        assertThat(sideFilter.test(targetOf(index, "game/ClassSided"))).isTrue();
        assertThat(sideFilter.test(targetOf(index, "game/MemberSided"))).isTrue();
        assertThat(sideFilter.test(targetOf(index, "game/Plain"))).isFalse();
        assertThat(sideFilter.test(targetOf(index, "game/Unindexed"))).isTrue();
    }

    @Test
    void bootPackagesAndClassesDefineOnTheSharedLoader() throws Exception {
        ClassDesc boot = Boot.class.describeConstable().orElseThrow();
        Consumer<ClassBuilder> annotate = builder -> builder.with(RuntimeInvisibleAnnotationsAttribute.of(
                Annotation.of(boot)));
        Path marked = jar(dir.resolve("boot.jar"), null, Map.of("booted/package-info.class", ClassFile.of()
                                .build(ClassDesc.ofInternalName("booted/package-info"), annotate),
                        "booted/Shared.class", type("booted/Shared", ConstantDescs.CD_Object, false),
                        "booted/sub/Game.class", type("booted/sub/Game", ConstantDescs.CD_Object, false),
                        "bootedlike/Game.class", type("bootedlike/Game", ConstantDescs.CD_Object, false),
                        "other/Kept.class", ClassFile.of().build(ClassDesc.ofInternalName("other/Kept"), annotate)));
        GameLoader loader = BedrockTest.loader(dir, marked);

        assertThat(Class.forName("booted.Shared", false, loader).getClassLoader()).isSameAs(loader.getParent());
        assertThat(Class.forName("booted.sub.Game", false, loader).getClassLoader()).isSameAs(loader.getParent());
        assertThat(Class.forName("bootedlike.Game", false, loader).getClassLoader()).isSameAs(loader);
        assertThat(loader.isClassLoaderExcluded("other.Kept")).isTrue();
        assertThat(loader.isClassLoaderExcluded("other.Kept$Inner")).isTrue();
        assertThat(loader.isClassLoaderExcluded("other.KeptNot")).isFalse();
    }

    @Test
    void classLoaderExclusionsDefineOnTheSharedLoader() throws Exception {
        List<String> calls = new CopyOnWriteArrayList<>();
        loader.registerTransformer((IClassTransformer) (name, transformedName, bytes) -> {
                    calls.add(name);
                    return bytes;
                });
        Class<?> left = Class.forName("game.Left", false, loader);
        loader.addClassLoaderExclusion("game.");

        Class<?> shape = Class.forName("game.Shape", false, loader);
        assertThat(shape.getClassLoader()).isSameAs(loader.getParent());
        assertThat(shape.getClassLoader().getName()).isEqualTo("cleanroom-shared");
        assertThat(loader.findClass("game.Shape")).isSameAs(shape);
        assertThat(calls).doesNotContain("game.Shape");
        assertThat(shape.getPackage().getImplementationVersion()).isEqualTo("1.2.3");
        // No transformer runs on it, so its own new File(location.toURI()) has to work
        URL location = shape.getProtectionDomain().getCodeSource().getLocation();
        assertThat(new File(location.toURI())).isEqualTo(game.toFile());
        assertThat(shape.getResource("/data.txt")).isNotNull();
        assertThat(loader.isClassLoaderExcluded("game.Shape")).isTrue();
        assertThat(loader.isExcluded("game.Shape")).isFalse();

        // Defined before the exclusion arrived, so it stays where it is
        assertThat(Class.forName("game.Left", false, loader)).isSameAs(left);
        assertThat(left.getClassLoader()).isSameAs(loader);
    }

    @Test
    void launchClassLoaderFacadeAnswersFromTheIndex() throws Exception {
        assertThat(loader.getClassBytes("game.Left")).isEqualTo(type("game/Left", ClassDesc.ofInternalName("game/Base"),
                false));
        assertThat(loader.getClassBytes("game.Missing")).isNull();
        assertThat(loader.getSources()).contains(game.toUri().toURL(), mod.toUri().toURL());
        assertThat(loader.isClassExist("game.Shape")).isTrue();
        assertThat(loader.isClassLoaded("game.Shape")).isFalse();

        loader.addURL(mod.toUri().toURL());
        loader.addURL(dir.resolve("missing.jar").toUri().toURL());
        Path other = Files.createFile(dir.resolve("other.jar"));
        assertThatExceptionOfType(UnsupportedOperationException.class).isThrownBy(() -> loader.addURL(other.toUri()
                        .toURL()));
    }

    @Test
    void legacyTransformersTakeTheSlotTheyRegisterIn() throws Exception {
        List<String> calls = new CopyOnWriteArrayList<>();
        loader.registerTransformer((IClassTransformer) (name, transformedName, bytes) -> {
                    calls.add("late " + GameLoader.beforeRename());
                    return bytes;
                });
        loader.legacySlot(ByteTransformer.Band.BEFORE_MIXIN, Integer.MIN_VALUE);
        loader.registerTransformer((IClassTransformer) (name, transformedName, bytes) -> {
                    calls.add("constructor " + GameLoader.beforeRename());
                    return bytes;
                });
        loader.legacySlot(ByteTransformer.Band.BEFORE_MIXIN, 1001);
        loader.registerTransformer((IClassTransformer) (name, transformedName, bytes) -> {
                    calls.add("after-rename " + GameLoader.beforeRename());
                    return bytes;
                });
        loader.installRename(new Rename(calls, Map.of()));
        loader.legacySlot(ByteTransformer.Band.BEFORE_MIXIN, 1000);
        loader.registerTransformer((IClassTransformer) (name, transformedName, bytes) -> {
                    calls.add("at-rename " + GameLoader.beforeRename());
                    return bytes;
                });

        Class.forName("game.Shape", false, loader);

        assertThat(calls).containsExactly("constructor true", "cleanroom:rename", "at-rename false",
                "after-rename false", "late false");
        assertThat(GameLoader.beforeRename()).isFalse();
    }

    @Test
    void renamedNamesFindTheirStoredBytes() throws Exception {
        List<String> names = new CopyOnWriteArrayList<>();
        loader.installRename(new Rename(new CopyOnWriteArrayList<>(), Map.of("game/Shape", "game/Form")));
        loader.registerTransformer((IClassTransformer) (name, transformedName, bytes) -> {
                    names.add(name + " " + transformedName);
                    return bytes;
                });

        Class<?> form = Class.forName("game.Form", false, loader);

        assertThat(form.getName()).isEqualTo("game.Form");
        assertThat(loader.untransformName("game.Form")).isEqualTo("game.Shape");
        assertThat(loader.getClassBytes("game.Shape")).isNotNull();
        assertThat(loader.getClassBytes("game.Form")).isNull();
        assertThat(names).containsExactly("game.Shape game.Form");
    }

    @Test
    void binaryPatchesApplyAddAndRemoveByStoredName() throws Exception {
        byte[] base = type("game/Base", ConstantDescs.CD_Object, false);
        byte[] left = type("game/Left", ClassDesc.ofInternalName("game/Base"), false);
        Path root = dir.resolve("production");
        Path patched = jar(root.resolve("game.jar"), null, Map.of("game/Base.class", base, "game/Left.class", left,
                        "game/Shape.class", type("game/Shape", ConstantDescs.CD_Object, true), "game/Tampered.class",
                        type("game/Tampered", ConstantDescs.CD_Object, false), "binpatches.zip", zip(Map.of(
                                "binpatch/client/game/Left.class.binpatch", patch(left, type("game/Left",
                                                ConstantDescs.CD_Object, false)),
                                "binpatch/client/game/Tampered.class.binpatch", patch(base, base),
                                "binpatch/client/game/Missing.class.binpatch", patch(base, base),
                                "binpatch/client/game/Added.class.add", type("game/Added",
                                        ClassDesc.ofInternalName("game/Base"), false),
                                "binpatch/client/META-INF/binpatch-removed.txt",
                                "game/Shape.class\n".getBytes(StandardCharsets.UTF_8)))));
        SourceIndex index = Bedrock.scan(BedrockTest.launch(root), List.of(patched), ScalaProvider::provide);
        GameLoader production = new GameLoader(index, root, Set.of(), getClass().getClassLoader(),
                name -> name.startsWith("com/cleanroommc/test/boot/"));

        assertThat(index.deobfuscated()).isFalse();
        assertThat(index.header("game/Base")).isNotNull();
        assertThat(index.header("game/Left").superName()).isEqualTo("java/lang/Object");
        assertThat(index.info("game/Added").header().superName()).isEqualTo("game/Base");
        assertThat(Class.forName("game.Left", false, production).getSuperclass()).isSameAs(Object.class);
        assertThat(Class.forName("game.Added", false, production).getSuperclass().getName()).isEqualTo("game.Base");
        assertThatExceptionOfType(ClassNotFoundException.class).isThrownBy(() -> Class.forName("game.Shape", false,
                production));
        assertThatExceptionOfType(ClassNotFoundException.class).isThrownBy(() -> Class.forName("game.Missing", false,
                production));
        assertThatIllegalStateException()
                .isThrownBy(() -> Class.forName("game.Tampered", false, production))
                .withMessageContaining("binary patch expects");
        System.setProperty("fml.ignorePatchDiscrepancies", "true");
        try {
            assertThat(Class.forName("game.Tampered", false, production).getName()).isEqualTo("game.Tampered");
        } finally {
            System.clearProperty("fml.ignorePatchDiscrepancies");
        }
    }

    private void load(String name) {
        try {
            Class.forName(name, false, loader);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    private void initialize(String name) {
        initialize(name, loader);
    }

    /**
     * A script engine's loader, which defines {@code classes} itself. The game loader doesn't know them.
     */
    private static final class Scripts extends ClassLoader {

        static {
            registerAsParallelCapable();
        }

        private final Map<String, byte[]> classes;
        private final Consumer<String> defining;

        Scripts(ClassLoader parent, Map<String, byte[]> classes, Consumer<String> defining) {
            super(parent);
            this.classes = classes;
            this.defining = defining;
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            byte[] bytes = classes.get(name);
            if (bytes == null) {
                return super.loadClass(name, resolve);
            }
            synchronized (getClassLoadingLock(name)) {
                Class<?> loaded = findLoadedClass(name);
                if (loaded == null) {
                    defining.accept(name);
                    loaded = defineClass(name, bytes, 0, bytes.length);
                }
                return loaded;
            }
        }

    }

    /**
     * Renames classes in {@code stored to runtime} and records its calls.
     */
    private record Rename(List<String> calls, Map<String, String> names) implements ByteTransformer,
            IClassNameTransformer {

        public String id() {
            return "cleanroom:rename";
        }

        public boolean handles(ClassTarget target) {
            return target.name().startsWith("game/");
        }

        public byte[] transform(String className, byte[] bytes) {
            calls.add(id());
            if (names.isEmpty()) {
                return bytes;
            }
            ClassWriter writer = new ClassWriter(0);
            new ClassReader(bytes).accept(new ClassRemapper(writer, new SimpleRemapper(names)), 0);
            return writer.toByteArray();
        }

        public String remapClassName(String name) {
            return names.getOrDefault(name.replace('.', '/'), name.replace('.', '/')).replace('/', '.');
        }

        public String unmapClassName(String name) {
            String internal = name.replace('.', '/');
            return names.entrySet()
                    .stream()
                    .filter(entry -> entry.getValue().equals(internal))
                    .map(Map.Entry::getKey)
                    .findFirst()
                    .orElse(internal)
                    .replace('/', '.');
        }

    }

}
