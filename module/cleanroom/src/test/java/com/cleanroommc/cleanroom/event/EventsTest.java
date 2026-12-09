/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.event;

import com.cleanroommc.cleanroom.event.Event.Cancellable;
import com.cleanroommc.cleanroom.event.Event.Priority;
import com.cleanroommc.cleanroom.event.Event.Subscribe;
import com.cleanroommc.cleanroom.event.other.PackagePrivateBase;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import net.minecraftforge.fml.common.DummyModContainer;
import net.minecraftforge.fml.common.ModMetadata;
import net.minecraftforge.fml.common.eventhandler.EventBus;
import net.minecraftforge.fml.common.eventhandler.EventPriority;
import net.minecraftforge.fml.common.eventhandler.GenericEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;

import java.lang.invoke.MethodHandles;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EventsTest {

    private final List<String> trace = new ArrayList<>();

    private EventScope events;

    @BeforeEach
    void open() {
        events = Events.scope();
    }

    @AfterEach
    void close() {
        events.close();
    }

    @Test
    void parentListenersHearChildPostsAfterNearerOnesAtTheSamePriority() {
        events.on(Base.class).listen(_ -> trace.add("base"));
        events.on(Child.class).listen(_ -> trace.add("child"));
        events.on(Base.class).at(Priority.HIGH).listen(_ -> trace.add("base high"));

        events.post(new Child());
        assertThat(trace).containsExactly("base high", "child", "base");
    }

    @Test
    void closingAPrivateScopeLeavesOtherRoutesAlone() {
        events.on(Child.class).listen(_ -> trace.add("first"));
        EventScope second = Events.scope();
        second.on(Child.class).listen(_ -> trace.add("second"));
        Events.post(new Child());
        second.post(new Child());
        second.close();
        second.post(new Child());
        events.post(new Child());

        assertThat(trace).containsExactly("second", "first");
        assertThat(second.isClosed()).isTrue();
        assertThat(events.on(Child.class).hasListeners()).isTrue();
        assertThat(events.on(Other.class).hasListeners()).isFalse();
    }

    @Test
    void vetoSkipsLaterListenersUnlessTheyReceiveCanceled() {
        events.gate(Vetoable.class).at(Priority.HIGH).cancelIf(Vetoable::veto);
        events.gate(Vetoable.class).receiveCanceled().listen(_ -> trace.add("receive canceled"));
        events.gate(Vetoable.class).monitor((_, canceled) -> trace.add("monitor " + canceled));
        events.gate(Vetoable.class).at(Priority.LOWEST).listen(_ -> trace.add("lowest"));

        assertThat(events.post(new Vetoable(true))).isTrue();
        assertThat(trace).containsExactly("receive canceled", "monitor true");

        trace.clear();
        assertThat(events.post(new Vetoable(false))).isFalse();
        assertThat(trace).containsExactly("receive canceled", "lowest", "monitor false");
    }

    @Test
    void annotatedMethodsRegisterAndVetoThroughTheirReturn() {
        List<EventSubscription> subscriptions = events.register(MethodHandles.lookup(), new Annotated(trace));
        assertThat(subscriptions).hasSize(3);

        assertThat(events.post(new Vetoable(true))).isTrue();
        events.post(new Child());
        assertThat(trace).containsExactly("veto", "after veto", "child");

        subscriptions.forEach(EventSubscription::close);
        trace.clear();
        events.post(new Child());
        assertThat(trace).isEmpty();
    }

    @Test
    void aForgeEventPostedBeforeTheScopeClosedReachesNobodyAfter() {
        events.on(ForgeEvent.class).listen(_ -> trace.add("ping"));
        events.post(new ForgeEvent());
        events.close();

        events.post(new ForgeEvent());
        assertThat(trace).containsExactly("ping");
        assertThat(events.on(ForgeEvent.class).hasListeners()).isFalse();
    }

    @Test
    void closingAGroupClosesItsSubscriptions() {
        ModMetadata meta = new ModMetadata();
        meta.modId = "events_test";
        var group = new EventSubscription.Group(new DummyModContainer(meta));
        assertThat(group.mod().id()).isEqualTo(meta.modId);
        EventSubscription first = events.on(Child.class).in(group).listen(_ -> trace.add("first"));
        EventSubscription second = events.on(Base.class).in(group).listen(_ -> trace.add("second"));
        assertThat(first.ownerId()).isEqualTo("events_test");

        group.close();
        events.post(new Child());
        assertThat(trace).isEmpty();
        assertThat(first.isClosed()).isTrue();
        assertThat(second.isClosed()).isTrue();
        assertThatThrownBy(() -> events.on(Child.class)
                .in(group)
                .listen(_ -> { })).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void nativeAndLegacyListenersShareOneOrderOnForgeEvents() {
        var bus = events.space().bus();
        var legacy = new Legacy(trace);
        bus.register(legacy);
        events.on(ForgeEvent.class).at(Priority.HIGH).listen(_ -> trace.add("native high"));
        events.on(ForgeEvent.class).at(Priority.LOW).listen(_ -> trace.add("native low"));

        bus.post(new ForgeEvent());
        events.post(new ForgeEvent());
        assertThat(trace).containsExactly("native high", "legacy normal", "native low", "native high", "legacy normal",
                "native low");
        bus.unregister(legacy);
    }

    @Test
    void genericGatesOnlyVetoTheirType() {
        events.gate(GenericCancelable.class, String.class).cancelIf(_ -> true);
        assertThat(events.post(new GenericCancelable(String.class))).isTrue();
        assertThat(events.post(new GenericCancelable(Integer.class))).isFalse();
    }

    @Test
    void nativeListenersHearEveryLaneAndLegacyOnesOnlyTheirOwn() {
        var base = events.space().bus();
        EventBus lane = EventBus.lane(base);
        var legacy = new Legacy(trace);
        lane.register(legacy);
        events.on(ForgeEvent.class).listen(_ -> trace.add("native"));

        base.post(new ForgeEvent());
        assertThat(trace).containsExactly("native");

        trace.clear();
        lane.post(new ForgeEvent());
        assertThat(trace).containsExactly("legacy normal", "native");
        lane.unregister(legacy);
    }

    @Test
    void interceptorsWrapNativeAndLegacyListenersAndSeeFailures() {
        var bus = events.space().bus();
        var legacy = new Legacy(trace);
        bus.register(legacy);
        events.on(ForgeEvent.class).at(Priority.HIGH).listen(_ -> {
            throw new IllegalStateException("boom");
        });
        EventHooks.ListenerInterceptor interceptor = new EventHooks.ListenerInterceptor() {

            @Override
            public Object before(EventHooks.ListenerInfo listener, Object event) {
                trace.add("before " + listener.priority());
                return listener.priority();
            }

            @Override
            public void after(EventHooks.ListenerInfo listener, Object event, Object state, Throwable failure) {
                trace.add("after " + state + (failure == null ? "" : " " + failure.getMessage()));
            }

        };
        try (EventHooks.Hook _ = EventHooks.around(interceptor)) {
            assertThatThrownBy(() -> bus.post(new ForgeEvent())).hasMessage("boom");
            assertThat(trace).containsExactly("before " + Priority.HIGH, "after " + Priority.HIGH + " boom");
        }
        trace.clear();
        assertThatThrownBy(() -> bus.post(new ForgeEvent())).hasMessage("boom");
        assertThat(trace).isEmpty();
        bus.unregister(legacy);
    }

    @Test
    void aPostingThreadSeesInterceptorChangesOnExistingListeners() throws Exception {
        var bus = events.space().bus();
        bus.register(new Legacy(trace));
        events.on(Child.class).listen(_ -> trace.add("child"));
        Runnable post = () -> {
            bus.post(new ForgeEvent());
            events.post(new Child());
        };
        var interceptor = new EventHooks.ListenerInterceptor() {

            @Override
            public Object before(EventHooks.ListenerInfo listener, Object event) {
                trace.add("before");
                return event;
            }

            @Override
            public void after(EventHooks.ListenerInfo listener, Object event, Object state, Throwable failure) {
                assertThat(state).isSameAs(event);
                trace.add("after");
            }

        };
        try (var worker = Executors.newSingleThreadExecutor()) {
            worker.submit(post).get();
            try (var _ = EventHooks.around(interceptor)) {
                worker.submit(post).get();
            }
            worker.submit(post).get();
        }
        assertThat(trace).containsExactly("legacy normal", "child", "before", "legacy normal", "after", "before",
                "child", "after", "legacy normal", "child");
    }

    @Test
    void observersHearNativeAndLegacyRegistrations() {
        var bus = events.space().bus();
        EventHooks.RegistrationObserver observer = new EventHooks.RegistrationObserver() {

            @Override
            public void registered(EventHooks.ListenerInfo listener) {
                trace.add("registered " + listener.eventType().getSimpleName());
            }

            @Override
            public void unregistered(EventHooks.ListenerInfo listener) {
                trace.add("unregistered " + listener.eventType().getSimpleName());
            }

        };
        try (EventHooks.Hook _ = EventHooks.observe(observer)) {
            EventSubscription subscription = events.on(Child.class).listen(_ -> { });
            var legacy = new Legacy(trace);
            bus.register(legacy);
            subscription.close();
            bus.unregister(legacy);
        }
        assertThat(trace).containsExactly("registered Child", "registered ForgeEvent", "unregistered Child",
                "unregistered ForgeEvent");
    }

    @Test
    void aVetoLeavesANonCancelableSubclassAlone() {
        events.gate(ForgeCancelableBase.class).cancelIf(_ -> true);
        var event = new ForgeCancelablePost();
        assertThat(events.post(event)).isFalse();
        assertThat(event.isCanceled()).isFalse();
    }

    @Test
    void aPackagePrivateListenerInAnotherPackageIsNotOverridden() {
        var target = new PackagePrivateChild();
        events.register(MethodHandles.lookup(), target);
        events.post(new PackagePrivateBase.Ping());
        assertThat(target.trace).containsExactlyInAnyOrder("child", "base");
    }

    static final class PackagePrivateChild extends PackagePrivateBase {

        @Subscribe
        void on(Ping event) {
            trace.add("child");
        }

    }

    abstract static class Base implements Event { }

    static final class Child extends Base { }

    record Other() implements Event { }

    record Vetoable(boolean veto) implements Cancellable { }

    public static final class ForgeEvent extends net.minecraftforge.fml.common.eventhandler.Event { }

    @net.minecraftforge.fml.common.eventhandler.Cancelable
    public static class ForgeCancelableBase extends net.minecraftforge.fml.common.eventhandler.Event
            implements Cancellable { }

    public static final class ForgeCancelablePost extends ForgeCancelableBase {

        @Override
        public boolean isCancelable() {
            return false;
        }

    }

    @net.minecraftforge.fml.common.eventhandler.Cancelable
    public static final class GenericCancelable extends GenericEvent<Object> implements Cancellable {

        @SuppressWarnings({ "rawtypes", "unchecked" })
        GenericCancelable(Class<?> type) {
            super((Class) type);
        }

    }

    public static final class Annotated {

        private final List<String> trace;

        Annotated(List<String> trace) {
            this.trace = trace;
        }

        @Subscribe(priority = Priority.HIGH)
        public boolean veto(Vetoable event) {
            trace.add("veto");
            return event.veto();
        }

        @Subscribe(receiveCanceled = true)
        public void afterVeto(Vetoable event) {
            trace.add("after veto");
        }

        @Subscribe
        public void child(Child event) {
            trace.add("child");
        }

    }

    public static final class Legacy {

        private final List<String> trace;

        Legacy(List<String> trace) {
            this.trace = trace;
        }

        @SubscribeEvent(priority = EventPriority.NORMAL)
        public void on(ForgeEvent event) {
            trace.add("legacy normal");
        }

    }

}
