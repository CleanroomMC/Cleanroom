/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.event.benchmark;

import com.cleanroommc.cleanroom.mod.forge.ForgeLifecycle;

import net.minecraftforge.fml.common.DummyModContainer;
import net.minecraftforge.fml.common.ModContainer;
import net.minecraftforge.fml.common.ModMetadata;
import net.minecraftforge.fml.common.eventhandler.Cancelable;
import net.minecraftforge.fml.common.eventhandler.Event;
import net.minecraftforge.fml.common.eventhandler.EventBus;
import net.minecraftforge.fml.common.eventhandler.EventPriority;
import net.minecraftforge.fml.common.eventhandler.IContextSetter;
import net.minecraftforge.fml.common.eventhandler.IGenericEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;

import java.lang.reflect.Type;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

/**
 * The actual legacy bus, events and subscribers are defined by the same launch loader.
 */
public final class LegacyEventBusWorkload {

    private LegacyEventBusWorkload() { }

    public static IntSupplier posts(String scenario, int count) throws ReflectiveOperationException {
        EventBus bus = benchmarkBus();
        // One shared, observable accumulation per invocation
        // The holder stays local to the JMH thread
        int[] sum = { 0 };
        IntSupplier post;
        int expected = count;
        switch (scenario) {
            case "direct", "reuseEmpty" -> {
                for (int i = 0; i < count; i++) {
                    bus.register(new PlainListener(sum));
                }
                if (scenario.equals("reuseEmpty")) {
                    PlainEvent event = new PlainEvent();
                    post = () -> post(bus, event, sum);
                } else {
                    post = () -> post(bus, new PlainEvent(), sum);
                }
            }
            case "varied", "mixed" -> {
                // Real packs give each subscriber its own class, so the callback site goes megamorphic
                for (int i = 0; i < count; i++) {
                    bus.register(switch (i & 7) {
                        case 0 -> new Varied0(sum);
                        case 1 -> new Varied1(sum);
                        case 2 -> new Varied2(sum);
                        case 3 -> new Varied3(sum);
                        case 4 -> new Varied4(sum);
                        case 5 -> new Varied5(sum);
                        case 6 -> new Varied6(sum);
                        default -> new Varied7(sum);
                    });
                }
                if (scenario.equals("mixed")) {
                    // One post body and one callback site serve every event type, as in the game
                    int[] next = { 0 };
                    post = () -> post(bus,
                            switch (next[0]++ & 3) {
                                case 0 -> new PlainEvent();
                                case 1 -> new MixA();
                                case 2 -> new MixB();
                                default -> new MixC();
                            },
                            sum);
                    int delta = 0;
                    int xor = 0;
                    for (int i = 0; i < count; i++) {
                        delta += (i & 7) + 1;
                        xor ^= (i & 7) + 1;
                    }
                    if (post.getAsInt() != count
                            || post.getAsInt() != count + delta
                            || post.getAsInt() != count
                            || post.getAsInt() != (count ^ xor)) {
                        throw new IllegalStateException("Wrong mixed callback result at count " + count);
                    }
                    return post;
                } else {
                    post = () -> post(bus, new PlainEvent(), sum);
                }
            }
            case "inherited" -> {
                for (int i = 0; i < count / 2; i++) {
                    bus.register(new PlainListener(sum));
                    bus.register(new InheritedListener(sum, i));
                }
                post = () -> post(bus, new InheritedEvent(), sum);
            }
            case "cancelAndRestore" -> {
                bus.register(new CancellationListeners(sum));
                expected = 3;
                post = () -> post(bus, new CancelEvent(), sum);
            }
            case "virtualCancellation" -> {
                for (int i = 0; i < count; i++) {
                    bus.register(new CanceledListener(sum));
                }
                expected = count * 2 + 1;
                post = () -> {
                    var event = new VirtualEvent();
                    return post(bus, event, sum) + event.checks;
                };
            }
            case "generic" -> {
                for (int i = 0; i < count / 2; i++) {
                    bus.register(new GenericListeners(sum, i));
                }
                expected = count / 2;
                post = () -> post(bus, new TypedEvent<String>(), sum);
            }
            case "owner" -> {
                ForgeLifecycle lifecycle = ForgeLifecycle.current();
                ModContainer owner = owner("benchmark_listener");
                ModContainer caller = owner("benchmark_poster");
                lifecycle.setActive(owner);
                for (int i = 0; i < count; i++) {
                    bus.register(new OwnedListener(sum, i));
                }
                lifecycle.setActive(caller);
                OwnedEvent probe = new OwnedEvent();
                if (post(bus, probe, sum) != count || probe.owner != owner || lifecycle.activeMod() != caller) {
                    throw new IllegalStateException("Legacy owner context did not switch and restore");
                }
                post = () -> post(bus, new OwnedEvent(), sum);
            }
            default -> throw new IllegalArgumentException(scenario);
        }
        int before = sum[0];
        if (post.getAsInt() - before != expected) {
            throw new IllegalStateException("Unexpected callback result for " + scenario + " at count " + count);
        }
        return post;
    }

