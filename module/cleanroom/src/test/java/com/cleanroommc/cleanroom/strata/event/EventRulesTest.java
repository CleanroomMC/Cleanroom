/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata.event;

import com.cleanroommc.cleanroom.event.Event.Priority;
import com.cleanroommc.cleanroom.event.Event.Subscribe;
import com.cleanroommc.cleanroom.event.EventScope;
import com.cleanroommc.cleanroom.event.Events;
import com.cleanroommc.cleanroom.mod.forge.ForgeLifecycle;
import com.cleanroommc.cleanroom.util.FileSchema;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import net.minecraftforge.fml.common.DummyModContainer;
import net.minecraftforge.fml.common.ModMetadata;
import net.minecraftforge.fml.common.eventhandler.Event;
import net.minecraftforge.fml.common.eventhandler.EventBus;
import net.minecraftforge.fml.common.eventhandler.EventPriority;
import net.minecraftforge.fml.common.eventhandler.GenericEvent;
import net.minecraftforge.fml.common.eventhandler.IEventListener;
import net.minecraftforge.fml.common.eventhandler.ListenerList;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.registry.ForgeTestRunner;

import java.io.IOException;
import java.lang.invoke.MethodHandles;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;

import static com.cleanroommc.cleanroom.strata.StrataFixture.folder;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * What {@code strata/events.json} does to listeners of both event systems.
 */
// Installs a ForgeLifecycle, whose active mod owns the listeners
@ForgeTestRunner.Isolated
public class EventRulesTest {

    private static final String TEST = EventRulesTest.class.getName();

    private final List<String> trace = Collections.synchronizedList(new ArrayList<>());
    private final EventScope scope = Events.scope();

    @TempDir Path dir;

    @BeforeAll
    static void owner() {
        ModMetadata metadata = new ModMetadata();
        metadata.modId = "test";
        metadata.name = "Test";
        new ForgeLifecycle(null, _ -> { }).setActive(new DummyModContainer(metadata));
    }

    private static List<String> post(EventBus bus, Parent event) {
        bus.post(event);
        return event.calls;
    }

    @AfterEach
    void reset() {
        scope.close();
        EventRules.load(dir.resolve("empty"));
    }

    @Test
    void rulesFollowThePostedTypeOnEveryBus() throws IOException {
        rules("""
              {"disable": ["test:$Children#disabled"], "priority": {"test:$Children#raised": "HIGHEST"},
               "order": {"$Child": ["test:$Parents", "test:$Children#listed"]}}""");
        EventBus first = new EventBus();
        EventBus second = new EventBus();
        Parents parents = new Parents();
        for (EventBus bus : List.of(first, second)) {
            bus.register(Children.class);
            bus.register(parents);
            for (int i = 0; i < 2; i++) {
                assertThat(post(bus, new Child())).containsExactly("raised HIGHEST", "parent NORMAL", "listed NORMAL",
                        "plain NORMAL");
            }
        }
        first.unregister(parents);
        assertThat(post(first, new Child())).containsExactly("raised HIGHEST", "listed NORMAL", "plain NORMAL");
        assertThat(post(second, new Child())).hasSize(4);
    }

    @Test
    void aDisabledEventReachesNobodyButItsSubtypeStillInherits() throws IOException {
        EventBus bus = new EventBus();
        bus.register(new Parents());
        assertThat(bus.hasListeners(Parent.class)).as("a hand-written list is only known from an instance").isTrue();
        rules("{\"disable\": [\"$Parent\", \"$Signal\"]}");
        Parent event = new Parent();
        event.setCanceled(true);
        assertThat(bus.post(event)).isFalse();
        assertThat(event.calls).isEmpty();
        assertThat(bus.hasListeners(Parent.class)).isFalse();
        assertThat(bus.hasListeners(Child.class)).isTrue();
        assertThat(post(bus, new Child())).containsExactly("parent NORMAL");

        scope.on(Signal.class).listen(_ -> trace.add("heard"));
        scope.post(new Signal());
        assertThat(scope.on(Signal.class).hasListeners()).isFalse();
        assertThat(trace).isEmpty();
    }

    @Test
    void ordinalsCountDisabledListenersAndSkipDuplicates() throws IOException {
        rules("""
              {"disable": ["test:$Parent#0", "test:$Signal#0"], "priority": {"test:$Parent#1": "LOW"}}""");
        EventBus bus = new EventBus();
        Parents first = new Parents();
        bus.register(first);
        bus.register(first);
        bus.register(new Parents());
        assertThat(post(bus, new Parent())).containsExactly("parent LOW");
        // The methods of one object count in signature order
        scope.register(MethodHandles.lookup(), new Ordinals(trace));
        scope.post(new Signal());
        assertThat(trace).containsExactly("b");
    }

    @Test
    void aFileThatCannotBeReadChangesNothingAndANewerOneStopsTheLaunch() throws IOException {
        rules("{\"disable\": [true]}");
        EventBus bus = new EventBus();
        bus.register(new Parents());
        assertThat(post(bus, new Parent())).containsExactly("parent NORMAL");
        rules("{\"schema\": 1, \"disable\": [\"test:muted\"]}");
        assertThat(EventRules.covers("test")).isTrue();
        assertThat(EventRules.hasVariants(Parent.class)).isFalse();
        assertThatExceptionOfType(FileSchema.UnsupportedSchemaException.class).isThrownBy(() -> rules("{\"schema\": 2}"));
    }

