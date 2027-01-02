/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata.command;

import com.cleanroommc.cleanroom.boot.util.Parallelism;
import com.cleanroommc.cleanroom.event.EventScope;
import com.cleanroommc.cleanroom.event.internal.Entry;
import com.cleanroommc.cleanroom.event.internal.Space;
import com.cleanroommc.cleanroom.label.LabelCommand;
import com.cleanroommc.cleanroom.label.LabelIndex;
import com.cleanroommc.cleanroom.strata.Basin;
import com.cleanroommc.cleanroom.strata.Decoder;
import com.cleanroommc.cleanroom.strata.Preparation;
import com.cleanroommc.cleanroom.strata.StrataLifecycle;
import com.cleanroommc.cleanroom.strata.StrataPipeline;
import com.cleanroommc.cleanroom.strata.StrataRegistry;
import com.cleanroommc.cleanroom.strata.StrataSystem;
import com.cleanroommc.cleanroom.strata.VanillaAdvancements;
import com.cleanroommc.cleanroom.strata.VanillaFuels;
import com.cleanroommc.cleanroom.strata.VanillaLootTables;
import com.cleanroommc.cleanroom.strata.VanillaRecipes;
import com.cleanroommc.cleanroom.strata.VanillaSmelting;
import com.cleanroommc.cleanroom.strata.Vein;
import com.cleanroommc.cleanroom.strata.client.NamespaceFolderPack;
import com.cleanroommc.cleanroom.strata.condition.Conditions;
import com.cleanroommc.cleanroom.strata.dialect.JsonDialect;
import com.cleanroommc.cleanroom.strata.event.EventRules;
import com.cleanroommc.cleanroom.strata.merge.Deposit;
import com.cleanroommc.cleanroom.strata.merge.Overrides;
import com.cleanroommc.cleanroom.strata.source.Discovery;
import com.cleanroommc.cleanroom.strata.source.PackOrder;
import com.cleanroommc.cleanroom.strata.source.Sample;
import com.cleanroommc.cleanroom.strata.source.Strata;
import com.cleanroommc.cleanroom.strata.source.Stratum;
import com.cleanroommc.cleanroom.strata.source.StratumProviders;
import com.cleanroommc.cleanroom.strata.sync.StrataSync;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.cleanroom.util.Namespaced;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.jspecify.annotations.Nullable;

import net.minecraft.command.CommandBase;
import net.minecraft.command.CommandException;
import net.minecraft.command.ICommandSender;
import net.minecraft.command.WrongUsageException;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.text.TextComponentString;
import net.minecraft.util.text.TextFormatting;
import net.minecraftforge.fml.common.eventhandler.EventBus;
import net.minecraftforge.fml.relauncher.Side;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * {@code /strata} and {@code /strataclient} commands for inspecting, checking, reloading, and diagnosing Strata.
 */
public final class CommandStrata extends CommandBase {

    private static final AtomicInteger THREADS = new AtomicInteger();
    @SuppressWarnings("unchecked") private static final Map<Vein<?, ?>, Inspector> INSPECTORS = Map.of(
            VanillaRecipes.RECIPES, new Inspector(VanillaRecipes::outside, VanillaRecipes::withConstants,
                    VanillaRecipes::evaluate, VanillaRecipes::json, VanillaRecipes::holds),
            VanillaAdvancements.ADVANCEMENTS, new Inspector(_ -> List.of(), Function.identity(),
                    entry -> VanillaAdvancements.evaluate((Deposit<JsonObject>) entry),
                    entry -> (JsonObject) entry.value(), (entry, conditions) -> VanillaAdvancements.evaluate(
                                    new Deposit<>(entry.id(), entry.source(), conditions))
                            != null));

    private final String name;
    private final Side side;
    private final Executor scheduler;
    private final StrataRegistry registry;
    private final Supplier<StrataPipeline> pipeline;

    public CommandStrata(String name, Side side, Executor scheduler) {
        this.name = name;
        this.side = side;
        this.scheduler = scheduler;
        this.registry = StrataSystem.registry();
        this.pipeline = side.isClient() ? StrataSystem::clientPipeline : StrataSystem::pipeline;
    }