    public static Supplier<?> construction(String scenario, int count) {
        if (scenario.equals("mixed")) {
            return new Supplier<Event>() {

                private int next;

                @Override
                public Event get() {
                    return switch (next++ & 3) {
                        case 0 -> new PlainEvent();
                        case 1 -> new InheritedEvent();
                        case 2 -> new CancelEvent();
                        default -> new TypedEvent<String>();
                    };
                }

            };
        }
        return PlainEvent::new;
    }

    public static Runnable coldRegistration(String scenario, int count) {
        EventBus bus = benchmarkBus();
        RegistrationListener listener = new RegistrationListener(new int[1], 0);
        return () -> bus.register(listener);
    }

    public static Runnable[] registration(String operation, int count) {
        EventBus bus = benchmarkBus();
        int[] sum = { 0 };
        RegistrationListener[] listeners = new RegistrationListener[count];
        for (int i = 0; i < count; i++) {
            listeners[i] = new RegistrationListener(sum, i);
        }
        bus.register(listeners[0]);
        if (post(bus, new RegistrationEvent(), sum) != 1) {
            throw new IllegalStateException("Registration fixture was not installed");
        }
        bus.unregister(listeners[0]);
        Runnable register = () -> {
            for (RegistrationListener listener : listeners) {
                bus.register(listener);
            }
        };
        Runnable unregister = () -> {
            for (RegistrationListener listener : listeners) {
                bus.unregister(listener);
            }
        };
        Runnable noOperation = () -> { };
        return switch (operation) {
            case "register" -> new Runnable[] { noOperation, register, unregister };
            case "unregister" -> new Runnable[] { register, unregister, noOperation };
            case "roundTrip" ->
                    new Runnable[] {
                            noOperation,
                            () -> {
                                register.run();
                                unregister.run();
                            },
                            noOperation
                    };
            default -> throw new IllegalArgumentException(operation);
        };
    }

    private static int post(EventBus bus, Event event, int[] sum) {
        // Preserve the cancel return contract as well as the callback work
        return bus.post(event) ? ~sum[0] : sum[0];
    }

    private static EventBus benchmarkBus() {
        EventBus bus = new EventBus();
        if (ForgeLifecycle.current() == null) {
            new ForgeLifecycle(null, _ -> { });
        }
        ForgeLifecycle.current().setActive(owner("fixture"));
        return bus;
    }

    private static ModContainer owner(String id) {
        ModMetadata metadata = new ModMetadata();
        metadata.modId = id;
        metadata.name = id;
        return new DummyModContainer(metadata);
    }

    public static class PlainEvent extends Event {

        final int value;

        public PlainEvent() {
            value = 1;
        }

    }

    public static final class InheritedEvent extends PlainEvent { }

    public static final class MixA extends Event { }

    public static final class MixB extends Event { }

    public static final class MixC extends Event { }

    @Cancelable
    public static final class CancelEvent extends PlainEvent { }

    public static final class VirtualEvent extends Event {

        int checks;

        @Override
        public boolean isCancelable() {
            checks++;
            return true;
        }

    }

    public static final class CanceledListener extends Counter {

        CanceledListener(int[] sum) {
            super(sum);
        }

        @SubscribeEvent(receiveCanceled = true)
        public void onEvent(VirtualEvent event) {
            sum[0]++;
        }

    }

    public static final class ColdEvent extends Event { }

    public static final class RegistrationEvent extends PlainEvent { }

    public static final class OwnedEvent extends PlainEvent implements IContextSetter {

        private ModContainer owner;

        @Override
        public void setModContainer(ModContainer owner) {
            this.owner = owner;
        }

    }

    public static final class TypedEvent<T> extends PlainEvent implements IGenericEvent<T> {

        @Override
        public Type getGenericType() {
            return String.class;
        }

    }

    // Classes with a plain field, since a record's final field lets the JIT fold every listener into one add
    public static class Counter {

        int[] sum;

        Counter(int[] sum) {
            this.sum = sum;
        }

    }

    public static final class PlainListener extends Counter {

        PlainListener(int[] sum) {
            super(sum);
        }

        @SubscribeEvent
        public void onEvent(PlainEvent event) {
            sum[0] += event.value;
        }

    }

    public static final class Varied0 extends Counter {

        Varied0(int[] sum) {
            super(sum);
        }

        @SubscribeEvent
        public void onEvent(PlainEvent event) {
            sum[0] += event.value;
        }

        @SubscribeEvent
        public void onA(MixA event) {
            sum[0] += 1;
        }

        @SubscribeEvent
        public void onB(MixB event) {
            sum[0] -= 1;
        }

        @SubscribeEvent
        public void onC(MixC event) {
            sum[0] ^= 1;
        }

    }

    public static final class Varied1 extends Counter {

        Varied1(int[] sum) {
            super(sum);
        }

        @SubscribeEvent
        public void onEvent(PlainEvent event) {
            sum[0] += event.value;
        }

