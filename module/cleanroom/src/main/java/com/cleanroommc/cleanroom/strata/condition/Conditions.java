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

import com.cleanroommc.cleanroom.mod.Mods;
import com.cleanroommc.cleanroom.strata.Vein;
import com.cleanroommc.cleanroom.util.CleanroomEnvironment;
import com.cleanroommc.cleanroom.util.HideFromUserdev;
import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.cleanroom.util.Namespaced;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonSyntaxException;
import org.apache.maven.artifact.versioning.InvalidVersionSpecificationException;
import org.apache.maven.artifact.versioning.VersionRange;
import org.jspecify.annotations.Nullable;

import net.minecraft.server.MinecraftServer;
import net.minecraft.util.JsonUtils;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.common.crafting.JsonContext;
import net.minecraftforge.fluids.FluidRegistry;
import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraftforge.fml.common.registry.ForgeRegistries;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.registries.ForgeRegistry;
import net.minecraftforge.registries.RegistryManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/**
 * The registered condition types. Mods add theirs through
 * {@link com.cleanroommc.cleanroom.strata.event.StrataSetupEvent#condition}.
 */
public final class Conditions {

    public static final String MEMBER = "conditions";

    private static final Namespaced FLUIDS = new Identifier("cleanroom", "fluids");

    // Writes hold the monitor until the freeze, which publishes immutable copies through these fields
    private volatile Map<Namespaced, ConditionType> types = new ConcurrentHashMap<>();

    private final Set<Vein<?, ?>> reads = new LinkedHashSet<>();
    private final LegacyConditions legacy = new LegacyConditions(this);

    private volatile boolean frozen;

    public Conditions() {
        register(new Identifier("forge", "mod_loaded"), (condition, _) -> Mods.isLoaded(condition.string("modid")));
        register(new Identifier("minecraft", "item_exists"), (condition, context) -> {
            String item = new JsonContext(context.modId()).appendModId(condition.string("item"));
            return ForgeRegistries.ITEMS.containsKey(new ResourceLocation(item));
        });
        register(new Identifier("forge", "not"), (condition, context) -> !context.test(condition.condition("value")));
        register(new Identifier("forge", "and"), (condition, context) -> {
            for (Condition nested : condition.conditions("values")) {
                if (!context.test(nested)) {
                    return false;
                }
            }
            return true;
        });
        register(new Identifier("forge", "or"), (condition, context) -> {
            for (Condition nested : condition.conditions("values")) {
                if (context.test(nested)) {
                    return true;
                }
            }
            return false;
        });
        register(new Identifier("forge", "false"), (_, _) -> false);
        register(new Identifier("cleanroom", "true"), (_, _) -> true);
        register(new Identifier("cleanroom", "dev"), (_, _) -> CleanroomEnvironment.isDevelopment());
        register(new Identifier("cleanroom", "side"), (condition, _) -> matchesSide(condition.string("side")));
        register(new Identifier("cleanroom", "config_value"), new ConfigValue());
        register(new Identifier("cleanroom", "mod"), (condition, _) -> installed(condition, "id"));
        register(new Identifier("cleanroom", "library"), (condition, _) -> installed(condition, "key"));
        register(new Identifier("cleanroom", "exists"), (condition, _) -> {
            ResourceLocation registry = new ResourceLocation(condition.string("registry"));
            String id = condition.string("id");
            if (registry.equals(FLUIDS)) {
                return FluidRegistry.isFluidRegistered(id);
            }
            ForgeRegistry<?> entries = RegistryManager.ACTIVE.getRegistry(registry);
            if (entries == null) {
                throw new JsonSyntaxException("Unknown registry: " + registry);
            }
            return entries.containsKey(new ResourceLocation(id));
        });
    }

    private static boolean installed(Condition condition, String member) {
        String id = condition.string(member);
        String range = condition.has("version") ? condition.string("version") : null;
        if (range != null) {
            try {
                VersionRange.createFromVersionSpec(range);
            } catch (InvalidVersionSpecificationException e) {
                throw new JsonSyntaxException("Invalid version range " + range, e);
            }
        }
        if (member.equals("key")) {
            return range == null ? Mods.hasLibrary(id) : Mods.hasLibrary(id, range);
        }
        return range == null ? Mods.isLoaded(id) : Mods.isLoaded(id, range);
    }