    private static List<String> report(StrataPipeline.Check check) {
        List<String> lines = new ArrayList<>();
        int problems = 0;
        int unchecked = 0;
        for (StrataPipeline.CategoryCheck category : check.categories()) {
            boolean finishUnchecked = category.baked() && !category.finishChecked();
            if (category.problems().isEmpty() && !finishUnchecked) {
                continue;
            }
            problems += category.problems().size();
            unchecked += finishUnchecked ? 1 : 0;
            lines.add(TextFormatting.YELLOW + "[" + category.vein().key() + "] " + category.files() + " file(s), "
                            + category.problems().size() + " problem(s)"
                            + (category.baked() ? "" : TextFormatting.RED + ", a reload would keep its previous state")
                            + (finishUnchecked ? TextFormatting.GRAY + ", its finish can't be checked" : ""));
            category.problems()
                    .forEach(problem -> CleanroomLog.strata().warn("[{}] {}", category.vein().key(), problem));
        }
        lines.addFirst("Strata checked " + check.categories().size() + " categories in " + check.millis()
                        + " ms and applied nothing, "
                        + (problems == 0 ? TextFormatting.GREEN + "no problems" : problems + " problem(s)")
                        + (unchecked == 0 ? "" : TextFormatting.GRAY + ", " + unchecked + " finish(es) unchecked"));
        lines.add(problems == 0
                        ? "Overrides and collisions between strata are in the log"
                        : "The log names each problem, and overrides and collisions between strata");
        return lines;
    }

    private static List<String> layers(Vein<?, ?> vein, Namespaced id, List<Layer> read, boolean explain) {
        Inspector inspector = INSPECTORS.get(vein);
        List<String> lines = new ArrayList<>();
        lines.add("[" + vein.key() + "] " + id + ", lowest layer first:");
        List<String> standing = new ArrayList<>();
        String removedBy = null;
        for (Layer layer : inspector == null ? read : withOutsideCode(inspector, id, read)) {
            Deposit<?> entry = layer.entry();
            String outcome = layer.failure();
            if (outcome == null) {
                try {
                    entry = entry != null && inspector != null ? inspector.evaluate().apply(entry) : entry;
                    outcome = entry == null ? "conditioned out" : entry.removes() ? "removes it" : "loaded";
                } catch (RuntimeException e) {
                    outcome = malformed(e);
                    entry = null;
                }
            }
            if (entry != null && entry.removes()) {
                removedBy = standing.isEmpty() ? removedBy : layer.stratum().name();
                standing.clear();
            } else if (entry != null) {
                standing.add(layer.stratum().name());
            }
            String band = explain
                    ? TextFormatting.GRAY + "[" + layer.stratum().band().name().toLowerCase(Locale.ROOT) + "] "
                            + TextFormatting.RESET
                    : "";
            lines.add("  " + band + layer.label() + ", " + outcome);
            if (explain) {
                layer.conditions().forEach(condition -> lines.add("    " + condition));
                ownedConditions(inspector, layer.entry()).forEach(condition -> lines.add("    " + condition));
            }
        }
        if (!standing.isEmpty()) {
            String top = standing.removeLast();
            lines.add("  Top contributing layer '" + top + "'" + (standing.isEmpty()
                                    ? ""
                                    : ", above '" + String.join("', '", standing) + "'"));
        } else {
            lines.add(removedBy == null ? "  Nothing defines it" : "  '" + removedBy + "' removes it");
        }
        return lines;
    }

    private static List<Layer> withOutsideCode(Inspector inspector, Namespaced id, List<Layer> read) {
        List<Deposit<?>> outside = inspector.outside().apply(id);
        if (outside.isEmpty()) {
            return read;
        }
        List<Layer> out = new ArrayList<>(read);
        for (Deposit<?> entry : outside) {
            Stratum.Band band = entry.source().band();
            int at = 0;
            while (band == Stratum.Band.EDITS && at < out.size() && out.get(at).stratum().band().compareTo(band) < 0) {
                at++;
            }
            out.add(at, Layer.code(entry));
        }
        return out;
    }

    private static List<String> ownedConditions(@Nullable Inspector inspector, @Nullable Deposit<?> entry) {
        if (inspector == null || entry == null || !entry.source().legacy()) {
            return List.of();
        }
        JsonObject json = inspector.json().apply(entry);
        return json == null ? List.of() : conditions(json, only -> inspector.testCondition().test(entry, only));
    }

