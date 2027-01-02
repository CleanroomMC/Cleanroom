package net.minecraftforge.fml.common.eventhandler;

import com.cleanroommc.cleanroom.event.internal.ModEventContext;
import com.cleanroommc.cleanroom.event.Event.Priority;
import com.cleanroommc.cleanroom.event.Events;
import com.cleanroommc.test.TestZips;
import net.minecraftforge.fml.common.Loader;
import net.minecraftforge.fml.common.ModContainer;
import net.minecraftforge.fml.common.eventhandler.impl.*;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/**
 * @author ZZZank
 */
public class EventBusTest {

    @Test
    public void postHonorsAnOverriddenListenerArray() {
        var heard = new AtomicReference<Event>();
        var list = new ListenerList() {
            @Override
            public IEventListener[] getListeners(int id) {
                return new IEventListener[] { heard::set };
            }
        };
        var event = new Event() {
            @Override
            protected void setup() { }

            @Override
            public ListenerList getListenerList() {
                return list;
            }
        };
        new EventBus().post(event);
        Assertions.assertSame(event, heard.get());
    }

    @Test
    public void registerInstance() {
        var bus = new EventBus();

        var listeners = new InstanceListeners();
        bus.register(listeners);

        var event = new ExampleEvent();
        bus.post(event);

        Assertions.assertEquals(event.id, listeners.recorded);
        Assertions.assertEquals(
            List.of(EventPriority.HIGHEST, EventPriority.NORMAL, EventPriority.LOWEST),
            listeners.triggered
        );
    }

    @Test
    public void hasListenersCountsListenersOnSupertypes() {
        var bus = new EventBus();
        Assertions.assertFalse(bus.hasListeners(HeardChild.class));

        var parent = new HeardParentListener();
        bus.register(parent);
        Assertions.assertTrue(bus.hasListeners(HeardChild.class));
        Assertions.assertTrue(bus.hasListeners(HeardParent.class));
        Assertions.assertFalse(bus.hasListeners(Unheard.class));
        Assertions.assertFalse(new EventBus().hasListeners(HeardChild.class), "another bus has its own listeners");

        bus.unregister(parent);
        Assertions.assertFalse(bus.hasListeners(HeardChild.class));

        bus.register(new AnyEventListener());
        Assertions.assertTrue(bus.hasListeners(Unheard.class), "a listener on Event hears every type");
        bus.shutdown();
        Assertions.assertFalse(bus.hasListeners(Unheard.class));
    }

    @Test
    public void registerStatic() {
        var bus = new EventBus();

        bus.register(StaticListeners.class);

        var event = new ExampleEvent();
        bus.post(event);

        Assertions.assertEquals(event.id, StaticListeners.recorded);
        Assertions.assertEquals(
            List.of(EventPriority.HIGHEST, EventPriority.NORMAL, EventPriority.LOWEST),
            StaticListeners.triggered
        );
    }

    @Test
    public void listenersKeepWorkingPastCompilation() {
        var bus = new EventBus();
        var first = new CountingListeners();
        var second = new CountingListeners();
        bus.register(first);
        bus.register(second);
        bus.register(CountingListeners.class);
        CountingListeners.staticCalls = 0;

        // past the factory's threshold, so every listener switches to its compiled class
        int posts = 3000;
        for (int i = 0; i < posts; i++) {
            bus.post(new CountingEvent(false));
        }
        Assertions.assertEquals(posts, first.calls);
        Assertions.assertEquals(posts, second.calls);
        Assertions.assertEquals(posts, CountingListeners.staticCalls);
        var failure = Assertions.assertThrows(RuntimeException.class, () -> bus.post(new CountingEvent(true)));
        Assertions.assertInstanceOf(IOException.class, failure.getCause());
    }

    @Test
    public void registerWithMissingPrivateSignatureType() throws Exception {
        Class<?> subscriber = loadWithoutOptionalDependency(OptionalDependencySubscriber.class);
        Assertions.assertThrows(NoClassDefFoundError.class, subscriber::getDeclaredMethods);

        var bus = new EventBus();
        bus.register(subscriber);
        bus.register(subscriber.getConstructor().newInstance());
        var event = new OptionalDependencyEvent();
        bus.post(event);
        Assertions.assertEquals(1, event.staticCalls);
        Assertions.assertEquals(1, event.instanceCalls);
    }

    @Test
    public void constructHandwrittenEventWithMissingPrivateSignatureType() throws Exception {
        var type = loadWithoutOptionalDependency(OptionalDependencyHandwrittenEvent.class).asSubclass(Event.class);
        Assertions.assertThrows(NoClassDefFoundError.class, type::getDeclaredMethods);

        var event = type.getConstructor().newInstance();
        Assertions.assertInstanceOf(OptionalDependencyListenerList.class, event.getListenerList());
        event.setCanceled(true);

        var scope = Events.scope();
        var bus = scope.space().bus();
        var delivered = new AtomicReference<Event>();
        var subscription = scope.on(type).at(Priority.MONITOR).listen(delivered::set);
        try {
            Assertions.assertTrue(bus.post(event));
            Assertions.assertSame(event, delivered.get());
        } finally {
            subscription.close();
        }
    }

