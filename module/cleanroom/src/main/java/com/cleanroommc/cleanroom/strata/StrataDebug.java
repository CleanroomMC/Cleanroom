/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata;

import com.cleanroommc.cleanroom.marshal.Marshals;
import com.cleanroommc.cleanroom.strata.merge.Overrides;
import com.cleanroommc.cleanroom.strata.source.Stratum;
import com.cleanroommc.cleanroom.strata.sync.SyncSchema;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.Namespaced;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;

import net.minecraft.util.JsonUtils;

import java.util.function.Function;

/**
 * The categories {@code -Dcleanroom.strata.debug=true} registers.
 */
final class StrataDebug {

    /**
     * {@code data/<ns>/strata_test/*.json} with a {@code message}, logged after every reload and synced to clients, which
     * log what they receive.
     */
    private static final Vein<String, Obj2ObjOrderedMap<Namespaced, String>> DATA = Vein
            .server("strata_test", Decoder.json(json -> JsonUtils.getString(json.getAsJsonObject(), "message")))
            .overriding()
            .bake(debug(Basin.DATA))
            .empty(Obj2ObjOrderedMap.of())
            .sync(SyncSchema.version(1, Marshals.TEXT).keyed(map -> map, map -> {
                        CleanroomLog.strata().info("[strata_test] Client received {}", map);
                        return Obj2ObjOrderedMap.copyOf(map);
                    }))
            .build();
    /**
     * {@code assets/<ns>/strata_test/*.json} from the client's resource packs, logged after every resource reload.
     */
    private static final Vein<String, Obj2ObjOrderedMap<Namespaced, String>> ASSETS = Vein
            .client("strata_test", Decoder.json(json -> JsonUtils.getString(json.getAsJsonObject(), "message")))
            .overriding()
            .bake(debug(Basin.ASSETS))
            .empty(Obj2ObjOrderedMap.of())
            .build();

    private StrataDebug() { }

    static void register(StrataRegistry registry) {
        registry.register("cleanroom", DATA, ASSETS);
    }

    private static Function<Overrides<String>, Obj2ObjOrderedMap<Namespaced, String>> debug(Basin basin) {
        return merged -> {
            merged.byId()
                    .forEach((id, value) -> CleanroomLog.strata()
                            .info("[{}/strata_test] {} = '{}' from '{}', overriding {}", basin, id, value.value(),
                                    value.source().name(), value.overridden().stream().map(Stratum::name).toList()));
            return merged.values();
        };
    }

}
