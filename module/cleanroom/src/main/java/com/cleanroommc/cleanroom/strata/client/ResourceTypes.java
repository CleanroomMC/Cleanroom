/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata.client;

import com.cleanroommc.cleanroom.strata.VanillaLang;
import com.cleanroommc.cleanroom.strata.Vein;
import com.cleanroommc.cleanroom.util.HideFromUserdev;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;

import net.minecraftforge.client.resource.IResourceType;
import net.minecraftforge.client.resource.VanillaResourceType;

import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Which of Forge's resource types each client category belongs to, so a selective resource reload knows what to take.
 */
@HideFromUserdev(replacement = "com.cleanroommc.cleanroom.strata.StrataSystem.reload")
public final class ResourceTypes {

    /**
     * What the integrated server reads, for Forge mods that want it in a selective resource reload.
     */
    public static final IResourceType SERVER_DATA = new IResourceType() { };

    private static final Obj2ObjMap<Vein<?, ?>, Set<IResourceType>> BOUND = Obj2ObjMap.concurrentIdentity();

    static {
        bind(VanillaLang.CLIENT_LANG, VanillaResourceType.LANGUAGES);
        bind(VanillaSounds.SOUNDS, VanillaResourceType.SOUNDS);
    }

    private ResourceTypes() { }

    /**
     * Limits {@code vein} to selective reloads of any of these types, beside the ones it already has. A category with no
     * type takes part in every resource reload, as a plain {@code IResourceManagerReloadListener} does.
     *
     * @throws IllegalArgumentException for a server category
     */
    public static void bind(Vein<?, ?> vein, IResourceType first, IResourceType... more) {
        if (!vein.basin().side().isClient()) {
            throw new IllegalArgumentException("Strata category '" + vein.key()
                            + "' lives on the server, which reads no resources");
        }
        Set<IResourceType> types = new HashSet<>(Arrays.asList(more));
        types.add(first);
        BOUND.merge(vein, Set.copyOf(types), (bound, added) -> {
            Set<IResourceType> all = new HashSet<>(bound);
            all.addAll(added);
            return Set.copyOf(all);
        });
    }

    /**
     * Whether a resource reload limited to {@code types} takes {@code vein}.
     */
    public static boolean selects(Predicate<IResourceType> types, Vein<?, ?> vein) {
        Set<IResourceType> bound = BOUND.get(vein);
        return bound == null || bound.stream().anyMatch(types);
    }

    /**
     * Every type {@code veins} belong to.
     */
    public static Set<IResourceType> of(Collection<? extends Vein<?, ?>> veins) {
        Set<IResourceType> types = new HashSet<>();
        veins.forEach(vein -> types.addAll(BOUND.getOrDefault(vein, Set.of())));
        return types;
    }

}
