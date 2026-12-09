/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.transform.internal;

import com.cleanroommc.cleanroom.boot.transform.ClassView;
import com.cleanroommc.cleanroom.boot.transform.MemberView;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.KeyDiff;
import com.cleanroommc.cleanroom.util.Keyed;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * Records which steps changed each class, for {@code ClassTransformer}, Mixin, {@code ByteTransformer} and legacy
 * {@code IClassTransformer} steps. Any thread can record. Classes that no step changed have no record.
 * <p>
 * {@code -Dcleanroom.loader.audit=true} also writes each change to {@code logs/cleanroom-transforms.log}.
 */
public final class TransformHistory {

    private static final boolean AUDIT_LOG = Boolean.getBoolean("cleanroom.loader.audit");
    private static final Map<String, ClassRecord> RECORDS = new ConcurrentHashMap<>();
    /**
     * Each list of steps by itself, since most classes go through the same steps as many others
     */
    private static final Obj2ObjMap<List<AppliedStep>, List<AppliedStep>> STEPS = Obj2ObjMap.concurrent();

    private static final Object AUDIT_LOCK = new Object();

    private static volatile @Nullable Path auditFile;
    private static volatile @Nullable Function<String, @Nullable ReplayReport> replayer;

    private TransformHistory() { }

    public static boolean auditEnabled() {
        return AUDIT_LOG;
    }

    public static void configure(Path gameDir, Function<String, @Nullable ReplayReport> replayFn) {
        replayer = replayFn;
        if (AUDIT_LOG) {
            auditFile = gameDir.resolve("logs").resolve("cleanroom-transforms.log");
        }
    }

    /**
     * Replaces what was recorded for the class, except its failure. Classes with equal steps share one immutable list.
     *
     * @param steps copied, and nothing is recorded when empty
     */
    public static void record(String internalName, @Nullable String sourceLabel, List<AppliedStep> steps) {
        if (steps.isEmpty()) {
            return;
        }
        String key = internalName.replace('.', '/');
        List<AppliedStep> copy = List.copyOf(steps);
        List<AppliedStep> first = STEPS.putIfAbsent(copy, copy);
        List<AppliedStep> shared = first == null ? copy : first;
        RECORDS.compute(key, (_, existing) -> new ClassRecord(key, sourceLabel, shared,
                        existing == null ? null : existing.failureReplay()));
        if (AUDIT_LOG) {
            writeAudit(key, shared);
        }
    }

    public static void recordFailure(String internalName, ReplayReport report) {
        String key = internalName.replace('.', '/');
        RECORDS.compute(key, (_, existing) -> new ClassRecord(key, existing == null ? null : existing.sourceLabel(),
                        existing == null ? List.of() : existing.steps(), report));
        if (AUDIT_LOG) {
            writeAuditLine("[FAIL] " + report.summary());
        }
    }

    public static @Nullable ClassRecord get(String className) {
        return RECORDS.get(className.replace('.', '/'));
    }

    public static @Nullable ReplayReport replay(String className) {
        String key = className.replace('.', '/');
        ClassRecord existing = RECORDS.get(key);
        if (existing != null && existing.failureReplay() != null) {
            return existing.failureReplay();
        }
        Function<String, @Nullable ReplayReport> fn = replayer;
        if (fn == null) {
            return null;
        }
        ReplayReport report = fn.apply(key);
        if (report != null && report.culprit() != null) {
            recordFailure(key, report);
        }
        return report;
    }

    public static void clear() {
        RECORDS.clear();
        STEPS.clear();
    }

    public static void auditEvent(String className, String stepId, String message) {
        if (!AUDIT_LOG) {
            return;
        }
        writeAuditLine("[" + className.replace('/', '.') + "] " + stepId + ": " + message);
    }

    /**
     * Computes a compact per-member diff summary between two versions of a class using {@link ClassView}.
     * Falls back cleanly if either array is malformed.
     */
    public static @Nullable String diffSummary(byte[] before, byte[] after) {
        if (before == after || Arrays.equals(before, after)) {
            return null;
        }
        try {
            ClassView b = ClassView.of(before);
            ClassView a = ClassView.of(after);
            List<String> changes = new ArrayList<>();
            if (b.flags() != a.flags()) {
                changes.add("flags 0x" + Integer.toHexString(b.flags()) + "->0x" + Integer.toHexString(a.flags()));
            }
            if (!Objects.equals(b.superName(), a.superName())) {
                changes.add("super " + b.superName() + "->" + a.superName());
            }
            describe(changes, "iface", KeyDiff.of(keyed(b.interfaces(), name -> name), keyed(a.interfaces(),
                                    name -> name)));
            Function<MemberView.FieldView, String> field = f -> f.name() + ':' + f.descriptor();
            describe(changes, "field", KeyDiff.of(keyed(b.fields(), field), keyed(a.fields(), field), (was,
                                    now) -> was.flags() == now.flags()));
            Function<MemberView.MethodView, String> method = m -> m.name() + m.descriptor();
            describe(changes, "method", KeyDiff.of(keyed(b.methods(), method), keyed(a.methods(), method), (was,
                                    now) -> was.flags() == now.flags() && sameMethodBody(was, now)));
            return changes.isEmpty() ? "bytes changed" : String.join(", ", changes);
        } catch (RuntimeException e) {
            return "bytes changed (unparseable: " + e.getClass().getSimpleName() + ")";
        }
    }

