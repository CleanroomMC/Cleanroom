/*
 * Cleanroom
 * Copyright (c) 2026 Cleanroom contributors.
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

import net.minecraftforge.event.AttachCapabilitiesEvent;
import net.minecraftforge.event.entity.living.LivingEvent.LivingUpdateEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

import java.util.concurrent.TimeUnit;

/**
 * A hot post site with and without the {@link EventBus#hasListeners} guard. Run with {@code -prof gc}, where
 * {@code construct} shows the event's own size as B/op. A post alone is {@code constructAndPost} less
 * {@code construct}, since an event can't be posted twice once a listener has set its phase.
 * <p>
 * In the game every event shares {@link EventBus#post}'s profile, so the event escapes even where nothing listens. Setup
 * posts another event with listeners first, or the JIT would drop the unheard event as it can't in the game.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(2)
public class HotPostBenchmark {

    static int sink;

    /**
     * {@code living} is the cancelable {@link LivingUpdateEvent}, {@code tick} the plain server tick, and {@code attach}
     * an {@link AttachCapabilitiesEvent} whose listeners take another generic type and attach nothing.
     */
    @Param({ "living", "tick", "attach" }) public String event;
    private int kind;

    @Setup
    public void setup() {
        this.kind = switch (this.event) {
            case "living" -> 0;
            case "tick" -> 1;
            default -> 2;
        };
    }

    @State(Scope.Thread)
    public static class Dispatch {

        @Param({ "0", "1", "4", "64" }) public int listeners;

        private EventBus bus;
        private Class<? extends Event> type;

        @Setup
        public void setup(HotPostBenchmark benchmark) {
            EventBus other = new EventBus();
            other.register(new PingListener());
            other.register(new PingListener());
            for (int i = 0; i < 200_000; i++) {
                other.post(new Ping());
            }
            this.bus = new EventBus();
            this.type = switch (benchmark.kind) {
                case 0 -> LivingUpdateEvent.class;
                case 1 -> TickEvent.ServerTickEvent.class;
                default -> AttachCapabilitiesEvent.class;
            };
            for (int i = 0; i < this.listeners; i++) {
                this.bus.register(switch (benchmark.kind) {
                    case 0 -> new LivingListener();
                    case 1 -> new TickListener();
                    default -> new AttachListener();
                });
            }
        }
    }

    private Event create() {
        return switch (this.kind) {
            case 0 -> new LivingUpdateEvent(null);
            case 1 -> new TickEvent.ServerTickEvent(TickEvent.Phase.START);
            default -> new AttachCapabilitiesEvent<>(Object.class, null);
        };
    }

    @Benchmark
    public Event construct() {
        return create();
    }

    @Benchmark
    public boolean constructAndPost(Dispatch dispatch) {
        return dispatch.bus.post(create());
    }

    @Benchmark
    public boolean hasListeners(Dispatch dispatch) {
        return dispatch.bus.hasListeners(dispatch.type);
    }

    @Benchmark
    public boolean guarded(Dispatch dispatch) {
        return dispatch.bus.hasListeners(dispatch.type) && dispatch.bus.post(create());
    }

    public static final class Ping extends Event { }

    public static final class PingListener {

        @SubscribeEvent
        public void on(Ping ping) {
            sink++;
        }

    }

    public static final class LivingListener {

        @SubscribeEvent
        public void on(LivingUpdateEvent event) {
            sink++;
        }

    }

    public static final class AttachListener {

        @SubscribeEvent
        public void on(AttachCapabilitiesEvent<String> event) {
            sink++;
        }

    }

    public static final class TickListener {

        @SubscribeEvent
        public void on(TickEvent.ServerTickEvent event) {
            sink++;
        }

    }

}