    private static Class<?> loadWithoutOptionalDependency(Class<?> fixture) throws IOException {
        String missingType = OptionalDependency.class.getName();
        byte[] bytes = TestZips.bytes(fixture);
        var loader = new ClassLoader(fixture.getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.equals(missingType)) {
                    throw new ClassNotFoundException(name);
                }
                return super.loadClass(name, resolve);
            }

            Class<?> defineFixture() {
                return defineClass(fixture.getName(), bytes, 0, bytes.length);
            }
        };
        return loader.defineFixture();
    }

    @Test
    public void directLegacyHandlerRejectsUnannotatedMethod() throws Exception {
        var target = new InstanceListeners();
        var method = InstanceListeners.class.getMethod("shouldNotRegister", ExampleEvent.class);
        var owner = ModEventContext.registrationOwner(null);

        Assertions.assertThrows(NullPointerException.class, () -> new ASMEventHandler(target, method, owner, false));
    }

    @Test
    public void registerAbnormal() {
        var bus = new EventBus();

        bus.register(AbnormalListeners.Actual.class);

        var event = new ExampleEvent();
        bus.post(event);

        Assertions.assertTrue(AbnormalListeners.nonVoid, "listener with non-void return type is valid");
    }

    @Test
    public void registerIllegalParamType() throws Exception {
        var bus = new EventBus();

        var listener = new AbnormalListeners.IllegalParamType();

        var method = EventBus.class.getDeclaredMethod(
            "register",
            Class.class, Object.class, Method.class, ModContainer.class
        );
        method.setAccessible(true);
        method.invoke(
            bus,
            ExampleEvent.class,
            listener,
            AbnormalListeners.IllegalParamType.class.getMethod("onEvent", Object.class),
            Loader.instance().getMinecraftModContainer()
        );

        var event = new ExampleEvent();
        bus.post(event);

        Assertions.assertEquals(event.id, listener.captured);
    }

    @Test
    public void registerNonPublic() {
        var bus = new EventBus();

        // static
        {
            bus.register(NonPublicListeners.class);

            var event = new ExampleEvent();
            bus.post(event);
            Assertions.assertEquals(Set.of("packaged static", "protected static"), event.sink);

            bus.unregister(NonPublicListeners.class);
        }

        // instance
        {
            var listener = new NonPublicListeners.OverrideWithNoSub();
            bus.register(listener);

            var event = new ExampleEvent();
            bus.post(event);
            Assertions.assertEquals(Set.of("packaged", "protected (subclass)"), event.sink);

            bus.unregister(listener);
        }
    }

    public static class HeardParent extends Event { }

    public static final class HeardChild extends HeardParent { }

    public static final class Unheard extends Event { }

    public static final class HeardParentListener {
        @SubscribeEvent
        public void on(HeardParent event) {}
    }

    public static final class AnyEventListener {
        @SubscribeEvent
        public void on(Event event) {}
    }

    public static final class OptionalDependencyEvent extends Event {
        public int staticCalls;
        public int instanceCalls;
    }

    public static final class OptionalDependencySubscriber {
        @SubscribeEvent
        public static void staticListener(OptionalDependencyEvent event) {
            event.staticCalls++;
        }

        @SubscribeEvent
        public void instanceListener(OptionalDependencyEvent event) {
            event.instanceCalls++;
        }

        private void optionalHelper(OptionalDependency dependency) {}
    }

    public static final class OptionalDependencyHandwrittenEvent extends Event {
        private static OptionalDependencyListenerList listeners;

        @Override
        protected void setup() {
            if (listeners == null) {
                listeners = new OptionalDependencyListenerList(super.getListenerList());
            }
        }

        @Override
        public OptionalDependencyListenerList getListenerList() {
            return listeners;
        }

        @Override
        public boolean isCancelable() {
            return true;
        }

        private void getListenerList(OptionalDependency dependency) {}
    }

    public static final class OptionalDependencyListenerList extends ListenerList {
        public OptionalDependencyListenerList(ListenerList parent) {
            super(parent);
        }
    }

    private static final class OptionalDependency {}

    public static final class CountingEvent extends Event {
        final boolean fail;

        CountingEvent(boolean fail) {
            this.fail = fail;
        }
    }

    public static final class CountingListeners {
        static int staticCalls;

        int calls;

        @SubscribeEvent
        public void count(CountingEvent event) throws IOException {
            if (event.fail) {
                throw new IOException("listener failure");
            }
            calls++;
        }

        @SubscribeEvent
        public static void countStatic(CountingEvent event) {
            staticCalls++;
        }
    }
}
