/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata.condition;

import com.cleanroommc.cleanroom.strata.StrataSystem;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.HideFromUserdev;
import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.cleanroom.util.Namespaced;
import com.cleanroommc.vectra.api.table.objs.ObjObj2ObjTable;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonSyntaxException;
import org.jspecify.annotations.Nullable;

import net.minecraft.util.JsonUtils;
import net.minecraftforge.common.crafting.IConditionFactory;
import net.minecraftforge.common.crafting.JsonContext;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Bridges Forge's {@link IConditionFactory} and {@code _factories.json} files to {@link Conditions}.
 */
@HideFromUserdev
public final class LegacyConditions {

    private static final ScopedValue<String> KIND = ScopedValue.newInstance();
    private static final ScopedValue<Predicate<BooleanSupplier>> RUNNER = ScopedValue.newInstance();

    private final Conditions owner;

    private volatile ObjObj2ObjTable<String, Namespaced, IConditionFactory> byKind = ObjObj2ObjTable.create();
    private volatile Set<Namespaced> fromFiles = new HashSet<>();

    LegacyConditions(Conditions owner) {
        this.owner = owner;
    }

    /**
     * Runs {@code body} while {@link #lookup} resolves {@code _factories.json} entries for {@code kind}
     * ({@code recipes} or {@code advancements}).
     */
    public static <T> T inKind(String kind, Supplier<T> body) {
        return ScopedValue.where(KIND, kind).call(body::get);
    }

    /**
     * Called by {@code CraftingHelper.register}.
     */
    public static void register(Namespaced key, IConditionFactory factory) {
        current().registerForge(key, factory);
    }

    /**
     * Finds a legacy factory for {@code CraftingHelper.getCondition}.
     */
    public static @Nullable IConditionFactory lookup(Namespaced type) {
        return current().legacy(type);
    }

    /**
     * Resolves a condition of any origin for {@code CraftingHelper.getCondition}.
     */
    public static BooleanSupplier resolve(Namespaced type, JsonObject json, JsonContext context) {
        return current().forge(type, json, context);
    }

    static boolean withForgeRunner(Predicate<BooleanSupplier> runner, BooleanSupplier body) {
        return ScopedValue.where(RUNNER, runner).call(body::getAsBoolean);
    }

    private static LegacyConditions current() {
        return StrataSystem.registry().conditions().legacyBridge();
    }

    private static IConditionFactory instantiate(String className) {
        try {
            Class<?> type = Class.forName(className);
            if (!IConditionFactory.class.isAssignableFrom(type)) {
                throw new JsonSyntaxException("Class '" + className + "' is not an IConditionFactory");
            }
            return (IConditionFactory) type.getConstructor().newInstance();
        } catch (ClassNotFoundException e) {
            throw new JsonSyntaxException("Could not find IConditionFactory: " + className, e);
        } catch (ReflectiveOperationException e) {
            throw new JsonSyntaxException("Could not instantiate IConditionFactory: " + className, e);
        }
    }

    /**
     * Registers the {@code conditions} of a mod's {@code _factories.json} for {@code kind}'s legacy files.
     */
    public synchronized void factories(String modId, String kind, JsonObject factories) {
        if (owner.isFrozen()) {
            throw new IllegalStateException("Conditions are frozen");
        }
        if (!factories.has(Conditions.MEMBER)) {
            return;
        }
        for (Map.Entry<String, JsonElement> entry : JsonUtils.getJsonObject(factories, Conditions.MEMBER).entrySet()) {
            try {
                Namespaced type = new Identifier(modId, entry.getKey());
                String className = JsonUtils.getString(entry.getValue(),
                        Conditions.MEMBER + "[" + entry.getKey() + "]");
                ConditionType known = owner.lookup(type);
                if (known instanceof Factory(IConditionFactory factory)) {
                    byKind.put(kind, type,
                            factory.getClass().getName().equals(className) ? factory : instantiate(className));
                    continue;
                }
                IConditionFactory factory = instantiate(className);
                owner.register(type, new Factory(factory));
                fromFiles.add(type);
                byKind.put(kind, type, factory);
            } catch (RuntimeException | LinkageError e) {
                CleanroomLog.strata()
                        .error("Skipping condition '{}' in the {} _factories.json of mod '{}': {}", entry.getKey(),
                                kind, modId, e.toString());
            }
        }
    }

    public @Nullable IConditionFactory legacy(Namespaced type) {
        if (!KIND.isBound()) {
            return null;
        }
        String kind = KIND.get();
        IConditionFactory factory = byKind.get(kind, type);
        if (factory != null) {
            return factory;
        }
        if (fromFiles.contains(type)) {
            throw new JsonSyntaxException("Unknown condition type for " + kind + ": " + type);
        }
        return owner.lookup(type) instanceof Factory(IConditionFactory shared) ? shared : null;
    }

    public synchronized void registerForge(Namespaced type, IConditionFactory factory) {
        if (!owner.isFrozen()) {
            owner.registerIfAbsent(type, new Factory(factory));
        } else if (!owner.contains(type)) {
            CleanroomLog.strata()
                    .warn("Condition {} registered after Strata setup, so it applies only to Forge's legacy files",
                            type);
        }
    }

    private BooleanSupplier forge(Namespaced type, JsonObject json, JsonContext context) {
        return switch (owner.lookup(type)) {
            case null -> throw new JsonSyntaxException("Unknown condition type: " + type);
            case Factory(IConditionFactory factory) -> factory.parse(context, json);
            case ConditionType other -> {
                Condition condition = Condition.parse(type, json);
                yield () -> other.test(condition, owner.newContext(context.getModId()));
            }
        };
    }

    synchronized void freeze() {
        byKind = ObjObj2ObjTable.copyOf(byKind);
        fromFiles = Set.copyOf(fromFiles);
    }

    private record Factory(IConditionFactory factory) implements ConditionType {

        @Override
        public boolean test(Condition condition, ConditionContext context) {
            Predicate<BooleanSupplier> runner = RUNNER.isBound() ? RUNNER.get() : BooleanSupplier::getAsBoolean;
            JsonObject json = condition.toJson();
            return runner.test(() -> factory.parse(new JsonContext(context.modId()), json).getAsBoolean());
        }

    }

}