        @SubscribeEvent
        public void onA(MixA event) {
            sum[0] += 2;
        }

        @SubscribeEvent
        public void onB(MixB event) {
            sum[0] -= 2;
        }

        @SubscribeEvent
        public void onC(MixC event) {
            sum[0] ^= 2;
        }

    }

    public static final class Varied2 extends Counter {

        Varied2(int[] sum) {
            super(sum);
        }

        @SubscribeEvent
        public void onEvent(PlainEvent event) {
            sum[0] += event.value;
        }

        @SubscribeEvent
        public void onA(MixA event) {
            sum[0] += 3;
        }

        @SubscribeEvent
        public void onB(MixB event) {
            sum[0] -= 3;
        }

        @SubscribeEvent
        public void onC(MixC event) {
            sum[0] ^= 3;
        }

    }

    public static final class Varied3 extends Counter {

        Varied3(int[] sum) {
            super(sum);
        }

        @SubscribeEvent
        public void onEvent(PlainEvent event) {
            sum[0] += event.value;
        }

        @SubscribeEvent
        public void onA(MixA event) {
            sum[0] += 4;
        }

        @SubscribeEvent
        public void onB(MixB event) {
            sum[0] -= 4;
        }

        @SubscribeEvent
        public void onC(MixC event) {
            sum[0] ^= 4;
        }

    }

    public static final class Varied4 extends Counter {

        Varied4(int[] sum) {
            super(sum);
        }

        @SubscribeEvent
        public void onEvent(PlainEvent event) {
            sum[0] += event.value;
        }

        @SubscribeEvent
        public void onA(MixA event) {
            sum[0] += 5;
        }

        @SubscribeEvent
        public void onB(MixB event) {
            sum[0] -= 5;
        }

        @SubscribeEvent
        public void onC(MixC event) {
            sum[0] ^= 5;
        }

    }

    public static final class Varied5 extends Counter {

        Varied5(int[] sum) {
            super(sum);
        }

        @SubscribeEvent
        public void onEvent(PlainEvent event) {
            sum[0] += event.value;
        }

        @SubscribeEvent
        public void onA(MixA event) {
            sum[0] += 6;
        }

        @SubscribeEvent
        public void onB(MixB event) {
            sum[0] -= 6;
        }

        @SubscribeEvent
        public void onC(MixC event) {
            sum[0] ^= 6;
        }

    }

    public static final class Varied6 extends Counter {

        Varied6(int[] sum) {
            super(sum);
        }

        @SubscribeEvent
        public void onEvent(PlainEvent event) {
            sum[0] += event.value;
        }

        @SubscribeEvent
        public void onA(MixA event) {
            sum[0] += 7;
        }

        @SubscribeEvent
        public void onB(MixB event) {
            sum[0] -= 7;
        }

        @SubscribeEvent
        public void onC(MixC event) {
            sum[0] ^= 7;
        }

    }

    public static final class Varied7 extends Counter {

        Varied7(int[] sum) {
            super(sum);
        }

        @SubscribeEvent
        public void onEvent(PlainEvent event) {
            sum[0] += event.value;
        }

        @SubscribeEvent
        public void onA(MixA event) {
            sum[0] += 8;
        }

        @SubscribeEvent
        public void onB(MixB event) {
            sum[0] -= 8;
        }

        @SubscribeEvent
        public void onC(MixC event) {
            sum[0] ^= 8;
        }

    }

    public record InheritedListener(int[] sum, int listenerIndex) {

        @SubscribeEvent
        public void onEvent(InheritedEvent event) {
            sum[0] += event.value;
        }

    }

    public record CancellationListeners(int[] sum) {

        @SubscribeEvent(priority = EventPriority.HIGHEST)
        public void cancel(CancelEvent event) {
            sum[0] += event.value;
            event.setCanceled(true);
        }

        @SubscribeEvent(priority = EventPriority.HIGH)
        public void skipped(CancelEvent event) {
            sum[0] += event.value;
        }

        @SubscribeEvent(receiveCanceled = true)
        public void restore(CancelEvent event) {
            sum[0] += event.value;
            event.setCanceled(false);
        }

        @SubscribeEvent(priority = EventPriority.LOWEST)
        public void recovered(CancelEvent event) {
            sum[0] += event.value;
        }

    }

    public record GenericListeners(int[] sum, int listenerIndex) {

        @SubscribeEvent
        public void matches(TypedEvent<String> event) {
            sum[0] += event.value;
        }

        @SubscribeEvent
        public void filtered(TypedEvent<Integer> event) {
            sum[0] += event.value;
        }

    }

    public record OwnedListener(int[] sum, int listenerIndex) {

        @SubscribeEvent
        public void onEvent(OwnedEvent event) {
            sum[0] += event.value;
        }

    }

    public record RegistrationListener(int[] sum, int listenerIndex) {

        @SubscribeEvent
        protected void onEvent(RegistrationEvent event) {
            sum[0] += event.value;
        }

    }

}
