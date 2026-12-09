/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.bedrock;

import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.PrimerOrder;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.PrimerOrder.Stage;
import com.cleanroommc.cleanroom.util.RelativelyOrdered;
import com.cleanroommc.vectra.api.map.objs.Obj2IntMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * A mod's primer as its descriptor declares it, known before its class loads.
 *
 * @param id        the mod's id
 * @param className internal name of the class that implements {@code Primer}
 * @param order     when the primer starts
 */
public record DeclaredPrimer(String id, String className, PrimerOrder order) implements RelativelyOrdered {

    /**
     * The primers of every mod with one.
     *
     * @param mods     every declared mod, with or without a primer
     * @param problems joined by cycles and by primers ordered against one in a stage that can't allow it
     * @return one list per {@link Stage}, each in start order
     */
    public static List<List<DeclaredPrimer>> resolve(List<ModDescriptor> mods, List<String> problems) {
        Obj2ObjMap<String, DeclaredPrimer> byId = Obj2ObjMap.create();
        List<List<DeclaredPrimer>> stages = List.of(new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        for (ModDescriptor mod : mods) {
            String className = mod.code().entrypoints().primer();
            if (className != null) {
                DeclaredPrimer primer = new DeclaredPrimer(mod.id(), className, Objects.requireNonNullElse(mod.code()
                                        .primer(),
                                PrimerOrder.DEFAULT));
                byId.put(primer.id(), primer);
                stages.get(primer.order().stage().ordinal()).add(primer);
            }
        }
        byId.valueStream().forEach(primer -> {
            Stage stage = primer.order().stage();
            for (String id : primer.after()) {
                DeclaredPrimer other = byId.get(id);
                if (other != null && other.order().stage().compareTo(stage) > 0) {
                    problems.add(primer.stageProblem("after", other));
                }
            }
            for (String id : primer.before()) {
                DeclaredPrimer other = byId.get(id);
                if (other != null && other.order().stage().compareTo(stage) < 0) {
                    problems.add(primer.stageProblem("before", other));
                }
            }
        });
        List<List<DeclaredPrimer>> out = new ArrayList<>(stages.size());
        for (List<DeclaredPrimer> stage : stages) {
            try {
                out.add(List.copyOf(RelativelyOrdered.sort(stage, "Primers")));
            } catch (IllegalStateException e) {
                problems.add(e.getMessage());
                out.add(List.of());
            }
        }
        return List.copyOf(out);
    }

    /**
     * Where each legacy primer starts in the legacy pass. A primer starts directly after the last present coremod it
     * starts after, or else directly before the first present coremod it starts before. A primer whose coremods are
     * all absent starts first.
     *
     * @param legacy  the legacy stage in start order
     * @param plugins each step of the pass in run order, the {@code IFMLLoadingPlugin} class it runs or null
     * @return in run order
     * @throws IllegalStateException when the coremods a primer names, or the primers it names, can't all hold
     */
    public static List<Placed> place(List<DeclaredPrimer> legacy, List<@Nullable String> plugins) {
        Obj2IntMap<String> at = Obj2IntMap.create(plugins.size());
        for (int i = 0; i < plugins.size(); i++) {
            if (plugins.get(i) != null) {
                at.put(plugins.get(i), i);
            }
        }
        Map<String, Placed> byId = new HashMap<>();
        List<Placed> out = new ArrayList<>(legacy.size());
        for (DeclaredPrimer primer : legacy) {
            int after = primer.order()
                    .coremodsAfter()
                    .stream()
                    .mapToInt(name -> at.getOrDefault(name, -1))
                    .max()
                    .orElse(-1);
            int before = primer.order()
                    .coremodsBefore()
                    .stream()
                    .mapToInt(name -> at.getOrDefault(name, -1))
                    .filter(index -> index >= 0)
                    .min()
                    .orElse(-1);
            if (after >= 0 && before >= 0 && after >= before) {
                throw new IllegalStateException("Primer '" + primer.id() + "' must start after " + plugins.get(after)
                                + " and before " + plugins.get(before) + ", but " + plugins.get(after)
                                + " runs later in the legacy pass");
            }
            Placed placed = after >= 0
                    ? new Placed(primer, after + 1, after)
                    : before >= 0 ? new Placed(primer, before, before) : unanchored(primer, out);
            byId.put(primer.id(), placed);
            out.add(placed);
        }
        for (Placed placed : out) {
            for (String id : placed.primer().after()) {
                Placed other = byId.get(id);
                if (other != null && other.position() > placed.position()) {
                    throw new IllegalStateException(placed.primer().passProblem("after", other.primer()));
                }
            }
            for (String id : placed.primer().before()) {
                Placed other = byId.get(id);
                if (other != null && other.position() < placed.position()) {
                    throw new IllegalStateException(placed.primer().passProblem("before", other.primer()));
                }
            }
        }
        // Stable, so primers at one position keep their start order
        out.sort((a, b) -> Integer.compare(a.position(), b.position()));
        return out;
    }

    /**
     * A primer no present coremod places goes first, or beside the last primer it starts after.
     *
     * @param earlier the primers placed so far, in start order
     */
    private static Placed unanchored(DeclaredPrimer primer, List<Placed> earlier) {
        Placed last = null;
        for (Placed placed : earlier) {
            if ((primer.after().contains(placed.primer().id()) || placed.primer().before().contains(primer.id()))
                    && (last == null || placed.position() > last.position())) {
                last = placed;
            }
        }
        return last == null ? new Placed(primer, 0, 0) : new Placed(primer, last.position(), last.slot());
    }

    @Override
    public Set<String> before() {
        return Set.copyOf(order.before());
    }

    @Override
    public Set<String> after() {
        return Set.copyOf(order.after());
    }

    private String stageProblem(String relation, DeclaredPrimer other) {
        return "Primer '" + id + "' must start " + relation + " '" + other.id() + "', but '" + id + "' starts in the "
                + order.stage().name().toLowerCase(Locale.ROOT) + " stage and '" + other.id() + "' in the "
                + other.order().stage().name().toLowerCase(Locale.ROOT) + " stage";
    }

    private String passProblem(String relation, DeclaredPrimer other) {
        return "Primer '" + id + "' must start " + relation + " '" + other.id() + "', but the coremods they name put "
                + "them the other way round in the legacy pass";
    }

    /**
     * A legacy primer's place in the legacy pass.
     *
     * @param primer   the primer placed
     * @param position the index in the pass's steps it starts before, or the step count to start last
     * @param slot     the step whose order the primer's step takes, for transformers it registers the old way
     */
    public record Placed(DeclaredPrimer primer, int position, int slot) { }

}
