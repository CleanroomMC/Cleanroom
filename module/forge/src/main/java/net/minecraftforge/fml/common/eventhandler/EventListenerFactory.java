package net.minecraftforge.fml.common.eventhandler;

import com.cleanroommc.cleanroom.event.internal.Binder;
import com.cleanroommc.cleanroom.util.Sneaky;

import java.lang.invoke.LambdaConversionException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * @author ZZZank
 */
final class EventListenerFactory {
    private static final MethodHandles.Lookup LOOKUP = MethodHandles.lookup();
    private static final MethodType CONSUMER = MethodType.methodType(void.class, Object.class);
    private static final MethodType FACTORY = MethodType.methodType(Consumer.class);
    private static final MethodType EVENT_CALLBACK = MethodType.methodType(void.class, Event.class);
    private static final ClassValue<ConcurrentHashMap<Method, Factory>> FACTORIES = new ClassValue<>() {
        @Override
        protected ConcurrentHashMap<Method, Factory> computeValue(Class<?> owner) {
            return new ConcurrentHashMap<>();
        }
    };
    private EventListenerFactory() {}

    static ASMEventHandler.Handler createRawListener(Method method, Object instance) {
        return FACTORIES.get(method.getDeclaringClass())
            .computeIfAbsent(method, EventListenerFactory::createLegacyFactory)
            .bind(instance);
    }

    /**
     * Binds a static subscriber the code index named.
     *
     * @param lookup full privilege access to the subscriber's declaring class
     */
    static ASMEventHandler.Handler createStaticListener(MethodHandles.Lookup lookup, MethodHandle handle) {
        return createFactory(lookup.lookupClass(), true, lookup, handle).bind(null);
    }

    private static Factory createLegacyFactory(Method method) {
        Class<?> declaring = method.getDeclaringClass();
        boolean isStatic = Modifier.isStatic(method.getModifiers());
        var opened = Binder.open(LOOKUP, method);
        return createFactory(declaring, isStatic, opened.lookup(), opened.handle());
    }

    private static Factory createFactory(Class<?> declaring, boolean isStatic, MethodHandles.Lookup lookup,
                                         MethodHandle handle) {
        boolean compilable = lookup.hasFullPrivilegeAccess()
            && lookup.lookupClass().getClassLoader() == declaring.getClassLoader();
        return new Factory(handle, isStatic, compilable ? lookup : null);
    }

    static void call(MethodHandle callback, Event event) {
        try {
            callback.invokeExact(event);
        } catch (Throwable failure) {
            throw Sneaky.rethrow(failure);
        }
    }

    /**
     * Binds listeners to one subscriber. A listener calls the subscriber through its method handle until
     * {@link ASMEventHandler.Handler#COMPILE_AFTER} calls, then through an LMF class the factory spins once. Most listeners are for
     * events that fire a few times, such as registry events, and spinning an LMF class costs as much as about 20,000
     * calls through the handle.
     */
    static final class Factory {
        private final MethodHandle handle;
        private final boolean isStatic;
        private final MethodHandles.Lookup lookup;

        private volatile MethodHandle lambda;

        Factory(MethodHandle handle, boolean isStatic, MethodHandles.Lookup lookup) {
            this.handle = handle;
            this.isStatic = isStatic;
            this.lookup = lookup;
        }

        ASMEventHandler.Handler bind(Object instance) {
            if (!isStatic) {
                Objects.requireNonNull(instance, "target");
            }
            MethodHandle callback = (isStatic ? handle : handle.bindTo(instance)).asType(EVENT_CALLBACK);
            return new ASMEventHandler.Handler(instance instanceof Class<?> ? null : instance,
                lookup == null ? null : this, callback);
        }

        @SuppressWarnings("unchecked")
        Consumer<Event> compile(Object instance, MethodHandle callback) {
            MethodHandle target = lambda;
            if (target == null) {
                synchronized (this) {
                    target = lambda;
                    if (target == null) {
                        target = spin();
                        lambda = target;
                    }
                }
            }
            if (target == handle) {
                return event -> call(callback, event);
            }
            try {
                return isStatic ? (Consumer<Event>) target.invokeExact() : (Consumer<Event>) target.invokeExact(instance);
            } catch (Throwable failure) {
                throw Sneaky.rethrow(failure);
            }
        }

        /**
         * @return the LMF factory, or the subscriber's own handle when the caller cannot define an LMF class
         */
        private MethodHandle spin() {
            try {
                var target = Binder.spin(lookup, Consumer.class, "accept", CONSUMER, handle,
                    isStatic ? null : handle.type().parameterType(0));
                return isStatic ? target : target.asType(FACTORY.insertParameterTypes(0, Object.class));
            } catch (LambdaConversionException unsupportedCaller) {
                return handle;
            }
        }
    }
}