    private static List<String> conditions(JsonObject document, Predicate<JsonObject> test) {
        if (!(document.get(Conditions.MEMBER) instanceof JsonArray conditions)) {
            return List.of();
        }
        List<String> lines = new ArrayList<>();
        for (JsonElement condition : conditions) {
            JsonArray alone = new JsonArray();
            alone.add(condition);
            JsonObject only = new JsonObject();
            only.add(Conditions.MEMBER, alone);
            String outcome;
            try {
                outcome = test.test(only) ? TextFormatting.GREEN + "holds" : TextFormatting.YELLOW + "fails";
            } catch (RuntimeException e) {
                outcome = malformed(e);
            }
            lines.add(condition + ": " + outcome);
        }
        return lines;
    }

    private static List<String> events(String name) throws CommandException {
        Class<?> type;
        try {
            type = Class.forName(name, false, CommandStrata.class.getClassLoader());
        } catch (ClassNotFoundException | LinkageError e) {
            throw new CommandException("No class '" + name + "'");
        }
        if (!com.cleanroommc.cleanroom.event.Event.class.isAssignableFrom(type) || type.isInterface()) {
            throw new CommandException(name + " is not an event class");
        }
        List<Entry> entries;
        if (net.minecraftforge.fml.common.eventhandler.Event.class.isAssignableFrom(type)) {
            Space space = EventScope.GLOBAL.space();
            EventBus bus = space.busFor(type);
            if (bus == null) {
                entries = List.of();
            } else {
                try {
                    entries = space.route(type).listeners(space.indexOf(bus));
                } catch (IllegalArgumentException e) {
                    throw new CommandException(e.getMessage());
                }
            }
        } else {
            entries = EventScope.GLOBAL.space().route(type).listeners(Entry.ALL_LANES);
        }
        List<String> lines = new ArrayList<>(entries.size() + 1);
        lines.add(entries.size() + " listener(s) of " + type.getName() + ", in dispatch order:");
        if (EventRules.disabled(type)) {
            lines.add(TextFormatting.RED + "  events.json disables this event, so no listener receives it");
        }
        for (Entry entry : entries) {
            EventRules.Subscriber identity = entry.identity();
            List<String> selectors = identity == null ? List.of("raw listener, no selector") : identity.selectors();
            lines.add("  " + EventRules.priorityName(entry.priority()) + ' '
                            + entry.kind().name().toLowerCase(Locale.ROOT) + ' ' + TextFormatting.GREEN
                            + selectors.getFirst() + TextFormatting.GRAY
                            + selectors.stream()
                                    .skip(1)
                                    .map(selector -> ", " + selector)
                                    .collect(Collectors.joining()));
        }
        return lines;
    }

    private static String malformed(Exception e) {
        Throwable cause = Parallelism.unwrap(e);
        String message = cause.getMessage();
        return TextFormatting.RED + "malformed: " + (message == null ? cause : message) + TextFormatting.RESET;
    }

    private static void send(ICommandSender sender, List<String> lines) {
        lines.forEach(line -> sender.sendMessage(new TextComponentString(line)));
    }

    /**
     * What {@code live} holds an entry for, or null when it can't be told.
     */
    private static @Nullable Collection<?> entries(@Nullable Object live) {
        return switch (live) {
            case Overrides<?> overrides -> overrides.byId().keySet();
            case LabelIndex<?> labels -> labels.labels();
            case VanillaRecipes.Recipes recipes -> recipes.ids();
            case VanillaLootTables.LootTables loot -> loot.tables().keySet();
            case VanillaAdvancements.Advancements advancements -> advancements.advancements().keySet();
            case VanillaSmelting.Smelting smelting -> smelting.ids();
            case VanillaFuels.Fuels fuels -> fuels.ids();
            case Map<?, ?> map -> map.keySet();
            case Collection<?> collection -> collection;
            case null, default -> null;
        };
    }

    private static @Nullable Deposit<?> prepareEntry(Vein<?, ?> vein, @Nullable Deposit<?> entry) {
        if (entry == null) {
            return null;
        }
        Inspector inspector = INSPECTORS.get(vein);
        return inspector == null ? entry : inspector.prepareEntry().apply(entry);
    }

    @Override
    public String getName() {
        return name;
    }

