package zone.rong.mixinbooter.fb;

import com.cleanroommc.cleanmix.ConditionalMixin;
import com.cleanroommc.cleanroom.boot.bedrock.ClassInfo;
import com.cleanroommc.cleanroom.boot.bedrock.SourceIndex;
import com.cleanroommc.cleanroom.boot.bedrock.CodeIndex;
import com.cleanroommc.cleanroom.boot.bedrock.Facets;
import com.cleanroommc.cleanroom.boot.bedrock.SourceScan;
import com.cleanroommc.cleanroom.mod.Mods;
import com.cleanroommc.cleanroom.util.ExposeToUserdev;
import net.minecraft.launchwrapper.Launch;
import net.minecraftforge.fml.relauncher.FMLInjectionData;
import org.spongepowered.asm.logging.ILogger;
import org.spongepowered.asm.mixin.transformer.Config;
import org.spongepowered.asm.service.MixinService;
import zone.rong.mixinbooter.Tags;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

// Unlike FB, which was always active, nothing here takes effect unless a mod depends on it
@ExposeToUserdev
public final class FBMod {

    public static final String ID = "fermiumbooter";
    public static final String API_VERSION = "1.7.1";

    private static final String CONFIG_CLASS = "Lfermiumbooter/annotations/MixinConfig";
    private static final String CONFIG_DESC = CONFIG_CLASS + ";";
    private static final String TOGGLE_DESC = CONFIG_CLASS + "$MixinToggle;";
    private static final String COMPAT_DESC = CONFIG_CLASS + "$CompatHandling;";
    private static final String COMPAT_CONTAINER_DESC = CONFIG_CLASS + "$CompatHandlingContainer;";
    private static final String CONFIG_TOGGLE_DESC = CONFIG_CLASS + "$ConfigToggle;";
    private static final String CONFIG_TOGGLE_CONTAINER_DESC = CONFIG_CLASS + "$ConfigToggleContainer;";
    private static final String CONFIG_NAME_DESC = "Lnet/minecraftforge/common/config/Config$Name;";

    private static final Map<String, List<Supplier<Boolean>>> earlyQueue = new LinkedHashMap<>();
    private static final Map<String, List<Supplier<Boolean>>> lateQueue = new LinkedHashMap<>();
    private static final List<Toggle> toggles = new ArrayList<>();
    private static final List<String> classloadEarly = new ArrayList<>();
    private static final List<String> removals = new ArrayList<>();
    // Mods may toggle a configuration and enqueue it too, either one adds it
    private static final Set<String> toggled = new HashSet<>();
    private static final Map<String, Boolean> mixins = new ConcurrentHashMap<>();

    private static boolean decided, earlyApplied, lateApplied;

    private FBMod() { }

    /**
     * Whether Bedrock declared FermiumBooter, because a source depends on it or uses its API.
     */
    public static boolean isEnabled() {
        return Mods.isLoaded(ID);
    }

    public static void enqueue(boolean late, String configuration, Supplier<Boolean> supplier) {
        if (configuration == null || configuration.trim().isEmpty() || supplier == null) {
            logger().error("Ignoring mixin configuration [{}] as it or its supplier is missing.", configuration);
            return;
        }
        if (!isEnabled()) {
            logger().warn("Ignoring mixin configuration [{}] as no mod depends on {}.", configuration, ID);
            return;
        }
        if (late ? lateApplied : earlyApplied) {
            apply(configuration, Collections.singletonList(supplier));
        } else {
            (late ? lateQueue : earlyQueue).computeIfAbsent(configuration, k -> new ArrayList<>()).add(supplier);
        }
    }

    public static void remove(String configuration) {
        if (configuration == null || configuration.trim().isEmpty()) {
            return;
        }
        if (!decided) {
            removals.add(configuration);
        } else if (isEnabled()) {
            logger().info("Blacklisting {} as it was requested to be removed.", configuration);
            Config.blacklist(configuration);
        }
    }