    private static <T> Map<String, T> keyed(List<T> members, Function<T, String> key) {
        Map<String, T> out = new LinkedHashMap<>();
        members.forEach(member -> out.put(key.apply(member), member));
        return out;
    }

    private static void describe(List<String> changes, String kind, KeyDiff<String> diff) {
        diff.added().forEach(key -> changes.add("+" + kind + ' ' + key));
        diff.changed().forEach(key -> changes.add("~" + kind + ' ' + key));
        diff.removed().forEach(key -> changes.add("-" + kind + ' ' + key));
    }

    private static boolean sameMethodBody(MemberView.MethodView a, MemberView.MethodView b) {
        if (a.hasCode() != b.hasCode()) {
            return false;
        }
        if (!a.hasCode()) {
            return true;
        }
        return a.code().instructions().equals(b.code().instructions());
    }

    private static void writeAudit(String internalName, List<AppliedStep> steps) {
        StringBuilder sb = new StringBuilder();
        String binary = internalName.replace('/', '.');
        for (AppliedStep step : steps) {
            sb.append('[').append(binary).append("] <- ").append(step.format()).append('\n');
        }
        writeAuditLine(sb.toString());
    }

    private static void writeAuditLine(String line) {
        Path file = auditFile;
        if (file == null) {
            CleanroomLog.boot().debug("{}", line.stripTrailing());
            return;
        }
        String text = line.endsWith("\n") ? line : line + '\n';
        synchronized (AUDIT_LOCK) {
            try {
                Path parent = file.getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                Files.writeString(file, text, StandardCharsets.UTF_8, StandardOpenOption.CREATE,
                        StandardOpenOption.APPEND);
            } catch (IOException e) {
                CleanroomLog.boot().warn("Could not write transform audit log {}", file, e);
            }
        }
    }

    public enum StepKind {

        CLASS_TRANSFORMER("ClassTransformer"),
        MIXIN("Mixin"),
        BYTE_TRANSFORMER("ByteTransformer"),
        LEGACY_TRANSFORMER("Legacy IClassTransformer");

        private final String label;

        StepKind(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }

    }

    public record AppliedStep(String id, StepKind kind, @Nullable String ownerClass, @Nullable String detail)
            implements Keyed {

        public String format() {
            StringBuilder sb = new StringBuilder();
            sb.append(id).append(" (").append(kind.label());
            if (ownerClass != null && !ownerClass.isEmpty()) {
                sb.append(", ").append(ownerClass);
            }
            sb.append(')');
            if (detail != null && !detail.isEmpty()) {
                sb.append(": ").append(detail);
            }
            return sb.toString();
        }

    }

    public record ReplayStep(String id,
            StepKind kind,
            @Nullable String ownerClass,
            boolean mutated,
            @Nullable String diffSummary,
            List<String> verifyErrors,
            @Nullable Throwable thrown) implements Keyed {

        public boolean failed() {
            return thrown != null || !verifyErrors.isEmpty();
        }

        public String format() {
            StringBuilder sb = new StringBuilder();
            sb.append(id).append(" (").append(kind.label());
            if (ownerClass != null && !ownerClass.isEmpty()) {
                sb.append(", ").append(ownerClass);
            }
            sb.append(')');
            if (diffSummary != null && !diffSummary.isEmpty()) {
                sb.append(" [").append(diffSummary).append(']');
            } else if (mutated) {
                sb.append(" [mutated]");
            } else {
                sb.append(" [unchanged]");
            }
            if (thrown != null) {
                sb.append(" THREW ").append(thrown.getClass().getSimpleName());
                if (thrown.getMessage() != null) {
                    sb.append(": ").append(thrown.getMessage());
                }
            }
            if (!verifyErrors.isEmpty()) {
                sb.append(" VERIFY_ERROR: ").append(String.join("; ", verifyErrors));
            }
            return sb.toString();
        }

    }

    public record ReplayReport(String className, List<ReplayStep> steps, @Nullable ReplayStep culprit) {

        public String summary() {
            if (culprit == null) {
                return "Replay of " + className.replace('/', '.') + " found no single failing step";
            }
            return "Replay of " + className.replace('/', '.') + " blames " + culprit.format();
        }

    }

    public record ClassRecord(String internalName,
            @Nullable String sourceLabel,
            List<AppliedStep> steps,
            @Nullable ReplayReport failureReplay) { }

}
