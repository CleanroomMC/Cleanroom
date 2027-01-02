package net.minecraftforge.fml.common.eventhandler;

import com.cleanroommc.cleanroom.event.EventHooks;
import com.cleanroommc.cleanroom.event.internal.Lane;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * A lane switches from the post loop to a generated dispatcher after enough posts. Each case warms a lane past that
 * point and checks the dispatcher keeps the loop's behavior.
 */
public class DirectDispatchTest {

    private static final int WARM = 1100;

    @Test
    public void dispatcherKeepsOrderPhasesAndCancellation() {
        var bus = new EventBus();
        var listeners = new Ordered();
        bus.register(listeners);
        compile(bus, Probe::new);

        listeners.log.clear();
        Assertions.assertFalse(bus.post(new Probe()), "the receiveCanceled listener uncanceled the post");
        Assertions.assertEquals(List.of("HIGHEST cancel", "LOW restore", "LOWEST after"), listeners.log);
    }

    @Test
    public void dispatcherFiltersGenericTypes() {
        var bus = new EventBus();
        var listeners = new Generic();
        bus.register(listeners);
        compile(bus, () -> new GenericProbe<>(String.class));

        listeners.log.clear();
        bus.post(new GenericProbe<>(String.class));
        bus.post(new GenericProbe<>(Integer.class));
        Assertions.assertEquals(List.of("string", "integer"), listeners.log);
    }

    @Test
    public void longLaneCallsEachSubscriberOnceAndReportsTheLastSlot() {
        var failureIndex = new AtomicReference<Integer>();
        var bus = new EventBus((b, event, array, index, failure) -> failureIndex.set(index));
        var listeners = new ArrayList<Late>();
        for (int i = 0; i < 256; i++) {
            var listener = new Late();
            listeners.add(listener);
            bus.register(listener);
        }
        var last = new Failing();
        bus.register(last);
        compile(bus, Plain::new);

        last.fail = true;
        Assertions.assertThrows(IllegalStateException.class, () -> bus.post(new Plain()));
        Assertions.assertEquals(lane(bus, new Plain()).listeners().length - 1, failureIndex.get());
        for (var listener : listeners) {
            Assertions.assertEquals(WARM + 1, listener.calls);
        }
    }

    @Test
    public void registrationAfterCompilationIsHeard() {
        var bus = new EventBus();
        bus.register(new Failing());
        compile(bus, Plain::new);

        var late = new Late();
        bus.register(late);
        bus.post(new Plain());
        Assertions.assertEquals(1, late.calls);
        warm(bus, Plain::new);
        Assertions.assertEquals(1 + WARM, late.calls);

        bus.unregister(late);
        bus.post(new Plain());
        Assertions.assertEquals(1 + WARM, late.calls);
    }

    @Test
    public void exposedArrayKeepsThePostLoop() {
        var bus = new EventBus();
        bus.register(new Failing());
        compile(bus, Plain::new);

        int id = bus.space().base();
        IEventListener[] array = new Plain().getListenerList().getListeners(id);
        Assertions.assertNull(lane(bus, new Plain()).dispatcher(), "a held array ends direct dispatch");

        var heard = new AtomicReference<Event>();
        array[array.length - 1] = heard::set;
        var event = new Plain();
        bus.post(event);
        Assertions.assertSame(event, heard.get(), "a rewritten slot takes effect");
    }

    @Test
    public void mixedBlockCanReplaceASubscriberInALaterFullBlock() {
        var bus = new EventBus();
        int id = bus.space().base();
        var list = new Plain().getListenerList();
        var replacement = new AtomicReference<Event>();
        var target = new Plain();
        list.register(id, EventPriority.NORMAL, event -> {
            if (event == target) {
                var array = list.getListeners(id);
                array[array.length - 2] = replacement::set;
            }
        });

        // The priority marker and raw listener take two slots. The second block ends at the replaced listener.
        for (int i = 0; i < 29; i++) {
            bus.register(new Late());
        }
        var replaced = new Late();
        var tail = new Late();
        bus.register(replaced);
        bus.register(tail);
        compile(bus, Plain::new);

        bus.post(target);
        Assertions.assertSame(target, replacement.get());
        Assertions.assertEquals(WARM, replaced.calls);
        Assertions.assertEquals(WARM + 1, tail.calls);
    }

    @Test
    public void interceptorsKeepTheDispatcherAndSeeItsCalls() {
        var bus = new EventBus();
        bus.register(new Failing());
        compile(bus, Plain::new);
        var calls = new ArrayList<String>();
        var interceptor = new EventHooks.ListenerInterceptor() {

            @Override
            public Object before(EventHooks.ListenerInfo listener, Object event) {
                calls.add(listener.name());
                return null;
            }

            @Override
            public void after(EventHooks.ListenerInfo listener, Object event, Object state, Throwable failure) { }

        };
        try (var _ = EventHooks.around(interceptor)) {
            Assertions.assertNotNull(lane(bus, new Plain()).dispatcher());
            bus.post(new Plain());
        }
        Assertions.assertEquals(2, calls.size());
    }

    /** Posts until the lane runs on its dispatcher, which compiles in the background. */
    private static <E extends Event> void compile(EventBus bus, Supplier<E> events) {
        warm(bus, events);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (lane(bus, events.get()).dispatcher() == null) {
            Assertions.assertTrue(System.nanoTime() < deadline, "the lane never compiled a dispatcher");
            Thread.onSpinWait();
        }
    }

    private static <E extends Event> void warm(EventBus bus, Supplier<E> events) {
        for (int i = 0; i < WARM; i++) {
            bus.post(events.get());
        }
    }

    private static Lane lane(EventBus bus, Event event) {
        return event.getListenerList().lane(bus.space().base());
    }

    @Cancelable
    public static class Probe extends Event { }

    public static class Plain extends Event { }

    public static class GenericProbe<T> extends GenericEvent<T> {

        public GenericProbe(Class<T> type) {
            super(type);
        }

    }

    public static class Ordered {

        final List<String> log = new ArrayList<>();

        @SubscribeEvent(priority = EventPriority.HIGHEST)
        public void cancel(Probe event) {
            log.add(event.getPhase() + " cancel");
            event.setCanceled(true);
        }

        @SubscribeEvent
        public void skipped(Probe event) {
            log.add(event.getPhase() + " skipped");
        }

        @SubscribeEvent(priority = EventPriority.LOW, receiveCanceled = true)
        public void restore(Probe event) {
            log.add(event.getPhase() + " restore");
            event.setCanceled(false);
        }

        @SubscribeEvent(priority = EventPriority.LOWEST)
        public void after(Probe event) {
            log.add(event.getPhase() + " after");
        }

    }

    public static class Generic {

        final List<String> log = new ArrayList<>();

        @SubscribeEvent
        public void string(GenericProbe<String> event) {
            log.add("string");
        }

        @SubscribeEvent
        public void integer(GenericProbe<Integer> event) {
            log.add("integer");
        }

    }

    public static class Failing {

        boolean fail;

        @SubscribeEvent(priority = EventPriority.HIGH)
        public void first(Plain event) { }

        @SubscribeEvent
        public void second(Plain event) {
            if (fail) {
                throw new IllegalStateException("boom");
            }
        }

    }

    public static class Late {

        int calls;

        @SubscribeEvent
        public void heard(Plain event) {
            calls++;
        }

    }

}