    // FB added every mod jar to the classloader so early mixins could target mod classes.
    // CleanMix only resolves targets once they are transformed, so that is not needed here.
    public static void applyEarly() {
        decided = true;
        if (!isEnabled()) {
            return;
        }
        FMLInjectionData.containers.add(FBModContainer.class.getName());
        List<String> dependents = scan();
        logger().info("Enabling {} support, depended on by {}.", ID, dependents);
        MixinSquared.install();
        for (String configuration : removals) {
            logger().info("Blacklisting {} as it was requested to be removed.", configuration);
            Config.blacklist(configuration);
        }
        for (String className : classloadEarly) {
            try {
                Class.forName(className, true, Launch.classLoader);
            } catch (Throwable t) {
                logger().error("Failed to load {} early.", className, t);
            }
        }
        for (Toggle toggle : toggles) {
            if (toggle.conditional().register()) {
                toggled.addAll(toggle.configurations());
            }
        }
        drain(earlyQueue);
        earlyApplied = true;
    }

    public static void applyLate() {
        if (isEnabled()) {
            drain(lateQueue);
            lateApplied = true;
        }
    }

    private static void drain(Map<String, List<Supplier<Boolean>>> queue) {
        for (Map.Entry<String, List<Supplier<Boolean>>> entry : queue.entrySet()) {
            apply(entry.getKey(), entry.getValue());
        }
        queue.clear();
    }

    private static void apply(String configuration, List<Supplier<Boolean>> suppliers) {
        if (toggled.contains(configuration)) {
            return;
        }
        boolean enabled = false;
        for (Supplier<Boolean> supplier : suppliers) {
            try {
                enabled |= Boolean.TRUE.equals(supplier.get());
            } catch (Throwable t) {
                logger().error("Failed to evaluate whether [{}] should be added.", configuration, t);
            }
        }
        ConditionalMixin.of(enabled, configuration).register();
    }

    /**
     * Whether a mixin's {@code @ConfigToggle} options and {@code @CompatHandling} rules let it apply.
     */
    public static boolean shouldApply(String mixinClassName) {
        return mixins.computeIfAbsent(mixinClassName, FBMod::evaluate);
    }

    private static boolean evaluate(String mixinClassName) {
        ClassInfo info = SourceIndex.current().info(mixinClassName.replace('.', '/'));
        if (info == null) {
            logger().error("Failed to read the toggles of mixin {}, applying it.", mixinClassName);
            return true;
        }
        List<Option> options = new ArrayList<>();
        List<ClassInfo.Annotation> compat = new ArrayList<>();
        for (ClassInfo.Annotation annotation : info.annotations()) {
            switch (annotation.descriptor()) {
                case CONFIG_TOGGLE_DESC -> option(mixinClassName, annotation, options);
                case CONFIG_TOGGLE_CONTAINER_DESC -> annotation.nested().forEach(toggle -> option(mixinClassName, toggle, options));
                case COMPAT_DESC -> compat.add(annotation);
                case COMPAT_CONTAINER_DESC -> compat.addAll(annotation.nested());
                default -> { }
            }
        }
        return new Toggle(List.of(mixinClassName), options, compat).conditional().test();
    }

    private static void option(String mixinClassName, ClassInfo.Annotation toggle, List<Option> options) {
        String file = string(toggle, "file");
        String name = string(toggle, "name");
        if (file == null || name == null) {
            logger().error("Ignoring a toggle of mixin {} as it has no file or name.", mixinClassName);
            return;
        }
        options.add(new Option(file, string(toggle, "category"), name, null, toggle.get("defaultEnabled", true),
                condition(toggle), Objects.requireNonNullElse(string(toggle, "toCompare"), "")));
    }

    private static String condition(ClassInfo.Annotation toggle) {
        return Objects.requireNonNullElse(toggle.constant("condition"), "TRUE");
    }

    private static List<String> scan() {
        SourceIndex index = SourceIndex.current();
        List<String> dependents = new ArrayList<>();
        for (SourceScan scan : index.sources()) {
            if (Boolean.TRUE.equals(scan.facet(Facets.FERMIUMBOOTER_DEPENDENT)) && !index.mods().skipped(scan.source())) {
                dependents.add(scan.source().path().getFileName().toString());
                scan(scan);
            }
        }
        return dependents;
    }

    // FB reads every class of every jar for @MixinConfig
    // Cleanroom's code index already holds every class, so the annotated ones are played from it
    private static void scan(SourceScan scan) {
        CodeIndex code = scan.code();
        for (String className : code.annotated(CONFIG_DESC)) {
            record(code.info(className), toggles, classloadEarly);
        }
    }

