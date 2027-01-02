/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.crash;

import com.cleanroommc.cleanroom.boot.crash.Crash.Suspect;
import com.cleanroommc.cleanroom.boot.scala.provider.ScalaProvider;
import com.cleanroommc.cleanroom.boot.transform.internal.TransformHistory;
import com.cleanroommc.cleanroom.boot.transform.internal.TransformHistory.AppliedStep;
import com.cleanroommc.cleanroom.boot.transform.internal.TransformHistory.ClassRecord;
import com.cleanroommc.cleanroom.boot.transform.internal.TransformHistory.ReplayReport;
import com.cleanroommc.cleanroom.boot.transform.internal.TransformHistory.ReplayStep;
import com.cleanroommc.vectra.api.map.objs.Obj2IntMap;
import com.cleanroommc.vectra.api.map.objs.Obj2IntOrderedMap;

import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

enum BuiltinDigester implements CrashDigestService {

    OUT_OF_MEMORY("cleanroom:out_of_memory") {

        @Override
        public @Nullable CrashDigest digest(Crash crash) {
            if (!(crash.root() instanceof OutOfMemoryError error)) {
                return null;
            }
            String message = String.valueOf(error.getMessage());
            if (message.contains("Metaspace")) {
                return CrashDigest.explain("Minecraft ran out of memory for classes",
                        "Remove -XX:MaxMetaspaceSize from the launcher's JVM arguments, or raise it");
            }
            if (message.contains("Direct buffer memory")) {
                return CrashDigest.explain("Minecraft ran out of direct memory",
                        "Remove -XX:MaxDirectMemorySize from the launcher's JVM arguments, or raise it");
            }
            if (message.contains("native thread")) {
                return CrashDigest.explain("The system would not give Minecraft another thread",
                        "Close other programs, or raise the system's limit on threads");
            }
            return CrashDigest.explain("Minecraft ran out of memory",
                    "Give Minecraft more memory in the launcher's settings. It may use "
                            + Runtime.getRuntime().maxMemory() / (1024 * 1024) + " MB now",
                    "If it runs out again with more, a mod may be leaking memory");
        }

    },

    MISSING_RUNTIMES("cleanroom:missing_runtimes") {

        @Override
        public @Nullable CrashDigest digest(Crash crash) {
            for (Throwable cause : crash.causes()) {
                if (cause instanceof ScalaProvider.MissingRuntimes missing) {
                    return new CrashDigest("Mods need files that Cleanroom could not get", List.of(), List.of(),
                            missing.problems());
                }
            }
            return null;
        }

    },

    GL_CONTEXT("cleanroom:gl_context") {

        @Override
        public @Nullable CrashDigest digest(Crash crash) {
            for (Throwable cause : crash.causes()) {
                String message = cause.getMessage();
                if (message != null
                        && (message.startsWith("No GL context for the game's window")
                                || message.startsWith("SDL_CreateWindow"))) {
                    return CrashDigest.explain("The graphics driver could not open a window for Minecraft",
                            "Update the graphics driver",
                            "On a computer with two graphics cards, set Java to use the best one");
                }
            }
            return null;
        }

    },

    CLASS_VERSION("cleanroom:class_version") {

        private static final Pattern NEWER = Pattern.compile("^(\\S+) .*class file version (\\d+)");

        @Override
        public @Nullable CrashDigest digest(Crash crash) {
            Matcher matcher = find(crash, UnsupportedClassVersionError.class::isInstance, NEWER);
            if (matcher == null) {
                return null;
            }
            int needs = Integer.parseInt(matcher.group(2)) - 44;
            int runs = Runtime.version().feature();
            Suspect mod = crash.owner(matcher.group(1));
            String who = mod == null ? "The class " + matcher.group(1).replace('/', '.') : mod.label();
            return CrashDigest.reframe(who + " needs Java " + needs + " or newer, and Minecraft runs on Java " + runs
                            + ". Update Java in the launcher, or use a build of it made for Java " + runs)
                    .blaming(mod);
        }

    },