    @Test
    void nativeListenersAreFoundByNameMethodAndClass() throws IOException {
        rules("""
              {"order": {"$Signal": ["test:named", "test:subscribed", "test:$Bound#handle", "test:%s"]}}""".formatted(TEST));
        scope.on(Signal.class).listen(new Unlisted(trace));
        scope.on(Signal.class).listen(_ -> trace.add("inline"));
        scope.on(Signal.class).listen(new Bound(trace)::handle);
        scope.register(MethodHandles.lookup(), new Named(trace));
        scope.on(Signal.class).named("named").listen(_ -> trace.add("named"));
        scope.post(new Signal());
        assertThat(trace).containsExactly("named", "subscribed", "bound", "inline", "unlisted");
    }

    @Test
    void aConcurrentEventFinishesOnePriorityBeforeTheNext() throws IOException {
        rules("{\"priority\": {\"test:early\": 1}}");
        scope.on(Spread.class).listen(_ -> trace.add("late"));
        scope.on(Spread.class).named("early").listen(_ -> {
            LockSupport.parkNanos(50_000_000);
            trace.add("early");
        });
        scope.post(new Spread());
        assertThat(trace).containsExactly("early", "late");
    }

    @Test
    void legacyAndNativeListenersOrderTogetherWithMonitorsLast() throws IOException {
        rules("""
              {"order": {"$Payload": ["test:watch", "test:$Payloads#second", "test:middle", "test:$Payloads#first"]}}""");
        scope.on(Payload.class).named("watch").at(Priority.MONITOR).listen(event -> event.calls.add("watch"));
        scope.on(Payload.class).at(Priority.LOWEST).listen(event -> event.calls.add("lowest"));
        scope.on(Payload.class).named("middle").listen(event -> event.calls.add("middle"));
        scope.space().busFor(Payload.class).register(Payloads.class);
        Payload<Double> event = new Payload<>(Double.class);
        scope.post(event);
        assertThat(event.calls).containsExactly("second", "middle", "first", "lowest", "watch");
    }

    /**
     * Loads {@code json}, where {@code $} starts a class nested in this one.
     */
    private void rules(String json) throws IOException {
        folder(dir, Map.of("strata/events.json", json.replace("$", TEST + "$")));
        EventRules.load(dir);
    }

    public static class Parent extends Event {

        private static final ListenerList LIST = new ListenerList(new Event().getListenerList());

        final List<String> calls = new ArrayList<>();

        @Override
        public ListenerList getListenerList() {
            return LIST;
        }

        @Override
        public boolean isCancelable() {
            return true;
        }

        @Override
        protected void setup() {
            super.setup();
        }

        void call(String listener) {
            calls.add(listener + " " + getPhase());
        }

    }

    /**
     * Its list wraps every listener, as some mods' lists do.
     */
    public static final class Child extends Parent {

        private static final ListenerList LIST = new ListenerList(Parent.LIST) {

            @Override
            public void register(int bus, EventPriority priority, IEventListener listener) {
                super.register(bus, priority, listener::invoke);
            }

        };

        @Override
        public ListenerList getListenerList() {
            return LIST;
        }

        @Override
        protected void setup() {
            super.setup();
        }

    }

    public static final class Parents {

        @SubscribeEvent
        public void parent(Parent event) {
            event.call("parent");
        }

    }

    public static final class Children {

        @SubscribeEvent
        public static void listed(Child event) {
            event.call("listed");
        }

        @SubscribeEvent
        public static void plain(Child event) {
            event.call("plain");
        }

        @SubscribeEvent
        public static void disabled(Child event) {
            event.call("disabled");
        }

        @SubscribeEvent(priority = EventPriority.LOWEST)
        public static void raised(Child event) {
            event.call("raised");
        }

    }

    public static final class Payload<T> extends GenericEvent<T> {

        private static final ListenerList LIST = new ListenerList();

        final List<String> calls = new ArrayList<>();

        public Payload() {
            super(null);
        }

        Payload(Class<T> type) {
            super(type);
        }

        @Override
        public ListenerList getListenerList() {
            return LIST;
        }

        @Override
        protected void setup() {
            super.setup();
        }

    }

    @SuppressWarnings("rawtypes")
    public static final class Payloads {

        @SubscribeEvent
        public static void first(Payload event) {
            event.calls.add("first");
        }

        @SubscribeEvent
        public static void second(Payload event) {
            event.calls.add("second");
        }

    }

    public record Signal() implements com.cleanroommc.cleanroom.event.Event { }

    public record Spread() implements com.cleanroommc.cleanroom.event.Event.Concurrent { }

    public record Unlisted(List<String> trace) implements Consumer<Signal> {

        @Override
        public void accept(Signal event) {
            trace.add("unlisted");
        }

    }

    public record Bound(List<String> trace) {

        void handle(Signal event) {
            trace.add("bound");
        }

    }

    public record Named(List<String> trace) {

        @Subscribe(name = "subscribed")
        public void named(Signal event) {
            trace.add("subscribed");
        }

    }

    public record Ordinals(List<String> trace) {

        @Subscribe
        public void b(Signal event) {
            trace.add("b");
        }

        @Subscribe
        public void a(Signal event) {
            trace.add("a");
        }

    }

}
