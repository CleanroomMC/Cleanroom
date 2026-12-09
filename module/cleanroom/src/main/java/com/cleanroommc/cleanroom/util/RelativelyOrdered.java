/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.util;

import com.cleanroommc.vectra.api.map.objs.Obj2IntMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.queue.objs.ObjPriorityQueue;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;

public interface RelativelyOrdered extends Keyed {

    /**
     * A stable topological sort over {@code before} and {@code after}, with ties broken by id.
     *
     * @param kind what is sorted, for the error message
     * @throws IllegalStateException on a duplicate id, or on a cycle, naming every id left unsorted. That is the cycle
     *                               and everything ordered after it
     */
    static <T extends RelativelyOrdered> List<T> sort(Collection<T> all, String kind) {
        Obj2ObjMap<String, T> byId = Obj2ObjMap.create(all.size());
        for (T each : all) {
            if (byId.put(each.id(), each) != null) {
                throw new IllegalStateException("Two " + kind + " share the id '" + each.id() + "'");
            }
        }
        Obj2ObjMap<String, ObjSet<String>> dependents = Obj2ObjMap.create(all.size());
        Obj2IntMap<String> inDegree = Obj2IntMap.create(all.size());
        byId.forEach((id, _) -> inDegree.put(id, 0));
        for (T each : all) {
            String self = each.id();
            for (String dep : each.after()) {
                if (byId.containsKey(dep) && dependents.computeIfAbsent(dep, _ -> ObjSet.create()).add(self)) {
                    inDegree.put(self, inDegree.get(self) + 1);
                }
            }
            for (String target : each.before()) {
                if (byId.containsKey(target) && dependents.computeIfAbsent(self, _ -> ObjSet.create()).add(target)) {
                    inDegree.put(target, inDegree.get(target) + 1);
                }
            }
        }
        ObjPriorityQueue<String> ready = ObjPriorityQueue.create();
        inDegree.forEach((id, degree) -> {
            if (degree == 0) {
                ready.add(id);
            }
        });
        List<T> out = new ArrayList<>(all.size());
        while (!ready.isEmpty()) {
            String id = ready.removeFirst();
            out.add(byId.get(id));
            inDegree.remove(id);
            ObjSet<String> next = dependents.get(id);
            if (next != null) {
                for (String other : next) {
                    int remaining = inDegree.get(other) - 1;
                    inDegree.put(other, remaining);
                    if (remaining == 0) {
                        ready.add(other);
                    }
                }
            }
        }
        if (!inDegree.isEmpty()) {
            throw new IllegalStateException(kind + " could not be ordered because of a cycle: "
                            + inDegree.keyStream().sorted().toList());
        }
        return out;
    }

    /**
     * Ids this one runs before. Absent ids are ignored.
     */
    default Set<String> before() {
        return Set.of();
    }

    /**
     * Ids this one runs after. Absent ids are ignored.
     */
    default Set<String> after() {
        return Set.of();
    }

}
