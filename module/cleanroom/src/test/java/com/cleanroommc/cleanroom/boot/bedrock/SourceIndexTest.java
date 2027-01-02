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

import com.cleanroommc.cleanroom.boot.scala.provider.ScalaProvider;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

import java.io.IOException;
import java.lang.annotation.ElementType;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.lang.classfile.Annotation;
import java.lang.classfile.ClassFile;
import java.lang.classfile.Signature;
import java.lang.classfile.attribute.DeprecatedAttribute;
import java.lang.classfile.attribute.MethodParameterInfo;
import java.lang.classfile.attribute.MethodParametersAttribute;
import java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute;
import java.lang.classfile.attribute.SignatureAttribute;
import java.lang.classfile.attribute.SourceFileAttribute;
import java.lang.classfile.constantpool.Utf8Entry;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.UnaryOperator;

import static com.cleanroommc.test.TestZips.bytes;
import static com.cleanroommc.test.TestZips.entry;
import static com.cleanroommc.test.TestZips.zip;
import static com.cleanroommc.test.strata.BedrockTest.launch;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class SourceIndexTest {

    private static final String CACHE = "cleanroom.bedrock.cache";
    private static final String HERE = SourceIndexTest.class.getName() + "$";

    @TempDir Path dir;

    private static String internal(Class<?> type) {
        return type.getName().replace('.', '/');
    }

    private static List<String> names(IndexQuery<ClassMatch, ?> query) {
        return query.stream().map(match -> match.name().replace(HERE, "")).toList();
    }

    private static String where(AnnotationMatch.Target target) {
        return switch (target) {
            case AnnotationMatch.Target.OnClass() -> "class";
            case AnnotationMatch.Target.OnField(var member) -> "field " + member.name();
            case AnnotationMatch.Target.OnMethod(var member) -> "method " + member.name();
            case AnnotationMatch.Target.OnParameter(var member, int at) -> "parameter " + at + " of " + member.name();
            case AnnotationMatch.Target.OnRecordComponent(var member) -> "record component " + member.name();
            case AnnotationMatch.Target.OnTypeUse(var member, _) -> "type use in " + member.name();
        };
    }

    /**
     * @return the constant pool index of the UTF-8 constant
     */
    private static int constant(byte[] bytes, byte[] utf8) {
        for (var entry : ClassFile.of().parse(bytes).constantPool()) {
            if (entry instanceof Utf8Entry text && text.equalsString(new String(utf8, StandardCharsets.UTF_8))) {
                return text.index();
            }
        }
        throw new AssertionError();
    }

    @BeforeEach
    @AfterEach
    void noCache() {
        System.setProperty(CACHE, "false");
    }

    @Test
    void annotationsAreFoundWhereverTheyAre() throws IOException {
        jar("mod", Everywhere.class, Mark.class);
        SourceIndex index = scan();

        assertThat(index.annotated(Mark.class))
                .extracting(match -> where(match.target()), match -> match.annotation().string("value"),
                        match -> match.outermost() == null ? null : match.outermost().name().replace(HERE, ""))
                .containsExactlyInAnyOrder(tuple("class", "one", "Marks"), tuple("class", "two", "Marks"), tuple(
                                "class", "held", "Holder"),
                        tuple("record component component", "component", null), tuple("field component", "component",
                                null),
                        tuple("method component", "component", null), tuple("parameter 0 of <init>", "component", null),
                        tuple("method method", null, null), tuple("parameter 1 of method", "parameter", null));
        assertThat(names(index.classes().annotatedWith(Mark.class))).containsExactly("Everywhere");
        assertThat(index.annotated(Mark.class).onMethods().onParameters())
                .extracting(match -> match.target().member().name())
                .containsExactlyInAnyOrder("component", "<init>", "method", "method");

        assertThat(index.annotated(Used.class).onTypeUses()).singleElement().satisfies(match -> {
            assertThat(where(match.target())).isEqualTo("type use in method");
            assertThat(((AnnotationMatch.Target.OnTypeUse) match.target()).use().inCode()).isTrue();
        });

        AnnotationMatch unset = index.annotated(Mark.class)
                .onMethods()
                .where(match -> match.target().member().name().equals("method"))
                .first()
                .orElseThrow();
        assertThat(unset.annotation().values()).isEmpty();
        assertThat(unset.complete().string("value")).isEqualTo("fallback");
        assertThat(unset.complete().constants("sides")).containsExactly("CLIENT", "SERVER");
    }

    @Test
    void searchesFindWhatThisSideLoadsUnlessAskedForMore() throws IOException {
        jar("first", Sided.class, ServerSide.class);
        jar("second", Sided.class);
        SourceIndex index = scan();
        SourceScan second = index.sources()
                .stream()
                .filter(scan -> scan.source().path().endsWith("second.jar"))
                .findFirst()
                .orElseThrow();

        assertThat(names(index.classes().annotatedWith(Mark.class))).containsExactly("Sided");
        assertThat(names(index.classes().annotatedWith(Mark.class).everySide())).containsExactly("ServerSide", "Sided");
        assertThat(names(index.classes().annotatedWith(Mark.class).everyCopy())).containsExactly("Sided", "Sided");
        assertThat(index.annotated(Mark.class).onFields())
                .extracting(match -> match.target().member().name())
                .containsExactly("client");
        assertThat(index.classes().in(second).any()).isFalse();
        assertThat(index.classes().in(second).everyCopy().first()).map(ClassMatch::loads).hasValue(false);
        assertThat(index.classes().under("com.cleanroommc.other").any()).isFalse();
        assertThat(index.classes().of("absent").any()).isFalse();
    }

    @Test
    void classesAreFoundByTheirAncestorsAndByWhatTheyUse() throws IOException {
        jar("api", Plugin.class, Base.class);
        jar("mod", Direct.class, Indirect.class, Uses.class);
        SourceIndex index = scan();

        ClassQuery plugins = index.classes().subtypesOf(Plugin.class);
        assertThat(names(plugins.concrete())).containsExactly("Direct", "Indirect");
        assertThat(names(plugins.mentioning("a literal"))).isEmpty();
        assertThat(names(plugins)).containsExactlyInAnyOrder("Base", "Direct", "Indirect");
        assertThat(names(index.classes().directSubtypesOf(Plugin.class))).containsExactlyInAnyOrder("Base", "Direct");
        assertThat(index.classes()
                        .subtypesOf(Plugin.class)
                        .where(match -> match.name().endsWith("$Indirect"))
                        .first()
                        .orElseThrow()
                        .construct(Plugin.class)
                        .id()).isEqualTo("indirect");

        assertThat(names(index.classes().referencing(Optional.class))).containsExactly("Uses");
        assertThat(names(index.classes().using(internal(Plugin.class), "id"))).containsExactly("Uses");
        assertThat(names(index.classes().using(Plugin.class.getName(), "id", "()I"))).isEmpty();
        assertThat(names(index.classes().mentioning("a literal"))).containsExactly("Uses");
        ClassUses uses = Objects.requireNonNull(index.uses(internal(Uses.class)));
        assertThat(uses.types())
                .contains("java/util/Optional", internal(Plugin.class), "java/lang/StringBuilder")
                .doesNotContain(internal(Uses.class));
        assertThat(uses.members()).contains(new ClassUses.MemberUse(internal(Plugin.class), "id",
                "()Ljava/lang/String;"));
        assertThat(uses.strings()).containsExactly("a literal");
    }

    @Test
    void obfuscatedClassesAnswerToTheNameTheyLoadUnder() throws IOException {
        ClassDesc stored = ClassDesc.of("aow");
        byte[] block = ClassFile.of().build(stored, _ -> { });
        byte[] child = ClassFile.of().build(ClassDesc.of("aox"), builder -> builder.withSuperclass(stored));
        byte[] modded = ClassFile.of()
                .build(ClassDesc.of("com.example.Modded"),
                        builder -> builder.withSuperclass(ClassDesc.of("net.minecraft.block.Child")));
        Files.createDirectories(dir.resolve("mods"));
        Files.write(dir.resolve("mods/mod.jar"), zip(Map.of("aow.class", block, "aox.class", child,
                        "com/example/Modded.class", modded)));
        Map<String, String> names = Map.of("aow", "net/minecraft/block/Block", "aox", "net/minecraft/block/Child");
        SourceIndex index = scan();
        index.game(SourceIndexTest.class.getClassLoader(),
                name -> names.entrySet()
                        .stream()
                        .filter(entry -> entry.getValue().equals(name))
                        .map(Map.Entry::getKey)
                        .findFirst()
                        .orElse(name),
                name -> names.getOrDefault(name, name));

        assertThat(names(index.classes().subtypesOf("net.minecraft.block.Block"))).containsExactly(
                "net.minecraft.block.Child", "com.example.Modded");
        assertThat(names(index.classes()
                        .under("net.minecraft")
                        .referencing("net.minecraft.block.Block"))).containsExactly("net.minecraft.block.Child");
    }

    @Test
    void aMalformedDetailCostsAClassNothingElse() {
        ClassDesc type = ClassDesc.of("com.example.Outer$Inner");
        byte[] bytes = ClassFile.of()
                .build(type,
                        builder -> builder
                                .with(RuntimeVisibleAnnotationsAttribute.of(Annotation.of(ClassDesc.of("a.Mod"))))
                                .with(SourceFileAttribute.of("Outer.java"))
                                .with(DeprecatedAttribute.of())
                                .withMethod("run", MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_String),
                                        ClassFile.ACC_PUBLIC | ClassFile.ACC_ABSTRACT,
                                        method -> method.with(MethodParametersAttribute.of(MethodParameterInfo.of(
                                                Optional.of("what")))))
                                .withField("odd", ConstantDescs.CD_int,
                                        field -> field.with(SignatureAttribute.of(
                                                Signature.of(ConstantDescs.CD_int)))));

        ClassInfo whole = CodeIndex.of(EnumSet.allOf(IndexPart.class), Map.of("com/example/Outer$Inner", bytes))
                .info(0);
        assertThat(whole.sourceFile()).isEqualTo("Outer.java");
        assertThat(whole.deprecated()).isTrue();
        assertThat(whole.fields().getFirst().signature()).isEqualTo("I");
        assertThat(whole.methods().getFirst().parameterNames()).containsExactly(new ClassInfo.ParameterName("what", 0));

        // The source file's name now points past the constant pool
        byte[] name = "SourceFile".getBytes(StandardCharsets.UTF_8);
        int constant = constant(bytes, name);
        for (int at = bytes.length - 8; at > 0; at--) {
            if ((bytes[at] << 8 | bytes[at + 1] & 0xFF) == constant && bytes[at + 5] == 2 && bytes[at + 4] == 0) {
                bytes[at + 6] = 0x7F;
                break;
            }
        }
        ClassInfo rest = CodeIndex.of(EnumSet.allOf(IndexPart.class), Map.of("com/example/Outer$Inner", bytes)).info(0);
        assertThat(rest.sourceFile()).isNull();
        assertThat(rest.annotation("La/Mod;")).isNotNull();
        assertThat(rest.methods()).extracting(ClassInfo.Member::name).containsExactly("run");
    }

    private void jar(String name, Class<?>... types) throws IOException {
        Map<String, byte[]> entries = new HashMap<>();
        for (Class<?> type : types) {
            entries.put(entry(type), bytes(type));
        }
        Files.createDirectories(dir.resolve("mods"));
        Files.write(dir.resolve("mods/" + name + ".jar"), zip(entries));
    }

    private SourceIndex scan() throws IOException {
        SourceIndex index = Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide);
        index.game(SourceIndexTest.class.getClassLoader(), UnaryOperator.identity(), UnaryOperator.identity());
        return index;
    }

    @Repeatable(Marks.class)
    @Retention(RetentionPolicy.RUNTIME)
    @Target({
                    ElementType.TYPE, ElementType.FIELD, ElementType.METHOD, ElementType.PARAMETER,
                    ElementType.RECORD_COMPONENT
            })
    @interface Mark {

        String value() default "fallback";

        Side[] sides() default { Side.CLIENT, Side.SERVER };

    }

    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.TYPE)
    @interface Marks {

        Mark[] value();

    }

    @Target(ElementType.TYPE_USE)
    @interface Used { }

    @interface Holder {

        Mark mark();

    }

    interface Plugin {

        String id();

    }

    @Mark("one")
    @Mark("two")
    @Holder(mark = @Mark("held"))
    record Everywhere(@Mark("component") int component) {

        @Mark
        Object method(int first, @Mark("parameter") int second) {
            return new @Used StringBuilder();
        }

    }

    @Mark
    public static class Sided {

        @SideOnly(Side.CLIENT) @Mark public static int client;

        @SideOnly(Side.SERVER) @Mark public static int server;

    }

    @Mark
    @SideOnly(Side.SERVER)
    public static class ServerSide { }

    public abstract static class Base implements Plugin { }

    public static class Direct implements Plugin {

        @Override
        public String id() {
            return "direct";
        }

    }

    public static class Indirect extends Base {

        @Override
        public String id() {
            return "indirect";
        }

    }

    public static class Uses {

        static Optional<String> use(Plugin plugin, StringBuilder[] out) {
            return Optional.of("a literal".concat(plugin.id()));
        }

    }

}