    @Override
    public String getUsage(ICommandSender sender) {
        return "/" + name + " <dump <basin> <category> <id>|explain <basin>/<category> <id>|packs [basin]|veins|"
                + "check|reload [<basin>/<category>...]|events <event class>|" + (side.isClient() ? "" : "sync status|")
                + LabelCommand.USAGE + ">";
    }

    @Override
    public boolean checkPermission(MinecraftServer server, ICommandSender sender) {
        return side.isClient() || super.checkPermission(server, sender);
    }

    @Override
    public int getRequiredPermissionLevel() {
        return 2;
    }

    @Override
    public void execute(MinecraftServer server, ICommandSender sender, String[] args) throws CommandException {
        switch (args.length == 0 ? "" : args[0]) {
            case "labels" -> LabelCommand.execute(sender, Arrays.copyOfRange(args, 1, args.length), side, scheduler);
            case "events" -> {
                expect(sender, args.length == 2);
                send(sender, events(args[1]));
            }
            case "check" -> {
                expect(sender, args.length == 1);
                check(sender);
            }
            case "packs" -> {
                expect(sender, args.length == 1 || args.length == 2);
                packs(server, sender, args.length == 2 ? args[1] : null);
            }
            case "veins" -> {
                expect(sender, args.length == 1);
                send(sender, veinLines());
            }
            case "reload" -> {
                List<Vein<?, ?>> veins = new ArrayList<>();
                for (String key : Arrays.asList(args).subList(1, args.length)) {
                    veins.add(vein(key));
                }
                if (veins.isEmpty()) {
                    veins.addAll(veins());
                }
                StrataLifecycle.report(sender, StrataSystem.reload(veins), scheduler, null);
            }
            case "dump" -> {
                expect(sender, args.length == 4);
                inspect(server, sender, args[1] + '/' + args[2], args[3], false);
            }
            case "explain" -> {
                expect(sender, args.length == 3);
                inspect(server, sender, args[1], args[2], true);
            }
            case "sync" -> {
                expect(sender, args.length == 2 && args[1].equals("status"));
                if (side.isClient()) {
                    throw new CommandException("Only the server syncs, so only /strata shows its status");
                }
                StrataSync sync = StrataSystem.sync();
                if (sync == null) {
                    throw new CommandException("No server is running");
                }
                send(sender, sync.status());
            }
            default -> throw new WrongUsageException(getUsage(sender));
        }
    }

    @Override
    public List<String> getTabCompletions(MinecraftServer server, ICommandSender sender, String[] args,
            @Nullable BlockPos target) {
        if (args.length == 1) {
            List<String> subcommands = new ArrayList<>(List.of("dump", "explain", "packs", "veins", "check", "reload",
                    "events", "labels"));
            if (side.isServer()) {
                subcommands.add("sync");
            }
            return getListOfStringsMatchingLastWord(args, subcommands);
        }
        return switch (args[0]) {
            case "labels" -> LabelCommand.complete(Arrays.copyOfRange(args, 1, args.length), side);
            case "packs" ->
                    args.length == 2
                            ? getListOfStringsMatchingLastWord(args, basins().stream().map(Basin::id).toList())
                            : List.of();
            case "dump" ->
                    switch (args.length) {
                        case 2 -> getListOfStringsMatchingLastWord(args, basins().stream().map(Basin::id).toList());
                        case 3 ->
                                getListOfStringsMatchingLastWord(args,
                                        veins()
                                                .stream()
                                                .filter(vein -> vein.basin().id().equals(args[1]))
                                                .map(Vein::category)
                                                .toList());
                        case 4 -> getListOfStringsMatchingLastWord(args, entryIds(args[1] + '/' + args[2]));
                        default -> List.of();
                    };
            case "explain" ->
                    switch (args.length) {
                        case 2 -> getListOfStringsMatchingLastWord(args, veins().stream().map(Vein::key).toList());
                        case 3 -> getListOfStringsMatchingLastWord(args, entryIds(args[1]));
                        default -> List.of();
                    };
            case "reload" -> {
                List<String> selected = Arrays.asList(args).subList(1, args.length - 1);
                yield getListOfStringsMatchingLastWord(args,
                        veins().stream().map(Vein::key).filter(key -> !selected.contains(key)).toList());
            }
            case "sync" ->
                    args.length == 2 && side.isServer() ? getListOfStringsMatchingLastWord(args, "status") : List.of();
            default -> List.of();
        };
    }

