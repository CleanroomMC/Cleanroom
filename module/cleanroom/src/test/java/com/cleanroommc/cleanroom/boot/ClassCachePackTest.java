/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

class ClassCachePackTest {

    private static final ClassCache.Key KEY = new ClassCache.Key("game.Base", "run");
    private static final byte[] INPUT = { 1, 2, 3, 4 };

    private static byte[] file() {
        ClassCache.Entry entry = new ClassCache.Entry(ClassCache.stamp(INPUT), List.of(),
                ByteBuffer.wrap(new byte[] { 7, 8, 9 }));
        return ClassCache.serialize("test", 1, Map.of(KEY, entry));
    }

    /**
     * More names than a block holds, sharing prefixes, some outside ASCII, in two runs.
     */
    private static Map<ClassCache.Key, ClassCache.Entry> entries() {
        Map<ClassCache.Key, ClassCache.Entry> entries = new HashMap<>();
        for (int i = 0; i < 100; i++) {
            String name = (i % 7 == 0 ? "gämé.Ba\uD83D\uDE00se" : "game.Base") + i;
            byte[] in = { (byte) i };
            entries.put(new ClassCache.Key(name, "a"), new ClassCache.Entry(ClassCache.stamp(in), i % 3 == 0
                                    ? List.of("mixins.a", "mixins.b")
                                    : List.of(),
                            i % 2 == 0 ? ByteBuffer.wrap(new byte[] { (byte) i, 1 }) : null));
            if (i % 5 == 0) {
                entries.put(new ClassCache.Key(name, "b"), new ClassCache.Entry(ClassCache.stamp(INPUT), List.of(),
                                ByteBuffer.wrap(new byte[] { 5 })));
            }
        }
        return entries;
    }

    @Test
    void aTruncatedOrPaddedFileIsRefused() {
        byte[] file = file();
        assertThatIllegalStateException().isThrownBy(() -> ClassCache.Pack.of(ByteBuffer.wrap(Arrays.copyOf(file,
                        file.length - 1)),
                null));
        assertThatIllegalStateException().isThrownBy(() -> ClassCache.Pack.of(ByteBuffer.wrap(Arrays.copyOf(file,
                        file.length + 1)),
                null));
    }

    @Test
    void everyRowIsFoundAcrossBlocksAndRuns() {
        Map<ClassCache.Key, ClassCache.Entry> entries = entries();

        ClassCache.Pack pack = ClassCache.Pack.of(ByteBuffer.wrap(ClassCache.serialize("test", 1, entries)), 1L);

        entries.forEach((key, entry) -> {
            ClassCache.Entry found = pack.entry(pack.row(key), entry.input());
            assertThat(found.output(INPUT)).containsExactly(entry.output(INPUT));
            assertThat(found.mixins()).isEqualTo(entry.mixins());
        });
        assertThat(pack.entries()).containsOnlyKeys(entries.keySet());
        assertThat(pack.row("game.Base99999", "a")).isEqualTo(-1);
        assertThat(pack.row("game.Base1", "other")).isEqualTo(-1);
    }

    /**
     * A damaged file may miss or hand out wrong output, but only ever fails with a {@link RuntimeException}.
     */
    @Test
    void aDamagedFileThrowsNothingButRuntimeExceptions() {
        Map<ClassCache.Key, ClassCache.Entry> entries = entries();
        byte[] file = ClassCache.serialize("test", 1, entries);
        Random random = new Random(1);
        for (int round = 0; round < 3000; round++) {
            byte[] damaged = file.clone();
            for (int i = random.nextInt(4); i >= 0; i--) {
                damaged[random.nextInt(damaged.length)] = (byte) random.nextInt();
            }
            try {
                ClassCache.Pack pack = ClassCache.Pack.of(ByteBuffer.wrap(damaged), null);
                entries.forEach((key, entry) -> {
                    int row = pack.row(key);
                    ClassCache.Entry found = row < 0 ? null : pack.entry(row, entry.input());
                    if (found != null) {
                        found.output(INPUT);
                    }
                });
                pack.entries();
            } catch (RuntimeException _) {
                // The cache drops a file that throws
            }
        }
    }

}
