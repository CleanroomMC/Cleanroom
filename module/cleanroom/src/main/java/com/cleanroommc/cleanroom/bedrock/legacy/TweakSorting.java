/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.bedrock.legacy;

import com.cleanroommc.cleanroom.boot.GameLoader;
import com.cleanroommc.cleanroom.boot.bedrock.SourceScan;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.vectra.api.map.objs.Obj2IntMap;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import org.jspecify.annotations.Nullable;

import net.minecraft.launchwrapper.Launch;

import java.util.AbstractMap;
import java.util.Collections;
import java.util.Objects;
import java.util.Set;

/**
 * Forge's {@code CoreModManager.tweakSorting}, each cascaded tweaker's order by class name, which mods reflect into to
 * order the tweakers they add.
 * <p>
 * A mod orders its own tweakers freely. Ordering another source's tweaker applies with a warning, Cleanroom's tweakers
 * keep their order, and an order that arrives after its tweaker ran is ignored.
 */
public final class TweakSorting extends AbstractMap<String, Integer> {

    public static final TweakSorting INSTANCE = new TweakSorting();

    private static final StackWalker WALKER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    private final Obj2IntMap<String> orders = Obj2IntMap.concurrent();
    private final ObjSet<String> ran = ObjSet.concurrent();

    private TweakSorting() { }

    private static Class<?> caller() {
        return WALKER.walk(frames -> frames.<Class<?>>map(StackWalker.StackFrame::getDeclaringClass)
                .filter(type -> type != TweakSorting.class && type.getModule() != Object.class.getModule())
                .findFirst()
                .orElse(TweakSorting.class));
    }

    private static @Nullable SourceScan source(String className) {
        return Launch.classLoader instanceof GameLoader loader
                ? loader.index().source(className.replace('.', '/'))
                : null;
    }

    private static String describe(@Nullable SourceScan scan) {
        return scan == null ? "no source" : scan.source().toString();
    }

    @Override
    public @Nullable Integer get(Object tweaker) {
        return tweaker instanceof String name ? orders.asMap().get(name) : null;
    }

    @Override
    public boolean containsKey(Object tweaker) {
        return tweaker instanceof String name && orders.containsKey(name);
    }

    @Override
    public @Nullable Integer put(String tweaker, Integer order) {
        Objects.requireNonNull(order);
        return allowed(caller(), tweaker, "order " + order)
                ? orders.asMap().put(tweaker, order)
                : orders.asMap().get(tweaker);
    }

    @Override
    public @Nullable Integer remove(Object tweaker) {
        return tweaker instanceof String name && allowed(caller(), name, "its order removed")
                ? orders.asMap().remove(name)
                : null;
    }

    @Override
    public void clear() {
        Class<?> caller = caller();
        for (String tweaker : orders.keyStream().toList()) {
            if (allowed(caller, tweaker, "its order removed")) {
                orders.asMap().remove(tweaker);
            }
        }
    }

    @Override
    public Set<Entry<String, Integer>> entrySet() {
        return Collections.unmodifiableMap(orders.asMap()).entrySet();
    }

    /**
     * A coremod's tweaker and the {@code TweakOrder} its manifest declares, which a mod's own order replaces.
     */
    void cascade(String tweaker, int order) {
        orders.putIfAbsent(tweaker, order);
    }

    /**
     * The order {@code tweaker} runs at, after which changes to it are ignored.
     */
    int order(String tweaker) {
        ran.add(tweaker);
        return orders.getOrDefault(tweaker, 0);
    }

    private boolean allowed(Class<?> caller, String tweaker, String change) {
        SourceScan target = source(tweaker);
        if (target != null && target == source(TweakSorting.class.getName())) {
            CleanroomLog.bedrock()
                    .warn("{} tried to give Cleanroom's tweaker {} {}, which keeps its order", caller.getName(),
                            tweaker, change);
            return false;
        }
        if (ran.contains(tweaker)) {
            CleanroomLog.bedrock()
                    .warn("{} tried to give the tweaker {} {} after it ran, which changes nothing", caller.getName(),
                            tweaker, change);
            return false;
        }
        SourceScan from = source(caller.getName());
        if (target != from) {
            CleanroomLog.bedrock()
                    .warn("{} from {} gives the tweaker {} from {} {}", caller.getName(), describe(from), tweaker,
                            describe(target), change);
        }
        return true;
    }

}