    private void expect(ICommandSender sender, boolean usage) throws WrongUsageException {
        if (!usage) {
            throw new WrongUsageException(getUsage(sender));
        }
    }

    private List<Basin> basins() {
        return registry.basins().stream().filter(basin -> basin.side() == side).toList();
    }

    private List<Vein<?, ?>> veins() {
        return registry.veins().stream().filter(vein -> vein.basin().side() == side).toList();
    }

    private Vein<?, ?> vein(String key) throws CommandException {
        Vein<?, ?> vein = registry.get(key);
        if (vein == null || vein.basin().side() != side) {
            throw new CommandException("No Strata category '" + key + "' is registered");
        }
        return vein;
    }

    private List<String> entryIds(String key) {
        Vein<?, ?> vein = registry.get(key);
        Collection<?> entries = vein == null || vein.basin().side() != side ? null : entries(vein.live(side));
        return entries == null
                ? List.of()
                : entries.stream().filter(Namespaced.class::isInstance).map(Object::toString).sorted().toList();
    }

    private List<String> veinLines() {
        List<Vein<?, ?>> list = veins();
        List<String> lines = new ArrayList<>(list.size() + 1);
        lines.add(list.size() + " Strata category(ies) on " + side.name().toLowerCase(Locale.ROOT) + ":");
        for (Vein<?, ?> vein : list) {
            String sync = vein.schema() == null ? "local" : vein.required() ? "synced" : "synced, optional";
            Collection<?> entries = entries(vein.live(side));
            String count = entries == null ? "" : ", " + entries.size() + " entries";
            lines.add("  " + vein.key() + " (" + sync + count + ")");
        }
        return lines;
    }

    private Basin basin(@Nullable String id) throws CommandException {
        List<Basin> onSide = basins();
        Basin preferred = side.isClient() ? Basin.ASSETS : Basin.DATA;
        for (Basin basin : onSide) {
            if (id == null ? basin == preferred : basin.id().equals(id)) {
                return basin;
            }
        }
        if (id != null) {
            throw new CommandException("No Strata basin '" + id + "' is registered");
        }
        if (onSide.isEmpty()) {
            throw new CommandException("No Strata basin is registered on " + side.name().toLowerCase(Locale.ROOT));
        }
        return onSide.getFirst();
    }

    private void packs(MinecraftServer server, ICommandSender sender, @Nullable String basinId)
            throws CommandException {
        Basin basin = basin(basinId);
        Supplier<List<Stratum>> sources = basin.provider().capture();
        Path instancePacks = StratumProviders.strataPacksDir();
        Path worldPacks = side.isServer() ? StratumProviders.worldPacksDir(server) : null;
        Thread.ofVirtual().name("cleanroom-strata-packs-" + THREADS.getAndIncrement()).start(() -> {
            List<String> lines = new ArrayList<>();
            try (Strata strata = new Strata(sources.get())) {
                List<Stratum> layers = strata.layers();
                lines.add("[" + basin.id() + "] " + layers.size() + " active layer(s), lowest first:");
                for (Stratum layer : layers) {
                    lines.add("  " + TextFormatting.GRAY + "[" + layer.band().name().toLowerCase(Locale.ROOT) + "] "
                                    + TextFormatting.RESET + layer.name());
                }
            } catch (Exception e) {
                lines.add(TextFormatting.RED + "Could not read packs of '" + basin.id() + "': "
                                + Parallelism.unwrap(e));
            }
            Set<String> disabled = new TreeSet<>(PackOrder.read(instancePacks).disabled());
            disabled.addAll(PackOrder.read(worldPacks).disabled());
            if (!disabled.isEmpty()) {
                lines.add("Disabled in order.json: " + String.join(", ", disabled));
            }
            scheduler.execute(() -> send(sender, lines));
        });
    }

    private void check(ICommandSender sender) {
        pipeline.get().check(Set.copyOf(basins()), scheduler).whenComplete((check, error) -> scheduler.execute(() -> {
            List<String> lines = new ArrayList<>(error != null
                            ? List.of(TextFormatting.RED + "Strata check failed: " + Parallelism.unwrap(error))
                            : report(check));
            if (side.isClient() && NamespaceFolderPack.strataChanged()) {
                lines.add(TextFormatting.YELLOW + "strata/ changed since the last resource reload, which this check "
                                + "read assets from. Press F3+T to read the changes");
            }
            send(sender, lines);
        }));
    }