    private static boolean matchesSide(String side) {
        return switch (side) {
            case "client" -> physicalSide().isClient();
            case "server", "dedicated" -> physicalSide().isServer();
            case "integrated" -> {
                if (physicalSide().isServer()) {
                    yield false;
                }
                MinecraftServer server;
                try {
                    server = FMLCommonHandler.instance().getMinecraftServerInstance();
                } catch (NullPointerException _) {
                    yield false;
                }
                yield server != null && !server.isDedicatedServer();
            }
            default ->
                    throw new JsonSyntaxException("Unknown side '" + side
                                    + "', expected client, server, dedicated, or integrated");
        };
    }

    private static Side physicalSide() {
        try {
            return CleanroomEnvironment.side();
        } catch (IllegalStateException _) {
            return FMLCommonHandler.instance().getSide();
        }
    }

    @HideFromUserdev
    public LegacyConditions legacyBridge() {
        return legacy;
    }

    public synchronized void register(Namespaced type, ConditionType condition, Vein<?, ?>... reads) {
        checkOpen();
        Identifier id = Identifier.of(type);
        if (types.putIfAbsent(id, condition) != null) {
            throw new IllegalStateException("Duplicate condition type: " + id);
        }
        this.reads.addAll(List.of(reads));
    }

    synchronized boolean registerIfAbsent(Namespaced type, ConditionType condition) {
        if (frozen) {
            return false;
        }
        return types.putIfAbsent(type, condition) == null;
    }

    @Nullable
    ConditionType lookup(Namespaced type) {
        return types.get(type);
    }

    boolean isFrozen() {
        return frozen;
    }

    public synchronized void reads(Namespaced type, Vein<?, ?>... reads) {
        checkOpen();
        Identifier id = Identifier.of(type);
        if (!types.containsKey(id)) {
            throw new IllegalStateException("Unknown condition type: " + id);
        }
        this.reads.addAll(List.of(reads));
    }

    public synchronized Set<Vein<?, ?>> reads() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(reads));
    }

    public boolean contains(Namespaced type) {
        return types.containsKey(Identifier.of(type));
    }

    public boolean test(Condition condition, String modId) {
        return test(condition, modId, BooleanSupplier::getAsBoolean);
    }

    public boolean test(List<Condition> conditions, String modId) {
        return test(conditions, modId, BooleanSupplier::getAsBoolean);
    }

    public boolean test(Condition condition, String modId, Predicate<BooleanSupplier> forge) {
        return LegacyConditions.withForgeRunner(forge, () -> testOne(condition, newContext(modId)));
    }

    public boolean test(List<Condition> conditions, String modId, Predicate<BooleanSupplier> forge) {
        if (conditions.isEmpty()) {
            return true;
        }
        ConditionContext context = newContext(modId);
        return LegacyConditions.withForgeRunner(forge, () -> {
            for (Condition condition : conditions) {
                if (!testOne(condition, context)) {
                    return false;
                }
            }
            return true;
        });
    }

    public boolean holds(@Nullable JsonElement conditions, String modId, Predicate<BooleanSupplier> forge) {
        if (conditions == null) {
            return true;
        }
        try {
            return test(parse(conditions), modId, forge);
        } catch (IllegalArgumentException e) {
            throw new JsonSyntaxException(e.getMessage(), e);
        }
    }

    public synchronized void freeze() {
        checkOpen();
        types = Map.copyOf(types);
        legacy.freeze();
        frozen = true;
    }

    boolean testOne(Condition condition, ConditionContext context) {
        ConditionType type = types.get(condition.type());
        if (type == null) {
            throw new JsonSyntaxException("Unknown condition type: " + condition.type());
        }
        return type.test(condition, context);
    }

    ConditionContext newContext(String modId) {
        return new ConditionContext(modId, nested -> testOne(nested, newContext(modId)));
    }

    private void checkOpen() {
        if (frozen) {
            throw new IllegalStateException("Conditions are frozen");
        }
    }

    private static List<Condition> parse(JsonElement conditions) {
        if (!conditions.isJsonArray()) {
            throw new JsonSyntaxException("Expected " + MEMBER + " to be an array, was "
                            + JsonUtils.toString(conditions));
        }
        JsonArray array = conditions.getAsJsonArray();
        List<Condition> out = new ArrayList<>(array.size());
        for (JsonElement element : array) {
            out.add(Condition.parse(element));
        }
        return out;
    }

}
