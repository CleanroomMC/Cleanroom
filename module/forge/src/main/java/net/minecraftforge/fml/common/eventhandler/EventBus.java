/*
 * Minecraft Forge
 * Copyright (c) 2016-2020.
 *
 * This library is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Lesser General Public
 * License as published by the Free Software Foundation version 2.1
 * of the License.
 *
 * This library is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 * Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public
 * License along with this library; if not, write to the Free Software
 * Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston, MA  02110-1301  USA
 */

package net.minecraftforge.fml.common.eventhandler;

import java.lang.invoke.MethodHandles;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import com.cleanroommc.cleanroom.boot.bedrock.ClassInfo;
import com.cleanroommc.cleanroom.event.internal.Dispatcher;
import com.cleanroommc.cleanroom.event.internal.ForgeCompiler;
import com.cleanroommc.cleanroom.event.internal.Hooks;
import com.cleanroommc.cleanroom.event.internal.Lane;
import com.cleanroommc.cleanroom.event.internal.ModEventContext;
import com.cleanroommc.cleanroom.event.internal.Space;
import com.cleanroommc.cleanroom.event.internal.Subscribers;
import com.cleanroommc.cleanroom.strata.event.EventRules;
import net.minecraftforge.fml.common.FMLLog;
import net.minecraftforge.fml.common.ModContainer;

import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.google.common.base.Preconditions;
import com.google.common.base.Throwables;
import com.google.common.collect.MapMaker;
import com.google.common.reflect.TypeToken;

public class EventBus implements IEventExceptionHandler
{
    private static int maxID;

    private final ConcurrentHashMap<Object, ArrayList<IEventListener>> listeners = new ConcurrentHashMap<>();
    private final Map<Object, ModContainer> listenerOwners = new MapMaker().weakKeys().weakValues().makeMap();
    // The list each listener was installed on, so removal reaches the same list, custom overrides included.
    // An empty value marks a listener that events.json disabled. Guarded by ListenerList.REGISTRY_LOCK.
    private final Obj2ObjMap<IEventListener, Optional<ListenerList>> installed = Obj2ObjMap.identity();
    private final int busID = allocateBusID();
    private final IEventExceptionHandler exceptionHandler;
    private volatile boolean shutdown;

    private final Space space;

    public EventBus()
    {
        exceptionHandler = this;
        space = Space.create(this, busID);
    }

    public EventBus(@Nonnull IEventExceptionHandler handler)
    {
        Preconditions.checkNotNull(handler, "EventBus exception handler can not be null");
        exceptionHandler = handler;
        space = Space.create(this, busID);
    }

    private EventBus(Space space)
    {
        exceptionHandler = this;
        this.space = space;
        space.join(this, busID);
    }

    /**
     * Another bus over the scope of {@code base}. Each bus keeps the listeners registered through it to itself, and
     * native listeners hear every bus.
     */
    public static EventBus lane(EventBus base)
    {
        return new EventBus(base.space);
    }

    public Space space()
    {
        return space;
    }

    private static int allocateBusID()
    {
        synchronized (ListenerList.REGISTRY_LOCK)
        {
            return maxID++;
        }
    }

    public void register(Object target)
    {
        registerAll(target, (owner, entries) ->
        {
            for (SubscriberMethod subscriber : SubscriberMethod.forTarget(target))
            {
                Method source = subscriber.source();
                if (Modifier.isPrivate(source.getModifiers()))
                    continue;
                Class<?> eventType = eventParameter(source);
                if (!install(target, entries, owner, eventType, source,
                    () -> prepareRuled(eventType, target, source, subscriber.callback(), owner)))
                    return;
            }
        });
    }

    private void registerAll(Object target, BiConsumer<ModContainer, ArrayList<IEventListener>> registration)
    {
        if (listeners.containsKey(target))
            return;

        ModContainer owner = ModEventContext.registrationOwner(target);
        listenerOwners.put(target, owner);
        try
        {
            registration.accept(owner, new ArrayList<>());
        }
        finally
        {
            Hooks.flush();
        }
    }

    /**
     * Logs a failure and goes on.
     *
     * @param entries what this registration has installed so far
     * @return false if a concurrent operation registered or removed the target, which ends this registration
     */
    private boolean install(Object target, ArrayList<IEventListener> entries, ModContainer owner, Class<?> eventType,
                            Object method, Supplier<Binding> prepare)
    {
        try
        {
            // Prepare outside the lock because it can run user code.
            Binding binding = prepare.get();
            synchronized (ListenerList.REGISTRY_LOCK)
            {
                if (listeners.get(target) != (entries.isEmpty() ? null : entries))
                    return false;
                install(binding);
                entries.add(binding.listener());
                listeners.put(target, entries);
            }
        }
        catch (Exception failure)
        {
            logRegistrationFailure(owner, eventType, method, failure);
        }
        return true;
    }

