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
import com.cleanroommc.cleanroom.boot.transform.Access;
import com.cleanroommc.cleanroom.boot.transform.ByteTransformer;
import com.cleanroommc.cleanroom.boot.transform.ClassEditor;
import com.cleanroommc.cleanroom.boot.transform.ClassTarget;
import com.cleanroommc.cleanroom.boot.transform.ClassTransformer;
import com.cleanroommc.cleanroom.boot.transform.Descriptor;
import com.cleanroommc.test.strata.BedrockTest;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.cleanroommc.test.TestZips.zip;
import static org.assertj.core.api.Assertions.assertThat;

public class ClassCacheTest {

    private static final String NAME = "game.Base";

    private final List<String> calls = new ArrayList<>();

    @TempDir Path dir;

    private Path game;
    private byte[] base;

    private static byte[] marked(byte[] bytes, String mark) {
        byte[] tail = mark.getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[bytes.length + tail.length];
        System.arraycopy(bytes, 0, out, 0, bytes.length);
        System.arraycopy(tail, 0, out, bytes.length, tail.length);
        return out;
    }

    @BeforeEach
    void build() throws IOException {
        base = ClassFile.of()
                .build(ClassDesc.ofInternalName("game/Base"),
                        builder -> builder.withSuperclass(ConstantDescs.CD_Object));
        game = Files.write(dir.resolve("game.jar"), zip(Map.of("game/Base.class", base)));
    }

    @AfterEach
    void properties() {
        System.clearProperty("cleanroom.loader.cache");
        System.clearProperty("cleanroom.loader.cache.verify");
        System.clearProperty("cleanroom.loader.cache.probe");
    }

    @ParameterizedTest
    @CsvSource({ "'', ''", "+a, +b" })
    void aHitSkipsTheRun(String a, String b) {
        GameLoader first = launch();
        first.register(step("a", "1", a), ByteTransformer.Band.AFTER_MIXIN, 0);
        first.register(step("b", "1", b), ByteTransformer.Band.AFTER_MIXIN, 1);
        byte[] expected = marked(base, a + b);
        assertThat(first.runTransformers(NAME, NAME, base)).isEqualTo(expected);
        first.persist(true);
        assertThat(calls).containsExactly("a", "b");

        calls.clear();
        GameLoader second = launch();
        second.register(step("a", "1", a), ByteTransformer.Band.AFTER_MIXIN, 0);
        second.register(step("b", "1", b), ByteTransformer.Band.AFTER_MIXIN, 1);

        assertThat(second.runTransformers(NAME, NAME, base)).isEqualTo(expected);
        assertThat(calls).isEmpty();
    }

    @Test
    void anEditInPlaceIsStoredAsAChange() {
        ByteTransformer inPlace = new ByteTransformer() {

            @Override
            public String id() {
                return "in-place";
            }

            @Override
            public boolean handles(ClassTarget target) {
                return true;
            }

            @Override
            public byte[] transform(String className, byte[] bytes) {
                calls.add(id());
                bytes[bytes.length - 1]++;
                return bytes.clone();
            }

            @Override
            public String signature() {
                return "1";
            }

        };
        GameLoader first = launch();
        first.register(inPlace, ByteTransformer.Band.AFTER_MIXIN, 0);
        byte[] made = first.runTransformers(NAME, NAME, base.clone());
        first.persist(true);

        calls.clear();
        GameLoader second = launch();
        second.register(inPlace, ByteTransformer.Band.AFTER_MIXIN, 0);
        assertThat(second.runTransformers(NAME, NAME, base.clone())).isEqualTo(made).isNotEqualTo(base);
        assertThat(calls).isEmpty();
    }

    @Test
    void classTransformsReplayOnlyForTheSameStageSignatureAndReadMode() throws IOException {
        GameLoader first = launch();
        first.register(classStep("1", ClassTransformer.Stage.BEFORE_MIXIN));
        byte[] transformed = first.runTransformers(NAME, NAME, base);
        assertThat(calls).containsExactly("1:false");
        first.persist(true);

        calls.clear();
        GameLoader second = launch();
        second.register(classStep("1", ClassTransformer.Stage.BEFORE_MIXIN));
        assertThat(second.runTransformers(NAME, NAME, base)).isEqualTo(transformed);
        assertThat(calls).isEmpty();
        assertThat(second.read("game/Base")).isNotEqualTo(transformed);
        assertThat(calls).containsExactly("1:true");

        calls.clear();
        GameLoader anotherStage = launch();
        anotherStage.register(classStep("1", ClassTransformer.Stage.AFTER_MIXIN));
        assertThat(anotherStage.runTransformers(NAME, NAME, base)).isEqualTo(transformed);
        assertThat(calls).containsExactly("1:false");

        calls.clear();
        GameLoader anotherSignature = launch();
        anotherSignature.register(classStep("2", ClassTransformer.Stage.BEFORE_MIXIN));
        assertThat(anotherSignature.runTransformers(NAME, NAME, base)).isNotEqualTo(transformed);
        assertThat(calls).containsExactly("2:false");
    }