    private static void record(ClassInfo info, List<Toggle> sourceToggles, List<String> sourceClassloadEarly) {
        ClassInfo.Annotation config = info.annotation(CONFIG_DESC);
        if (config == null) {
            return;
        }
        if (config.get("classloadEarly", false)) {
            sourceClassloadEarly.add(info.name());
        }
        String file = string(config, "name");
        if (file == null) {
            return;
        }
        // FB visits the last field first
        for (ClassInfo.Member field : info.fields().reversed()) {
            ClassInfo.Annotation toggle = field.annotation(TOGGLE_DESC);
            if (toggle == null) {
                continue;
            }
            // lateMixin is added with the rest, as CleanMix resolves mixin targets when they load
            List<String> configurations = new ArrayList<>();
            for (String key : new String[] { "mixinJson", "earlyMixin", "lateMixin" }) {
                String configuration = string(toggle, key);
                if (configuration != null) {
                    configurations.add(configuration);
                }
            }
            if (configurations.isEmpty()) {
                continue;
            }
            ClassInfo.Annotation renamed = field.annotation(CONFIG_NAME_DESC);
            String option = renamed == null ? null : string(renamed, "value");
            String condition = condition(toggle);
            // Boolean conditions skip values of other types sharing the name
            boolean bool = condition.equals("TRUE") || condition.equals("FALSE");
            Option on = new Option(file, null, option == null ? field.name() : option, bool ? "B" : null,
                    toggle.get("defaultValue", false), condition,
                    Objects.requireNonNullElse(string(toggle, "toCompare"), ""));
            List<ClassInfo.Annotation> compat = new ArrayList<>();
            for (ClassInfo.Annotation annotation : field.annotations()) {
                switch (annotation.descriptor()) {
                    case COMPAT_DESC -> compat.add(annotation);
                    case COMPAT_CONTAINER_DESC -> compat.addAll(annotation.nested());
                    default -> { }
                }
            }
            sourceToggles.add(new Toggle(configurations, List.of(on), compat));
        }
    }

    private static String string(ClassInfo.Annotation annotation, String key) {
        String value = annotation.string(key);
        return value == null || value.isEmpty() ? null : value;
    }

    private static ILogger logger() {
        return MixinService.getService().getLogger(Tags.MOD_NAME + "|FBAPI");
    }

    /**
     * Toggles the mixin configurations it adds, or the mixin class it applies, when every option is on.
     */
    private record Toggle(List<String> configurations, List<Option> options, List<ClassInfo.Annotation> compat) {

        private ConditionalMixin conditional() {
            String[] names = this.configurations.toArray(new String[0]);
            boolean enabled = true;
            for (Option option : this.options) {
                if (!option.isOn(Arrays.toString(names))) {
                    enabled = false;
                    break;
                }
            }
            ConditionalMixin conditional = ConditionalMixin.of(enabled, names);
            for (ClassInfo.Annotation mod : this.compat) {
                String modId = string(mod, "modid");
                if (modId == null) {
                    continue;
                }
                boolean desired = mod.get("desired", true);
                boolean disables = mod.get("disableMixin", true);
                if (desired) {
                    conditional = disables ? conditional.requires(modId) : conditional.recommends(modId);
                } else {
                    conditional = disables ? conditional.conflicts(modId) : conditional.discourages(modId);
                }
                String name = string(mod, "modName");
                String range = string(mod, "targetVersionRange");
                String reason = string(mod, "reason");
                if (name != null) {
                    conditional.named(name);
                }
                if (range != null) {
                    try {
                        conditional.version(range);
                    } catch (IllegalArgumentException ignored) {
                        // FB ignores invalid ranges instead of counting them as a mismatch
                    }
                }
                if (reason != null) {
                    conditional.because(reason);
                }
            }
            return conditional;
        }

    }

    private record Option(String file, String category, String name, String type, boolean defaultValue,
                          String condition, String toCompare) {

        private boolean isOn(String subject) {
            ConfigFile.Entry entry = ConfigFile.of(this.file).find(this.category, this.name, this.type);
            if (entry == null) {
                return this.defaultValue;
            }
            Boolean met = entry.meets(this.condition, this.toCompare);
            if (met == null) {
                logger().error("Skipping {} as {} does not fit the value of {} in {}.cfg.", subject, this.condition,
                        this.name, this.file);
                return false;
            }
            return met;
        }

    }

}