    /**
     * {@link #register(Object)} for an {@code @EventBusSubscriber} class whose subscribers the code index listed,
     * so the class's methods are never scanned.
     *
     * @param lookup full privilege access to {@code target}
     */
    public void registerIndexed(MethodHandles.Lookup lookup, Class<?> target, List<Subscribers.Indexed> subscribers)
    {
        registerAll(target, (owner, entries) ->
        {
            for (Subscribers.Indexed subscriber : subscribers)
            {
                String method = target.getName() + "." + subscriber.name() + subscriber.descriptor();
                if (!install(target, entries, owner, subscriber.event(), method,
                    () -> prepareIndexed(lookup, target, subscriber, owner)))
                    return;
            }
        });
    }

    /** For mod patches that replace constructing an event to reach its {@link ListenerList}. */
    public static ListenerList listenerList(Class<? extends Event> eventType)
    {
        return EventShape.of(eventType).registrationList(null);
    }

    private static Class<?> eventParameter(Method method)
    {
        Class<?>[] parameters = method.getParameterTypes();
        if (parameters.length != 1)
        {
            throw new IllegalArgumentException(
                "Method " + method + " has @SubscribeEvent annotation, but requires " + parameters.length
                    + " arguments.  Event handler methods must require a single argument."
            );
        }
        Class<?> eventType = parameters[0];
        if (!Event.class.isAssignableFrom(eventType))
            throw new IllegalArgumentException("Method " + method + " has @SubscribeEvent annotation, but takes a argument that is not an Event " + eventType);
        return eventType;
    }

    // Legacy registrations follow events.json, which names them by mod, class, method and ordinal.
    private static Binding prepareRuled(Class<?> eventType, Object target, Method source, Method callback,
                                        ModContainer owner)
    {
        EventRules.Registration rule = EventRules.registration(eventType, target, source, owner == null ? "" : owner.getModId());
        if (rule != null && rule.disabled())
            return new Binding(null, EventPriority.NORMAL, new DisabledListener(source), rule);
        ListenerList list = EventShape.of(eventType).registrationList(null);
        boolean isGeneric = IGenericEvent.class.isAssignableFrom(eventType);
        ASMEventHandler handler;
        try
        {
            // the public constructor, so mixins at its return see every handler
            handler = source == callback && source.getParameterTypes()[0] == eventType
                ? new ASMEventHandler(target, source, owner, isGeneric)
                : new ASMEventHandler(target, source, callback, owner, isGeneric, eventType);
        }
        catch (Exception e)
        {
            Throwables.throwIfUnchecked(e);
            throw new RuntimeException(e);
        }
        return new Binding(list, handler.getPriority(), handler, rule);
    }

    private static Binding prepareIndexed(MethodHandles.Lookup lookup, Class<?> target, Subscribers.Indexed subscriber,
                                          ModContainer owner)
    {
        Class<?> eventType = subscriber.event();
        ClassInfo.Annotation annotation = subscriber.annotation();
        String priority = annotation.constant("priority");
        String method = subscriber.name() + subscriber.descriptor();
        EventRules.Registration rule = EventRules.registration(eventType, target, target.getName(), subscriber.name(),
            subscriber.generic(), owner == null ? "" : owner.getModId());
        if (rule != null && rule.disabled())
            return new Binding(null, EventPriority.NORMAL, new DisabledListener(target.getName() + "." + method), rule);
        ListenerList list = EventShape.of(eventType).registrationList(null);
        var handler = new ASMEventHandler(
            EventListenerFactory.createStaticListener(lookup, subscriber.handle()),
            priority == null ? EventPriority.NORMAL : EventPriority.valueOf(priority),
            annotation.get("receiveCanceled", false), owner, subscriber.generic(),
            "ASM: " + target + " " + method, eventType, target);
        return new Binding(list, handler.getPriority(), handler, rule);
    }

    // Called with the registry lock held. A failed install is rolled back before it is rethrown.
    private void install(Binding binding)
    {
        EventRules.Registration rule = binding.rule();
        if (rule != null && rule.disabled())
        {
            installed.put(binding.listener(), Optional.empty());
            return;
        }
        installed.put(binding.listener(), Optional.of(binding.list()));
        try
        {
            if (rule == null)
                binding.list().register(busID, binding.priority(), binding.listener());
            else
                rule.install(binding.list(), busID, binding.priority(), binding.listener());
        }
        catch (Exception | Error failure)
        {
            rollback(binding, failure);
            throw failure;
        }
    }

