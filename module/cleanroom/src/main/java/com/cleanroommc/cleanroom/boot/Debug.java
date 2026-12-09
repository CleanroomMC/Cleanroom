/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot;

import com.cleanroommc.cleanroom.boot.transform.ClassTarget;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.util.TraceClassVisitor;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.classfile.ClassFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * The {@code cleanroom.loader.*} debug options, read when the game loader is built.
 */
final class Debug {

    /**
     * The steps that changed each class this thread is loading, while verbose or step dumps watch it.
     */
    private static final ThreadLocal<Map<String, List<String>>> CHANGED = ThreadLocal.withInitial(HashMap::new);

    /**
     * Milliseconds to wait for another thread to transform a class before logging both stacks. Zero disables the
     * warning.
     */
    final long lockWarn = Long.getLong("cleanroom.loader.lockWarn", 10_000L);

    private final boolean timings = Boolean.getBoolean("cleanroom.loader.timings");
    private final Prefixes dump = Prefixes.of("cleanroom.loader.dump");
    private final boolean dumpSteps = Boolean.getBoolean("cleanroom.loader.dump.steps");
    private final boolean dumpText = Boolean.getBoolean("cleanroom.loader.dump.text");
    private final Prefixes verbose = Prefixes.of("cleanroom.loader.verbose");
    private final Prefixes verify = Prefixes.of("cleanroom.loader.verify");
    private final Prefixes loads = Prefixes.of("cleanroom.loader.loads");
    private final Obj2ObjMap<String, long[]> times = Obj2ObjMap.concurrent();
    private final long origin = System.nanoTime();
    private final Path gameDir;
    private final ClassFile classFile;
    /**
     * Whether any step needs more than running, read for every step of every class.
     */
    private final boolean observing = timings || verbose.any() || verify.any() || dumpSteps && dump.any();

    Debug(Path gameDir, ClassFile classFile) {
        this.gameDir = gameDir;
        this.classFile = classFile;
        if (timings) {
            Runtime.getRuntime().addShutdownHook(new Thread(this::reportTimings, "cleanroom-boot-timings-0"));
        }
    }

    byte[] run(ClassTarget target, String step, byte[] before, Supplier<byte[]> work) {
        if (!observing) {
            return work.get();
        }
        long start = timings ? System.nanoTime() : 0;
        byte[] after = work.get();
        if (timings) {
            long end = System.nanoTime();
            times.compute(step, (_, total) -> total == null
                            ? new long[] { end - start, 1, start, end }
                            : new long[] {
                                    total[0] + end - start, total[1] + 1, Math.min(total[2], start), Math.max(total[3],
                                            end)
                            });
        }
        if (watches(target)) {
            stepped(target, step, before, after);
        }
        return after;
    }

    void nested(String className, Supplier<String> chain) {
        if (loads.test(className)) {
            CleanroomLog.boot().info("{} loads {}", chain.get(), className.replace('/', '.'));
        }
    }

    void defined(ClassTarget target, byte[] bytes) {
        String name = target.name();
        List<String> changed = watches(target) ? CHANGED.get().remove(name) : null;
        if (verbose.test(name)) {
            CleanroomLog.boot()
                    .info("Defined {} from {}, changed by {}", name.replace('/', '.'),
                            target.source() == null ? "?" : target.source().source(),
                            changed == null ? "nothing" : changed);
        }
        if (dump.test(name)) {
            write(name, bytes);
        }
    }

    void reportTimings() {
        if (!timings) {
            return;
        }
        StringBuilder out = new StringBuilder("Transformer timings:");
        times.asMap()
                .entrySet()
                .stream()
                .sorted((a, b) -> Long.compare(b.getValue()[0], a.getValue()[0]))
                .forEach(entry -> out.append(String.format("%n\t%,10.1f ms  %,7d classes  %8.1f s to %8.1f s  %s",
                        entry.getValue()[0] / 1e6, entry.getValue()[1], (entry.getValue()[2] - origin) / 1e9,
                        (entry.getValue()[3] - origin) / 1e9, entry.getKey())));
        CleanroomLog.boot().info(out.toString());
    }

    boolean isStepping(ClassTarget target) {
        return timings || (observing && watches(target));
    }

    private boolean watches(ClassTarget target) {
        return !target.mixinRead()
                && (verbose.test(target.name()) || verify.test(target.name()) || dumpSteps && dump.test(target.name()));
    }

    private void stepped(ClassTarget target, String step, byte[] before, byte[] after) {
        String name = target.name();
        if (Arrays.equals(before, after)) {
            return;
        }
        List<String> changed = CHANGED.get().computeIfAbsent(name, _ -> new ArrayList<>());
        changed.add(step);
        if (dumpSteps && dump.test(name)) {
            write(name + "." + String.format("%02d", changed.size()) + "-" + step.replaceAll("[^A-Za-z0-9._-]", "_"),
                    after);
        }
        if (verify.test(name)) {
            try {
                List<VerifyError> errors = classFile.verify(after);
                if (!errors.isEmpty()) {
                    CleanroomLog.boot().error("Transformer '{}' broke {}: {}", step, name.replace('/', '.'), errors);
                }
            } catch (RuntimeException e) {
                CleanroomLog.boot().warn("Could not verify {} after transformer '{}'", name.replace('/', '.'), step, e);
            }
        }
    }

    private void write(String file, byte[] bytes) {
        Path path = gameDir.resolve(".cleanroom/dump").resolve(file + ".class");
        try {
            Files.createDirectories(path.getParent());
            Files.write(path, bytes);
            if (dumpText) {
                // The ClassFile API's printer is JDK-internal since the API went final
                StringWriter text = new StringWriter();
                new ClassReader(bytes).accept(new TraceClassVisitor(new PrintWriter(text)), 0);
                Files.writeString(path.resolveSibling(path.getFileName().toString().replace(".class", ".txt")),
                        text.toString());
            }
        } catch (IOException | RuntimeException e) {
            CleanroomLog.boot().warn("Could not dump {}", path, e);
        }
    }

    /**
     * Binary name prefixes from a comma list, or every class for {@code true}.
     */
    private record Prefixes(boolean all, List<String> internal) implements Predicate<String> {

        static Prefixes of(String property) {
            String value = System.getProperty(property, "").trim();
            if (value.equals("true")) {
                return new Prefixes(true, List.of());
            }
            return new Prefixes(false,
                    Arrays.stream(value.split(","))
                            .map(String::trim)
                            .filter(prefix -> !prefix.isEmpty())
                            .map(prefix -> prefix.replace('.', '/'))
                            .toList());
        }

        @Override
        public boolean test(String internalName) {
            if (all) {
                return true;
            }
            for (String prefix : internal) {
                if (internalName.startsWith(prefix)) {
                    return true;
                }
            }
            return false;
        }

        boolean any() {
            return all || !internal.isEmpty();
        }

    }

}