    WRONG_SIDE("cleanroom:wrong_side") {

        private static final Pattern INVALID_SIDE = Pattern.compile("Attempted to load class \\S+/(\\S+) for invalid "
                        + "side (\\w+)");

        @Override
        public @Nullable CrashDigest digest(Crash crash) {
            Matcher matcher = find(crash, _ -> true, INVALID_SIDE);
            String className = matcher != null ? matcher.group(1) : null;
            if (className == null && !crash.client()) {
                className = crash.causes()
                        .stream()
                        .filter(BuiltinDigester::missing)
                        .map(cause -> cause.getMessage().replace('/', '.'))
                        .filter(name -> name.startsWith("net.minecraft.client."))
                        .findFirst()
                        .orElse(null);
            }
            if (className == null) {
                return null;
            }
            Suspect mod = crash.owner(className);
            if (mod == null) {
                mod = first(crash.suspects());
            }
            String here = crash.client() ? "client" : "server";
            String side = crash.client() ? "server" : "client";
            if (mod == null) {
                return CrashDigest.explain("A mod loaded " + side + "-only code on a " + here,
                        "Remove the " + side + "-only mods from this " + here);
            }
            return CrashDigest.reframe(mod.label() + " loaded the " + side + "-only class " + className + " on a "
                            + here + ". Remove it from this " + here + " if it only belongs on " + side
                            + "s, or update it. Source: " + mod.file())
                    .blaming(mod);
        }

    },

    MISSING_CLASS("cleanroom:missing_class") {

        @Override
        public @Nullable CrashDigest digest(Crash crash) {
            Throwable root = crash.root();
            // "Could not initialize class X" means X failed to initialize earlier, which this doesn't explain
            if (!missing(root) || crash.index() == null || root.getMessage().contains(" ")) {
                return null;
            }
            String className = root.getMessage().strip().replace('.', '/');
            if (crash.index().source(className) != null) {
                return null;
            }
            Suspect mod = first(crash.suspects());
            String shown = className.replace('/', '.');
            if (mod == null) {
                return CrashDigest.explain("A mod needs the class " + shown + ", which no installed mod has",
                        "Install the mod or library it comes from");
            }
            return CrashDigest.explain(mod.label() + " needs the class " + shown + ", which no installed mod has",
                    "Install the mods " + mod.label() + " depends on, in the versions it asks for. Its download page "
                            + "lists them",
                    "If they are installed, " + mod.label() + " may be built for other versions of them")
                    .blaming(mod);
        }

    },

    MIXIN("cleanroom:mixin") {

        private static final Pattern CONFIG = Pattern.compile("([\\w.\\-]+\\.json)");

        @Override
        public @Nullable CrashDigest digest(Crash crash) {
            List<Throwable> causes = crash.causes();
            if (causes.stream().noneMatch(cause -> cause.getClass().getName().startsWith("org.spongepowered.asm."))) {
                return null;
            }
            Suspect mod = causes.stream()
                    .map(Throwable::getMessage)
                    .filter(Objects::nonNull)
                    .flatMap(message -> CONFIG.matcher(message).results())
                    .map(config -> crash.holder(config.group()))
                    .filter(Objects::nonNull)
                    .findFirst()
                    .orElse(null);
            if (mod != null) {
                return CrashDigest.explain("A mixin from " + mod.label() + " could not change Minecraft's code",
                        "Update " + mod.label() + ", or remove it",
                        "It may not support this version of Cleanroom, or another mod may change the same code")
                        .blaming(mod);
            }
            return CrashDigest.explain("A mixin could not change Minecraft's code",
                    "The stack trace names the mixin config, which tells which mod it comes from");
        }

    },