    // Called with the registry lock held.
    private void remove(IEventListener listener)
    {
        Optional<ListenerList> list = installed.remove(listener);
        if (list == null)
        {
            // Not installed by this bus, such as a listener a mod put in the listeners map by reflection.
            ListenerList.unregisterAll(busID, listener);
            return;
        }
        if (list.isPresent())
        {
            // The selected list first, so an override that wraps listeners can remove its wrapper
            list.get().unregister(busID, listener);
            ListenerList.unregisterAll(busID, listener);
        }
    }

    // Called with the registry lock held.
    private void rollback(Binding binding, Throwable failure)
    {
        try
        {
            if (installed.containsKey(binding.listener()))
                remove(binding.listener());
        }
        catch (Exception | Error cleanup)
        {
            if (cleanup != failure)
                failure.addSuppressed(cleanup);
        }
    }

    private static void logRegistrationFailure(ModContainer owner, Class<?> eventType, Object method, Exception failure)
    {
        FMLLog.log.error("Error registering event handler: {} {} {}", owner, eventType, method, failure);
    }

    private record Binding(ListenerList list, EventPriority priority, IEventListener listener,
                           @Nullable EventRules.Registration rule) {}

    /// Some mods will intentionally call this method with illegal `method` object (whose param type is `Object` instead of subclass of `Event`), and we have to allow this stupid move
    private void register(Class<?> eventType, Object target, Method method, final ModContainer owner)
    {
        try
        {
            Objects.requireNonNull(target, "target");
            Binding binding = prepareRuled(eventType, target, method, method, owner);
            synchronized (ListenerList.REGISTRY_LOCK)
            {
                install(binding);
                listeners.computeIfAbsent(target, _ -> new ArrayList<>()).add(binding.listener());
            }
        }
        catch (Exception failure)
        {
            logRegistrationFailure(owner, eventType, method, failure);
        }
        finally
        {
            Hooks.flush();
        }
    }

    public void unregister(Object object)
    {
        Objects.requireNonNull(object, "object");
        synchronized (ListenerList.REGISTRY_LOCK)
        {
            ArrayList<IEventListener> entries = listeners.remove(object);
            if (entries != null)
                for (IEventListener listener : entries)
                    remove(listener);
        }
        Hooks.flush();
    }

    public boolean post(Event event)
    {
        if (shutdown) return false;

        // Keep this method small, so callers can inline it. Rare paths live in their own methods.
        ListenerList list = event.getListenerList();
        IEventListener[] listeners;
        if (list.getClass() == ListenerList.class)
        {
            Lane lane = list.lane(busID);
            Dispatcher direct = lane.dispatcher();
            if (direct != null)
                return postDirect(direct, event);
            listeners = lane.listeners();
        }
        else
            listeners = list.getListeners(busID);
        if (listeners == ForgeCompiler.DISABLED)
            return false;
        EventRules variants = EventRules.variants();
        if (variants != null && (listeners = variants.listeners(event, busID, listeners)) == null)
            return false;
        // Hold the array for this post, but read each slot only when dispatch reaches it.
        int index = 0;
        try
        {
            for (; index < listeners.length; index++)
                listeners[index].invoke(event);
        }
        catch (Throwable throwable)
        {
            throw failed(event, listeners, index, throwable);
        }
        return Event.isCancelableAndCanceled(event);
    }

    /**
     * @return null for a handwritten {@link ListenerList}, which only an event instance knows
     */
    @Nullable
    public Lane linkedLane(Class<? extends Event> type)
    {
        ListenerList list = EventShape.of(type).probeList(null);
        return list == null ? null : list.lane(busID);
    }

    // A transformer may replace the event local after the build linked the original type.
    private boolean postLinked(Class<?> type, Lane lane, @Nullable Dispatcher expected, Event event)
    {
        if (shutdown) return false;
        if (event.getClass() != type) return post(event);
        if (expected != null)
        {
            // A post may have entered the old target while another thread changed the listeners.
            if (lane.dispatcher() == expected)
                return postDirect(expected, event);
        }
        else
        {
            IEventListener[] listeners = lane.listeners();
            if (listeners.length == 0 && !EventRules.hasVariants(type))
                return listeners != ForgeCompiler.DISABLED && Event.isCancelableAndCanceled(event);
        }
        return post(event);
    }

    private boolean postDirect(Dispatcher direct, Event event)
    {
        try
        {
            direct.dispatch(event);
        }
        catch (Throwable throwable)
        {
            int index = 0;
            if (throwable instanceof Dispatcher.Failure failure)
            {
                index = failure.index;
                throwable = failure.getCause();
            }
            throw failed(event, direct.listeners, index, throwable);
        }
        return Event.isCancelableAndCanceled(event);
    }

