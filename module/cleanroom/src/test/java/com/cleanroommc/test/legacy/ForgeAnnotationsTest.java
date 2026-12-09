/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.test.legacy;

import com.cleanroommc.cleanroom.boot.bedrock.Bedrock;
import com.cleanroommc.cleanroom.boot.bedrock.SourceIndex;
import com.cleanroommc.cleanroom.boot.bedrock.SourceScan;
import com.cleanroommc.cleanroom.boot.scala.provider.ScalaProvider;
import com.cleanroommc.cleanroom.discovery.IndexedDataTable;
import com.cleanroommc.cleanroom.discovery.IndexedValues;
import com.cleanroommc.cleanroom.discovery.ModSource;
import com.cleanroommc.test.TestZips;
import com.cleanroommc.test.strata.BedrockTest;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import org.objectweb.asm.Type;

import net.minecraftforge.fml.common.DummyModContainer;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.ModContainer;
import net.minecraftforge.fml.common.ModContainerFactory;
import net.minecraftforge.fml.common.ModMetadata;
import net.minecraftforge.fml.common.discovery.ASMDataTable;
import net.minecraftforge.fml.common.discovery.ModCandidate;
import net.minecraftforge.fml.common.discovery.asm.ModAnnotation;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Array;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;

public class ForgeAnnotationsTest {

    @TempDir Path dir;

    /**
     * Arrays, enum holders and types as comparable values, maps in key order.
     */
    private static Object plain(Object value) {
        if (value == null) {
            return "null";
        }
        if (value.getClass().isArray()) {
            List<Object> out = new ArrayList<>();
            for (int i = 0; i < Array.getLength(value); i++) {
                out.add(plain(Array.get(value, i)));
            }
            return value.getClass().getComponentType().getName() + out;
        }
        return switch (value) {
            case Map<?, ?> map -> {
                Map<String, Object> out = new TreeMap<>();
                map.forEach((key, element) -> out.put(String.valueOf(key), plain(element)));
                yield out;
            }
            case List<?> list -> list.stream().map(ForgeAnnotationsTest::plain).toList();
            case ModAnnotation.EnumHolder holder -> "enum " + holder.getDesc() + " " + holder.getValue();
            case Type type -> "type " + type.getDescriptor();
            default -> value.getClass().getSimpleName() + " " + value;
        };
    }

    private static SourceScan scan(File jar) {
        return Objects.requireNonNull(Objects.requireNonNull(SourceIndex.current()).source(jar.toPath()));
    }

    @Test
    void theTableHoldsTheIndexInForgesShape() throws IOException {
        Files.createDirectories(dir.resolve("mods"));
        File jar = dir.resolve("mods/mod.jar").toFile();
        Files.write(jar.toPath(), TestZips.zip(Map.of("mod.json",
                        "{\"id\": \"example\", \"version\": \"1.2.0\"}".getBytes(StandardCharsets.UTF_8),
                        "com/example/ExampleMod.class", BedrockTest.exampleMod(), "com/example/Object$.class",
                        BedrockTest.exampleMod())));
        Bedrock.scan(BedrockTest.launch(dir), List.of(), ScalaProvider::provide);
        ASMDataTable table = new IndexedDataTable();
        ModSource source = new ModSource(jar, jar);
        ModContainer mod = source.explore(scan(jar), table).getFirst();
        ModCandidate candidate = source.candidate();
        String name = "com.example.ExampleMod";

        assertThat(candidate.getClassList()).containsExactly("com/example/ExampleMod");
        assertThat(candidate.getContainedPackages()).containsExactly("com.example");
        assertThat(candidate.getContainedMods()).containsExactly(mod);
        assertThat(candidate.getModContainer()).isEqualTo(jar);
        assertThat(table.getCandidatesFor("com.example")).containsExactly(candidate);
        assertThat(table.getAll("com.example.Handler"))
                .singleElement()
                .extracting(ASMDataTable.ASMData::getCandidate)
                .isSameAs(candidate);
        assertThat(table.getCandidatesFor("com")).isEmpty();
        for (var found : List.<Function<String, Set<ASMDataTable.ASMData>>>of(table::getAll,
                table.getAnnotationsFor(mod)::get,
                type -> table.getAnnotationsFor(mod).asMap().get(type) instanceof Set<ASMDataTable.ASMData> all
                        ? all
                        : Set.of())) {
            assertThat(found.apply("net.minecraftforge.fml.common.Mod"))
                    .singleElement()
                    .extracting(ASMDataTable.ASMData::getClassName, ASMDataTable.ASMData::getObjectName)
                    .containsExactly(name, name);
            assertThat(found.apply("com.example.Handler"))
                    .singleElement()
                    .extracting(ASMDataTable.ASMData::getObjectName)
                    .isEqualTo("run()V");
            assertThat(found.apply("com.example.Config")).singleElement().satisfies(data -> {
                assertThat(data.getObjectName()).isEqualTo("count");
                assertThat(IndexedValues.text(data, "side")).isEqualTo("CLIENT");
                assertThat(IndexedValues.text(data, "missing")).isNull();
                assertThat(plain(data.getAnnotationInfo())).isEqualTo(Map.of("ints", "int[Integer 1, Integer 2]",
                        "side", "enum Lcom/example/Side; CLIENT", "type", "type Ljava/lang/String;", "nested", Map.of(
                                "flag", "Boolean true"),
                        "names", List.of("String a"), "empty", List.of()));
            });
            assertThat(found.apply("com.example.Nested")).singleElement().satisfies(data -> {
                assertThat(data.getObjectName()).isNull();
                assertThat(data.getAnnotationInfo()).isEqualTo(Map.of("flag", true));
            });
            assertThat(found.apply("java/lang/Runnable"))
                    .singleElement()
                    .extracting(ASMDataTable.ASMData::getClassName, ASMDataTable.ASMData::getAnnotationInfo)
                    .containsExactly("com/example/ExampleMod", null);
            assertThat(found.apply("java/lang/Object")).isEmpty();
        }
    }

    @Test
    void aContainerTypeAModRegisteredGetsItsCandidate() throws IOException {
        Files.createDirectories(dir.resolve("mods"));
        File jar = dir.resolve("mods/mod.jar").toFile();
        Files.write(jar.toPath(), TestZips.zip(Map.of("com/example/ExampleMod.class", BedrockTest.exampleMod())));
        Bedrock.scan(BedrockTest.launch(dir), List.of(), ScalaProvider::provide);

        Type mod = Type.getType(Mod.class);
        var forges = ModContainerFactory.modTypes.get(mod);
        ModContainerFactory.instance().registerContainerType(mod, OwnContainer.class);
        try {
            assertThat(new ModSource(jar, jar).explore(scan(jar), new IndexedDataTable()))
                    .singleElement()
                    .isInstanceOfSatisfying(OwnContainer.class, own -> {
                        assertThat(own.candidate.getModContainer()).isEqualTo(jar);
                        assertThat(own.candidate.getClassList()).containsExactly("com/example/ExampleMod");
                        assertThat(own.candidate.getContainedMods()).containsExactly(own);
                    });
        } finally {
            ModContainerFactory.modTypes.put(mod, forges);
        }
    }

    public static class OwnContainer extends DummyModContainer {

        final ModCandidate candidate;

        public OwnContainer(String className, ModCandidate candidate, Map<String, Object> descriptor) {
            super(new ModMetadata());
            getMetadata().modId = "own";
            this.candidate = candidate;
        }

    }

}
