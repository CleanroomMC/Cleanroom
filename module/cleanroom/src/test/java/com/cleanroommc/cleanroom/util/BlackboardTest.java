/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.util;

import com.cleanroommc.cleanroom.compatibility.CompatibilityHooks;
import zone.rong.imaginebreaker.Index;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import net.minecraft.launchwrapper.Launch;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BlackboardTest {

    private static final Identifier ID = Identifier.parse("test:board");

    private final Map<String, Object> original = Launch.blackboard;
    private final Blackboard.Key<Integer> key = Blackboard.key(ID, Integer.class);

    @AfterEach
    void restore() {
        Launch.blackboard = original;
        key.remove();
        original.remove("test:other");
    }

    @Test
    void legacyWritesRemainVisibleAndChecked() {
        key.set(4);
        assertThat(original).containsEntry("test:board", 4);
        original.put("test:board", "unexpected");
        assertThatThrownBy(key::get)
                .isInstanceOf(ClassCastException.class)
                .hasMessageContaining("test:board")
                .hasMessageContaining("java.lang.Integer")
                .hasMessageContaining("java.lang.String");
        var list = Blackboard.list(ID, String.class);
        original.put("test:board", List.of(1));
        assertThatThrownBy(list::get).isInstanceOf(ClassCastException.class);
        var names = new ArrayList<String>();
        list.set(names);
        assertThat(original.get("test:board")).isSameAs(names);
        names.add("early");
        assertThat(list.require()).containsExactly("early");
    }

    @Test
    @SuppressWarnings({ "rawtypes", "unchecked" })
    void legacyMapRetainsHashMapOperations() {
        assertThat(original).isInstanceOf(HashMap.class);
        Map raw = original;
        Object token = new Object();
        raw.put(token, null);
        assertThat(raw.containsKey(token)).isTrue();
        raw.put(token, 1);
        assertThat(raw.remove(token)).isEqualTo(1);
        var results = new ArrayList<Integer>();
        original.put("test:board", null);
        key.whenAvailable(results::add);
        original.replaceAll((name, value) -> "test:board".equals(name) ? 1 : value);
        key.remove();
        key.whenAvailable(results::add);
        original.merge("test:board", 2, (old, value) -> old);
        assertThat(results).containsExactly(1, 2);
    }

    @Test
    void blocksRedirectedFieldWrites() throws ReflectiveOperationException {
        var field = Index.get().declaredField(Launch.class, "blackboard");
        CompatibilityHooks.set(field, null, Map.of("test:other", 2));
        assertThat(Launch.blackboard).isSameAs(original).doesNotContainKey("test:other");
    }

    @Test
    void restoresTheOriginalMapAndIncomingValuesWin() {
        key.set(1);
        original.put("test:other", 3);
        Launch.blackboard = Map.of("test:board", 2);
        assertThat(key.require()).isEqualTo(2);
        assertThat(Launch.blackboard).isSameAs(original).containsEntry("test:other", 3);
        Launch.blackboard = null;
        assertThat(key.update(i -> i + 1)).isEqualTo(3);
        assertThat(Launch.blackboard).isSameAs(original);
    }

    @Test
    void recoveryPublishesOnceAfterMergingAllEntries() {
        var calls = new AtomicInteger();
        key.whenAvailable(value -> {
            assertThat(Thread.holdsLock(original)).isFalse();
            assertThat(Launch.blackboard).isSameAs(original).containsEntry("test:other", 4);
            calls.addAndGet(value);
        });
        Launch.blackboard = new HashMap<>(Map.of("test:board", 2, "test:other", 4));
        IntStream.range(0, 100).parallel().forEach(i -> assertThat(key.setIfAbsent(5)).isFalse());
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void legacyMutationsNotifyOnceOutsideTheLock() {
        var results = new ArrayList<Integer>();
        original.put("test:board", null);
        key.whenAvailable(value -> {
            assertThat(Thread.holdsLock(original)).isFalse();
            results.add(value);
        });
        original.computeIfAbsent("test:board", unused -> 1);
        original.put("test:board", 2);
        key.whenAvailable(results::add);
        original.put("test:board", null);
        key.whenAvailable(results::add);
        var entry = original.entrySet().stream().filter(e -> "test:board".equals(e.getKey())).findFirst().orElseThrow();
        entry.setValue(3);
        key.set(5);
        assertThat(entry.getValue()).isEqualTo(5);
        key.remove();
        key.whenAvailable(results::add);
        original.putAll(Map.of("test:board", 4));
        original.forEach((name, value) -> assertThat(Thread.holdsLock(original)).isFalse());
        assertThat(results).containsExactly(1, 2, 3, 4);
    }

    @Test
    void parallelPublishersAndSubscribersDoNotLoseUpdates() {
        var calls = new AtomicInteger();
        var creations = new AtomicInteger();
        IntStream.range(0, 1000).parallel().forEach(i -> {
            key.whenAvailable(value -> calls.incrementAndGet());
            key.getOrCreate(creations::incrementAndGet);
            key.update(value -> value + 1);
        });
        assertThat(creations.get()).isOne();
        assertThat(calls.get()).isEqualTo(1000);
        assertThat(key.require()).isEqualTo(1001);
    }

    @Test
    @Timeout(30)
    void boardStaysFreeWhileACollectionIsHeld() throws InterruptedException {
        var list = Blackboard.list(ID, String.class);
        var held = list.getOrCreate();
        for (Runnable access : List.<Runnable>of(list::getOrCreate, () -> list.setIfAbsent(held),
                () -> list.update(current -> current), () -> list.set(held))) {
            var accessor = new Thread(access);
            var reader = new Thread(() -> original.get("test:other"));
            synchronized (held) {
                accessor.start();
                while (accessor.getState() != Thread.State.BLOCKED) {
                    Thread.sleep(1);
                }
                reader.start();
                reader.join(5000);
                assertThat(reader.isAlive()).isFalse();
            }
            accessor.join();
        }
    }

}