    TRANSFORMER("cleanroom:transformer") {

        private static final Pattern FAILED = Pattern.compile("Transformer '([^']+)' failed on (\\S+):");

        @Override
        public @Nullable CrashDigest digest(Crash crash) {
            Matcher matcher = find(crash, ClassFormatError.class::isInstance, FAILED);
            if (matcher == null) {
                return null;
            }
            String className = matcher.group(2);
            ClassRecord record = TransformHistory.get(className);
            ReplayStep culprit = record != null && record.failureReplay() != null
                    ? record.failureReplay().culprit()
                    : null;
            return step(culprit != null ? culprit.kind().label() : "Transformer", matcher.group(1),
                    culprit != null ? owner(crash, culprit.ownerClass()) : null, " failed on " + className, List.of(),
                    "Run with -Dcleanroom.loader.audit=true to log every class modification");
        }

    },

    LINKAGE("cleanroom:linkage") {

        private static final Pattern VERIFY_LOCATION = Pattern.compile("Location:\\s*([^\\s:]+)\\.([^\\s:(]+)");
        private static final Pattern METHOD_REF = Pattern.compile("'[^']*\\s+([a-zA-Z0-9_$/]+(?:\\.[a-zA-Z0-9_$/]+)+)\\.([^\\s(]+)\\(");
        private static final Pattern FIELD_REF = Pattern.compile("Class\\s+([a-zA-Z0-9_$.]+)\\s+does not have member "
                        + "field\\s+'([^']+)'");

        private static boolean isLinkageFailure(Throwable t) {
            // The missing and inaccessible member errors all extend IncompatibleClassChangeError
            return t instanceof VerifyError
                    || t instanceof ClassFormatError
                    || t instanceof IncompatibleClassChangeError
                    || t instanceof BootstrapMethodError;
        }

        private static void scoreModifiers(Crash crash, String className, @Nullable String member, int baseScore,
                Obj2IntMap<String> scores, List<String> reasons) {
            ClassRecord record = TransformHistory.get(className);
            if (record == null) {
                return;
            }
            for (AppliedStep step : record.steps()) {
                Suspect mod = owner(crash, step.ownerClass());
                if (mod == null) {
                    continue;
                }
                int score = baseScore;
                if (member != null && step.detail() != null && step.detail().contains(member)) {
                    score += 5;
                }
                scores.merge(mod.mod().id(), score, Integer::sum);
                reasons.add(className + " was modified by " + step.format() + " [" + mod.mod().id() + "]");
            }
        }

        @Override
        public @Nullable CrashDigest digest(Crash crash) {
            Throwable target = crash.causes().stream().filter(t -> isLinkageFailure(t)).findFirst().orElse(null);
            if (target == null) {
                return null;
            }
            String message = target.getMessage() == null ? "" : target.getMessage();
            String targetClass = null;
            String targetMember = null;
            for (Pattern pattern : List.of(VERIFY_LOCATION, METHOD_REF, FIELD_REF)) {
                Matcher matcher = pattern.matcher(message);
                if (matcher.find()) {
                    targetClass = matcher.group(1).replace('/', '.');
                    targetMember = matcher.group(2);
                    break;
                }
            }
            if (targetClass == null && target.getStackTrace().length > 0) {
                for (StackTraceElement frame : target.getStackTrace()) {
                    if (!Crash.jdk(frame.getClassName())) {
                        targetClass = frame.getClassName();
                        targetMember = frame.getMethodName();
                        break;
                    }
                }
            }
            if (targetClass == null) {
                return null;
            }
            // Replay on demand for verifier/format errors if no culprit replay was already recorded
            if (target instanceof VerifyError || target instanceof ClassFormatError) {
                ReplayReport report = TransformHistory.replay(targetClass);
                if (report != null && report.culprit() != null) {
                    ReplayStep culprit = report.culprit();
                    List<String> advice = new ArrayList<>();
                    if (culprit.diffSummary() != null) {
                        advice.add("Changed members: " + culprit.diffSummary());
                    }
                    if (!culprit.verifyErrors().isEmpty()) {
                        advice.add("Verifier: " + culprit.verifyErrors().getFirst());
                    }
                    return step(culprit.kind().label(), culprit.id(), owner(crash, culprit.ownerClass()),
                            " broke bytecode verification of " + targetClass, advice);
                }
            }
            // Score changes to the target class and its first non-JDK caller
            Obj2IntOrderedMap<String> scores = Obj2IntMap.linked();
            List<String> reasons = new ArrayList<>();
            scoreModifiers(crash, targetClass, targetMember, 10, scores, reasons);
            for (StackTraceElement frame : target.getStackTrace()) {
                if (!Crash.jdk(frame.getClassName()) && !frame.getClassName().equals(targetClass)) {
                    scoreModifiers(crash, frame.getClassName(), frame.getMethodName(), 4, scores, reasons);
                    break;
                }
            }
            if (scores.isEmpty()) {
                return null;
            }
            List<String> blame = scores.keyStream()
                    .sorted((a, b) -> Integer.compare(scores.get(b), scores.get(a)))
                    .toList();
            Suspect top = crash.suspect(blame.getFirst());
            String topLabel = top != null ? top.label() : blame.getFirst();
            boolean conflict = blame.size() > 1;
            String headline = conflict
                    ? "Possible bytecode conflict on " + targetClass + " involving " + blame.size()
                            + " modifiers (best guess: " + topLabel + ")"
                    : "Bytecode error on " + targetClass + " (best guess: " + topLabel + ")";
            List<String> advice = new ArrayList<>(reasons);
            advice.add("Run with -Dcleanroom.loader.audit=true for full transformation history");
            return new CrashDigest(headline, advice, blame, List.of());
        }

    },