    private void inspect(MinecraftServer server, ICommandSender sender, String key, String path, boolean explain)
            throws CommandException {
        Vein<?, ?> vein = vein(key);
        Namespaced id = Identifier.parse(path);
        Supplier<List<Stratum>> sources = vein.basin().provider().capture();
        Preparation run = pipeline.get().preparation(side.isClient()
                        ? scheduler
                        : task -> {
                            if (!server.isServerRunning()) {
                                throw new CancellationException("The server stopped");
                            }
                            scheduler.execute(task);
                        });
        String kind = explain ? "explain-" : "dump-";
        Thread.ofVirtual().name("cleanroom-strata-" + kind + THREADS.getAndIncrement()).start(() -> {
            List<Layer> layers;
            try {
                layers = run.reading(vein, () -> read(run, vein, sources, id, explain));
            } catch (Exception e) {
                String failure = TextFormatting.RED + "Could not read the layers of " + id + ": "
                        + Parallelism.unwrap(e);
                scheduler.execute(() -> send(sender, List.of(failure)));
                return;
            }
            scheduler.execute(() -> send(sender, layers(vein, id, layers, explain)));
        });
    }

    private List<Layer> read(Preparation run, Vein<?, ?> vein, Supplier<List<Stratum>> sources, Namespaced id,
            boolean explain) {
        List<Layer> code = new ArrayList<>();
        List<Layer> edits = new ArrayList<>();
        for (Deposit<?> entry : run.entries(vein)) {
            if (entry.id().equals(id)) {
                (entry.source().band() == Stratum.Band.EDITS ? edits : code).add(Layer.code(prepareEntry(vein, entry)));
            }
        }
        List<Layer> layers = new ArrayList<>(code);
        try (Strata strata = new Strata(sources.get())) {
            for (Stratum stratum : strata) {
                if (stratum.band().compareTo(Stratum.Band.EDITS) > 0) {
                    layers.addAll(edits);
                    edits.clear();
                }
                for (Sample resource : Discovery.files(vein, stratum, id)) {
                    layers.add(read(run, vein, resource, explain));
                }
            }
        }
        layers.addAll(edits);
        return layers;
    }

    private Layer read(Preparation run, Vein<?, ?> vein, Sample resource, boolean explain) {
        Stratum stratum = resource.stratum();
        Decoder<?> decoder = vein.decoder(resource.name());
        String label = stratum.name() + ": " + resource.name();
        List<String> conditions = List.of();
        try {
            byte[] raw = resource.read();
            if (explain) {
                conditions = conditions(run, decoder, resource, raw);
            }
            Deposit<?> entry = run.decode(decoder, resource, raw);
            return new Layer(stratum, label, prepareEntry(vein, entry), conditions, null);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Layer(stratum, label, null, conditions, "interrupted");
        } catch (Exception e) {
            return new Layer(stratum, label, null, conditions, malformed(e));
        }
    }

    private List<String> conditions(Preparation run, Decoder<?> decoder, Sample resource, byte[] raw)
            throws IOException {
        if (!decoder.conditional()
                || resource.legacy() && decoder.ownsLegacyConditions()
                || !(JsonDialect.parse(raw, resource::file) instanceof JsonObject document)) {
            return List.of();
        }
        return conditions(document, only -> run.holds(resource, only.getAsJsonArray(Conditions.MEMBER).get(0)));
    }

    private record Inspector(Function<Namespaced, List<Deposit<?>>> outside,
            Function<Deposit<?>, @Nullable Deposit<?>> prepareEntry,
            Function<Deposit<?>, @Nullable Deposit<?>> evaluate,
            Function<Deposit<?>, @Nullable JsonObject> json,
            BiPredicate<Deposit<?>, JsonObject> testCondition) { }

    private record Layer(Stratum stratum,
            String label,
            @Nullable Deposit<?> entry,
            List<String> conditions,
            @Nullable String failure) {

        static Layer code(Deposit<?> entry) {
            return new Layer(entry.source(), entry.source().name(), entry, List.of(), null);
        }

    }

}