    // Finds the lane again, so the post loop keeps fewer values live across listener calls
    private RuntimeException failed(Event event, IEventListener[] listeners, int index, Throwable throwable)
    {
        // Only a custom handler can keep the array. The default one just logs it.
        ListenerList list = event.getListenerList();
        if (list.getClass() == ListenerList.class && exceptionHandler.getClass() != EventBus.class)
            list.lane(busID).markExposed();
        exceptionHandler.handleException(this, event, listeners, index, throwable);
        Throwables.throwIfUnchecked(throwable);
        return new RuntimeException(throwable);
    }

    /**
     * Whether a post of {@code type} could reach a listener on this bus, counting listeners on its supertypes and on
     * {@link Event}. Callers can skip creating an event when the bus has no listeners for it. Always true for a
     * hand-written ListenerList, since only an instance knows it.
     */
    public boolean hasListeners(Class<? extends Event> type)
    {
        if (shutdown) return false;
        if (EventRules.disabled(type)) return false;
        Lane lane = linkedLane(type);
        return lane == null || lane.listeners().length != 0;
    }

    public void shutdown()
    {
        FMLLog.log.warn("EventBus {} shutting down - future events will not be posted.", busID);
        shutdown = true;
    }

    @Override
    public void handleException(EventBus bus, Event event, IEventListener[] listeners, int index, Throwable throwable)
    {
        FMLLog.log.error("Exception caught during firing event {}:", event, throwable);
        FMLLog.log.error("Index: {} Listeners:", index);
        for (int x = 0; x < listeners.length; x++)
        {
            FMLLog.log.error("{}: {}", x, listeners[x]);
        }
    }

    /** Stands in the listeners map for a subscriber that events.json disabled, so it unregisters like the rest. */
    private record DisabledListener(Object method) implements IEventListener
    {
        @Override
        public void invoke(Event event) {}
    }

    /** An annotated method, and the method that invokes it once a subclass has overridden it. */
    private record SubscriberMethod(Method source, Method callback)
    {
        private static final ClassValue<List<SubscriberMethod>> STATIC = new ClassValue<>()
        {
            @Override
            protected List<SubscriberMethod> computeValue(Class<?> type)
            {
                return scan(type, true);
            }
        };
        private static final ClassValue<List<SubscriberMethod>> INSTANCE = new ClassValue<>()
        {
            @Override
            protected List<SubscriberMethod> computeValue(Class<?> type)
            {
                return scan(type, false);
            }
        };

        static List<SubscriberMethod> forTarget(Object target)
        {
            return target instanceof Class<?> type ? STATIC.get(type) : INSTANCE.get(target.getClass());
        }

        private static List<SubscriberMethod> scan(Class<?> type, boolean isStatic)
        {
            Iterable<? extends Class<?>> declarations = isStatic ? List.of(type) : TypeToken.of(type).getTypes().rawTypes();
            var subscribers = new LinkedHashMap<Signature, SubscriberMethod>();
            var declaredPrivateSubscribers = new ArrayList<SubscriberMethod>();
            for (Class<?> declaration : declarations)
            {
                for (Method method : Subscribers.declaredMethods(declaration))
                {
                    int modifiers = method.getModifiers();
                    if (method.isSynthetic() || Modifier.isStatic(modifiers) != isStatic || !method.isAnnotationPresent(SubscribeEvent.class))
                    {
                        continue;
                    }
                    if (Modifier.isPrivate(modifiers))
                    {
                        if (declaration == type)
                        {
                            declaredPrivateSubscribers.add(new SubscriberMethod(method, method));
                        }
                        continue;
                    }
                    var signature = new Signature(method.getName(), Arrays.asList(method.getParameterTypes()));
                    subscribers.computeIfAbsent(signature,
                        ignored -> new SubscriberMethod(method, invocationTarget(type, method, isStatic)));
                }
            }
            declaredPrivateSubscribers.addAll(subscribers.values());
            return List.copyOf(declaredPrivateSubscribers);
        }

        private static Method invocationTarget(Class<?> type, Method source, boolean isStatic)
        {
            int modifiers = source.getModifiers();
            if (isStatic || Modifier.isPublic(modifiers) || Modifier.isProtected(modifiers) || Modifier.isFinal(modifiers))
            {
                return source;
            }

            // The old transformer publicized the annotated method. A matching method in a different
            // runtime package could then override it even if javac did not see an override.
            Class<?>[] parameters = source.getParameterTypes();
            for (Class<?> child = type; child != source.getDeclaringClass(); child = child.getSuperclass())
            {
                for (Method candidate : Subscribers.declaredMethods(child))
                {
                    int access = candidate.getModifiers();
                    if (!Modifier.isStatic(access) && !Modifier.isPrivate(access)
                        && candidate.getName().equals(source.getName()) && candidate.getReturnType() == source.getReturnType()
                        && Arrays.equals(candidate.getParameterTypes(), parameters))
                    {
                        return candidate;
                    }
                }
            }
            return source;
        }

        private record Signature(String name, List<Class<?>> parameters) {}
    }
}