    MOD_CRASH("cleanroom:mod_crash") {

        private static final String WRAPPER = "net.minecraftforge.fml.common.LoaderExceptionModCrash";
        // The wrapper's message ends in the mod's id, in brackets
        private static final Pattern ID = Pattern.compile("\\(([^()]+)\\)$");

        @Override
        public @Nullable CrashDigest digest(Crash crash) {
            Matcher matcher = find(crash, cause -> cause.getClass().getName().equals(WRAPPER), ID);
            if (matcher == null) {
                return null;
            }
            Suspect mod = crash.suspect(matcher.group(1));
            String label = mod == null ? matcher.group(1) : mod.label();
            String stage = crash.stage() == null ? "Forge loaded mods" : StringUtils.uncapitalize(crash.stage());
            return CrashDigest.explain(label + " crashed while " + stage).blaming(matcher.group(1));
        }

    };

    private final String id;

    BuiltinDigester(String id) {
        this.id = id;
    }

    private static boolean missing(Throwable cause) {
        return (cause instanceof NoClassDefFoundError || cause instanceof ClassNotFoundException)
                && cause.getMessage() != null;
    }

    private static @Nullable Suspect first(List<Suspect> suspects) {
        return suspects.isEmpty() ? null : suspects.getFirst();
    }

    private static @Nullable Suspect owner(Crash crash, @Nullable String className) {
        return className == null ? null : crash.owner(className);
    }

    /**
     * The first match of the pattern in the message of a cause.
     */
    private static @Nullable Matcher find(Crash crash, Predicate<Throwable> causes, Pattern pattern) {
        for (Throwable cause : crash.causes()) {
            if (causes.test(cause) && cause.getMessage() != null) {
                Matcher matcher = pattern.matcher(cause.getMessage());
                if (matcher.find()) {
                    return matcher;
                }
            }
        }
        return null;
    }

    /**
     * Names the transform step at fault, and the mod it comes from when that is known.
     *
     * @param advice what comes before updating the mod
     */
    private static CrashDigest step(String kind, String id, @Nullable Suspect mod, String failure, List<String> advice,
            String... last) {
        List<String> all = new ArrayList<>(advice);
        if (mod != null) {
            all.add("Update " + mod.label() + ", or remove it");
        }
        all.addAll(List.of(last));
        return CrashDigest.explain(kind + " '" + id + "'" + (mod == null ? "" : " from " + mod.label()) + failure,
                all.toArray(String[]::new))
                .blaming(mod);
    }

    @Override
    public String id() {
        return id;
    }

}
