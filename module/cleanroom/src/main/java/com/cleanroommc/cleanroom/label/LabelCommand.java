/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.label;

import com.cleanroommc.cleanroom.boot.util.Parallelism;
import com.cleanroommc.cleanroom.strata.StrataSystem;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.cleanroom.util.Namespaced;

import com.google.gson.JsonParseException;
import org.jspecify.annotations.Nullable;

import net.minecraft.command.CommandBase;
import net.minecraft.command.CommandException;
import net.minecraft.command.ICommandSender;
import net.minecraft.command.WrongUsageException;
import net.minecraft.util.text.TextComponentString;
import net.minecraft.util.text.TextFormatting;
import net.minecraftforge.fml.relauncher.Side;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

/**
 * {@code /strata labels} and {@code /strataclient labels}: {@code of}, {@code list}, and server-side {@code explain}.
 */
public final class LabelCommand {

    public static final String USAGE = "labels <of <kind> <element>|list <kind> <label>|"
            + "explain <kind> <label> [element]>";

    private static final int MAX_LINES = 20;

    private LabelCommand() { }

    public static void execute(ICommandSender sender, String[] args, Side side, Executor scheduler)
            throws CommandException {
        if (args.length < 3) {
            throw new WrongUsageException(USAGE);
        }
        LabelableImpl<?> kind = kind(args[1]);
        switch (args[0]) {
            case "of" -> send(sender, of(kind, CommandBase.buildString(args, 2)));
            case "list" -> {
                if (args.length != 3) {
                    throw new WrongUsageException(USAGE);
                }
                send(sender, list(kind, Identifier.parse(args[2])));
            }
            case "explain" -> {
                if (side.isClient()) {
                    throw new CommandException("Only the server reads label files, so only /strata explains labels");
                }
                explain(sender, kind, Identifier.parse(args[2]), args.length > 3
                                ? CommandBase.buildString(args, 3)
                                : null,
                        scheduler);
            }
            default -> throw new WrongUsageException(USAGE);
        }
    }

    public static List<String> complete(String[] args, Side side) {
        return switch (args.length) {
            case 1 ->
                    CommandBase.getListOfStringsMatchingLastWord(args, side.isClient()
                                    ? List.of("of", "list")
                                    : List.of("of", "list", "explain"));
            case 2 -> {
                List<String> kinds = new ArrayList<>();
                for (Labelable<?> kind : Labelable.all()) {
                    kinds.add(kind.namespace() + ':' + kind.path());
                }
                yield CommandBase.getListOfStringsMatchingLastWord(args, kinds);
            }
            case 3 -> {
                if (!args[0].equals("list") && !args[0].equals("explain")) {
                    yield List.of();
                }
                Labelable<?> kind = Labelable.byId(Identifier.parse(args[1]));
                yield kind == null
                        ? List.of()
                        : CommandBase.getListOfStringsMatchingLastWord(args, kind.live().labels());
            }
            default -> List.of();
        };
    }

    private static LabelableImpl<?> kind(String id) throws CommandException {
        Labelable<?> kind = Labelable.byId(Identifier.parse(id));
        if (kind == null) {
            throw new CommandException("No label kind '" + id + "' exists");
        }
        return LabelableImpl.unwrap(kind);
    }

    private static <T> List<String> of(LabelableImpl<T> kind, String value) throws CommandException {
        LabelEntry.Elements<T> elements;
        try {
            elements = kind.element(value);
        } catch (JsonParseException e) {
            throw new CommandException(e.getMessage());
        }
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < elements.names().size(); i++) {
            Set<Label<T>> set = kind.labelSet(elements.elements().get(i));
            lines.add(elements.names().get(i) + " has " + set.size() + " " + kind.id() + " label(s)");
            for (Label<T> label : set) {
                lines.add("  " + label);
            }
        }
        return lines;
    }

    private static <T> List<String> list(LabelableImpl<T> kind, Namespaced id) {
        Label<T> label = kind.label(id);
        LabelIndex<T> index = kind.live();
        if (!index.isDefined(label)) {
            return List.of(label + " isn't defined, so it is empty");
        }
        List<String> names = index.namesOf(label);
        List<String> lines = new ArrayList<>();
        lines.add(label + " holds " + names.size() + " element(s)");
        for (String name : names) {
            lines.add("  " + name);
        }
        List<T> trimmed = index.trimmed(label);
        if (!trimmed.isEmpty()) {
            lines.add("The kind's arranger trimmed " + trimmed.size() + " more");
            for (T element : trimmed) {
                lines.add("  " + kind.name(element));
            }
        }
        return lines;
    }

    private static <T> void explain(ICommandSender sender, LabelableImpl<T> kind, Namespaced id, @Nullable String value,
            Executor scheduler) throws CommandException {
        String element = null;
        if (value != null) {
            try {
                LabelEntry.Elements<T> read = kind.element(value);
                if (read.names().size() != 1) {
                    throw new CommandException("'" + value + "' names " + read.names().size()
                                    + " elements, expected one");
                }
                element = read.name();
            } catch (JsonParseException e) {
                throw new CommandException(e.getMessage());
            }
        }
        String target = element;
        CompletableFuture<LabelResolver<T>> captured = kind.capture();
        sender.sendMessage(new TextComponentString("Baking " + kind.id() + " labels to explain #" + id + "..."));
        StrataSystem.pipeline().check(Set.of(kind.vein().basin()), scheduler).whenComplete((_, error) -> {
            kind.release(captured);
            LabelResolver<T> resolver = captured.getNow(null);
            List<String> lines;
            if (error != null) {
                lines = List.of(TextFormatting.RED + "The bake failed: " + Parallelism.unwrap(error));
            } else if (resolver == null) {
                lines = List.of(TextFormatting.RED + "The check didn't bake " + kind.id() + " labels");
            } else {
                lines = new ArrayList<>();
                lines.add("#" + id + (target == null ? "" : " and " + target) + ", lowest layer first:");
                for (String line : resolver.explain(id, target)) {
                    lines.add("  " + line);
                }
            }
            scheduler.execute(() -> send(sender, lines));
        });
    }

    private static void send(ICommandSender sender, List<String> lines) {
        lines.stream().limit(MAX_LINES).forEach(line -> sender.sendMessage(new TextComponentString(line)));
        if (lines.size() > MAX_LINES) {
            sender.sendMessage(new TextComponentString("and " + (lines.size() - MAX_LINES)
                            + " more lines, see the log"));
            for (String line : lines) {
                CleanroomLog.labels().info("{}", line);
            }
        }
    }

}