    @ParameterizedTest
    @CsvSource({ "input, x, 1, false, x+1", "signature, '', 2, false, +2", "run, '', 1, true, +1+b" })
    void aChangeMisses(String change, String input, String signature, boolean another, String output) {
        GameLoader first = launch();
        first.register(step("a", "1", "+1"), ByteTransformer.Band.AFTER_MIXIN, 0);
        first.runTransformers(NAME, NAME, base);
        first.persist(true);

        calls.clear();
        GameLoader second = launch();
        second.register(step("a", signature, "+" + signature), ByteTransformer.Band.AFTER_MIXIN, 0);
        if (another) {
            second.register(step("b", "1", "+b"), ByteTransformer.Band.AFTER_MIXIN, 1);
        }

        assertThat(second.runTransformers(NAME, NAME, marked(base, input))).as(change).isEqualTo(marked(base, output));
        assertThat(calls).isEqualTo(another ? List.of("a", "b") : List.of("a"));
    }

    @Test
    void anImpureStepRunsEveryLaunchAndSplitsTheRuns() {
        GameLoader first = launch();
        first.register(step("a", "1", "+a"), ByteTransformer.Band.AFTER_MIXIN, 0);
        first.register(step("legacy", null, "+1"), ByteTransformer.Band.AFTER_MIXIN, 1);
        first.register(step("c", "1", "+c"), ByteTransformer.Band.AFTER_MIXIN, 2);
        first.runTransformers(NAME, NAME, base);
        first.persist(true);

        calls.clear();
        GameLoader second = launch();
        second.register(step("a", "1", "+a"), ByteTransformer.Band.AFTER_MIXIN, 0);
        second.register(step("legacy", null, "+2"), ByteTransformer.Band.AFTER_MIXIN, 1);
        second.register(step("c", "1", "+c"), ByteTransformer.Band.AFTER_MIXIN, 2);

        assertThat(second.runTransformers(NAME, NAME, base)).isEqualTo(marked(base, "+a+2+c"));
        assertThat(calls).containsExactly("legacy", "c");
    }

    @Test
    void compactionIgnoresChangesForThePreviousBase() {
        GameLoader first = launch();
        first.register(step("a", "1", "+first"), ByteTransformer.Band.AFTER_MIXIN, 0);
        first.runTransformers(NAME, NAME, base);
        first.persist(true);

        System.setProperty("cleanroom.loader.cache.verify", "true");
        GameLoader second = launch();
        String large = "a".repeat(1 << 21);
        second.register(step("a", "1", large), ByteTransformer.Band.AFTER_MIXIN, 0);
        second.runTransformers(NAME, NAME, base);
        second.persist(false);
        byte[] newer = marked(base, "changed input");
        second.runTransformers(NAME, NAME, newer);
        second.persist(true);

        System.clearProperty("cleanroom.loader.cache.verify");
        calls.clear();
        GameLoader third = launch();
        third.register(step("a", "1", "+unused"), ByteTransformer.Band.AFTER_MIXIN, 0);
        assertThat(third.runTransformers(NAME, NAME, newer)).isEqualTo(marked(newer, large));
        assertThat(calls).isEmpty();
    }

    private GameLoader launch() {
        return BedrockTest.loader(dir, game);
    }

    /**
     * @param mark appended to the bytes, so each step's output differs
     */
    private ByteTransformer step(String id, String signature, String mark) {
        return new ByteTransformer() {

            public String id() {
                return id;
            }

            public boolean handles(ClassTarget target) {
                return true;
            }

            public byte[] transform(String className, byte[] bytes) {
                calls.add(id);
                return mark.isEmpty() ? bytes : marked(bytes, mark);
            }

            public String signature() {
                return signature;
            }

        };
    }

    private ClassTransformer classStep(String version, ClassTransformer.Stage phase) {
        return new ClassTransformer() {

            @Override
            public String id() {
                return "class-step";
            }

            @Override
            public Stage stage() {
                return phase;
            }

            @Override
            public String signature() {
                return version;
            }

            @Override
            public boolean handles(ClassTarget target) {
                return true;
            }

            @Override
            public void transform(ClassTarget target, ClassEditor editor) {
                calls.add(version + ":" + target.mixinRead());
                editor.addField((target.mixinRead() ? "read" : "defined") + version, Descriptor.INT, Access.PUBLIC);
            }

        };
    }

}
