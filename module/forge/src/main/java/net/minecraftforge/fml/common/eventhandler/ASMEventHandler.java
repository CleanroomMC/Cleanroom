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

import static org.objectweb.asm.Type.getMethodDescriptor;

import java.lang.annotation.Annotation;
import java.lang.invoke.MethodHandle;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.Objects;
import java.util.function.Consumer;

import com.cleanroommc.cleanroom.event.EventHooks.ListenerInfo;
import com.cleanroommc.cleanroom.event.EventHooks.ListenerInterceptor;
import com.cleanroommc.cleanroom.event.internal.ForgeCompiler;
import com.cleanroommc.cleanroom.event.internal.Hooks;
import com.cleanroommc.cleanroom.event.internal.ModEventContext;
import com.cleanroommc.cleanroom.mod.forge.ForgeLifecycle;
import com.cleanroommc.cleanroom.util.ExposeToUserdev;
import net.minecraftforge.fml.common.ModContainer;
import javax.annotation.Nullable;

@ExposeToUserdev
public class ASMEventHandler implements IEventListener
{
    private final IEventListener handler;
    private final SubscribeEvent subInfo;

    private ModContainer owner;
    private String readable;
    private Type filter = null;

    private final boolean receiveCanceled;
    // IContextSetter events run each listener as its mod
    private final boolean setsOwner;
    private final Class<?> eventType;
    private final Object subscriber;

    private volatile ListenerInfo info;

    @Deprecated
    public ASMEventHandler(Object target, Method method, ModContainer owner) throws Exception
    {
        this(target, method, owner, false);
    }

    public ASMEventHandler(Object target, Method method, ModContainer owner, boolean isGeneric) throws Exception
    {
        this(target, method, method, owner, isGeneric, method.getParameterTypes()[0]);
    }

    /**
     * @param source the method carrying the annotation
     * @param callback the method to call, which overrides {@code source} when Forge's transformer would have made
     *        {@code source} public
     * @param eventType the registered event class, which a reflective registration may pass for a method taking
     *        {@code Object}
     */
    ASMEventHandler(Object target, Method source, Method callback, ModContainer owner, boolean isGeneric,
                    Class<?> eventType)
    {
        this(EventListenerFactory.createRawListener(callback, target),
            Objects.requireNonNull(source.getDeclaredAnnotation(SubscribeEvent.class),
                "Subscriber method must declare legacy @SubscribeEvent"), owner,
            isGeneric && source.getGenericParameterTypes()[0] instanceof ParameterizedType parameterized
                ? parameterized.getActualTypeArguments()[0] : null,
            "ASM: " + target + " " + callback.getName() + getMethodDescriptor(callback), eventType, target);
    }

    /**
     * A static subscriber the code index named.
     */
    ASMEventHandler(IEventListener handler, EventPriority priority, boolean receiveCanceled, ModContainer owner,
                    @Nullable Type filter, String readable, Class<?> eventType, Class<?> subscriber)
    {
        // mods such as LootTweaker read subInfo by reflection, so a listener without the annotation carries its values
        this(handler, new Synthetic(priority, receiveCanceled), owner, filter, readable, eventType, subscriber);
    }

    private ASMEventHandler(IEventListener handler, SubscribeEvent subInfo, ModContainer owner, @Nullable Type filter,
                            String readable, Class<?> eventType, Object subscriber)
    {
        this.handler = handler;
        this.subInfo = subInfo;
        this.owner = owner;
        this.filter = filter;
        this.readable = readable;
        this.receiveCanceled = subInfo.receiveCanceled();
        this.setsOwner = IContextSetter.class.isAssignableFrom(eventType);
        this.eventType = eventType;
        this.subscriber = subscriber;
    }

    @Override
    public void invoke(Event event)
    {
        if (prepareDelivery(event))
            deliver(event);
    }

    /** Returns false when filtered out or already delivered through an interceptor. */
    public boolean prepareDelivery(Event event)
    {
        if (Event.isCancelableAndCanceled(event) && !receiveCanceled
            || filter != null && filter != ((IGenericEvent<?>) event).getGenericType())
            return false;
        ListenerInterceptor[] around = Hooks.interceptors();
        if (around.length == 0)
            return true;
        invokeIntercepted(around, event);
        return false;
    }

    private void deliver(Event event)
    {
        if (setsOwner)
        {
            invokeAsOwner(event);
            return;
        }
        if (!ModEventContext.LOG_CONTEXT)
        {
            handler.invoke(event);
            return;
        }
        String previous = ModEventContext.swapLogMod(owner);
        try
        {
            handler.invoke(event);
        }
        finally
        {
            ModEventContext.restoreLogMod(previous);
        }
    }

    private void invokeIntercepted(ListenerInterceptor[] around, Event event)
    {
        ListenerInfo info = info();
        Object[] states = Hooks.before(around, info, event);
        try
        {
            deliver(event);
        }
        catch (Throwable failure)
        {
            Hooks.after(around, info, event, states, failure);
            throw failure;
        }
        Hooks.after(around, info, event, states, null);
    }

    /** This handler as listener hooks see it. */
    public ListenerInfo info()
    {
        ListenerInfo current = info;
        if (current == null)
            info = current = new ListenerInfo(eventType, ForgeCompiler.priority(getPriority()), owner, subscriber, readable);
        return current;
    }

    /**
     * The subscriber as a constant-foldable {@code (Event)void} handle, or null when each call needs this handler.
     */
    @Nullable
    public MethodHandle directCallback()
    {
        return !setsOwner && !ModEventContext.LOG_CONTEXT && handler instanceof Handler raw ? raw.callback : null;
    }

    private void invokeAsOwner(Event event)
    {
        ForgeLifecycle.Slot slot = ModEventContext.slot();
        ModContainer previous = ModEventContext.enter(slot, owner);
        try
        {
            ((IContextSetter) event).setModContainer(owner);
            handler.invoke(event);
        }
        finally
        {
            ModEventContext.exit(slot, previous);
        }
    }

    public EventPriority getPriority()
    {
        return subInfo.priority();
    }

    public String toString()
    {
        return readable;
    }

    /**
     * Calls one subscriber. Mods such as RLTweaker read {@code instance} to find the subscriber object, as they did
     * on the class Forge generated per subscriber.
     */
    public static final class Handler implements IEventListener, Consumer<Event>
    {
        static final int COMPILE_AFTER = 1024;

        public final Object instance;
        @Nullable
        private final EventListenerFactory.Factory factory;
        private final MethodHandle callback;

        private Consumer<Event> compiled;
        private int calls;

        Handler(Object instance, @Nullable EventListenerFactory.Factory factory, MethodHandle callback)
        {
            this.instance = instance;
            this.factory = factory;
            this.callback = callback;
        }

        @Override
        public void invoke(Event event)
        {
            Consumer<Event> listener = compiled;
            if (listener != null)
                listener.accept(event);
            else
                invokeCold(event);
        }

        private void invokeCold(Event event)
        {
            // Racing callers may bind twice. The generated consumer only has final fields.
            if (factory != null && ++calls >= COMPILE_AFTER)
                compiled = factory.compile(instance, callback);
            EventListenerFactory.call(callback, event);
        }

        @Override
        public void accept(Event event)
        {
            invoke(event);
        }
    }

    private record Synthetic(EventPriority priority, boolean receiveCanceled) implements SubscribeEvent
    {
        @Override
        public Class<? extends Annotation> annotationType()
        {
            return SubscribeEvent.class;
        }
    }
}
