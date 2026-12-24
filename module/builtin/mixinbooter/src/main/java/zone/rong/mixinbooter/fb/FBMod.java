package zone.rong.mixinbooter.fb;

import com.cleanroommc.cleanmix.ConditionalMixin;
import com.cleanroommc.discovery.CleanroomModDiscoverer;
import com.cleanroommc.discovery.DiscoveredMod;
import net.minecraft.launchwrapper.Launch;
import net.minecraftforge.fml.common.discovery.asm.ASMModParser;
import net.minecraftforge.fml.common.discovery.asm.ModAnnotation;
import net.minecraftforge.fml.relauncher.FMLInjectionData;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.logging.ILogger;
import org.spongepowered.asm.mixin.transformer.Config;
import org.spongepowered.asm.service.MixinService;
import zone.rong.mixinbooter.Tags;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.MalformedURLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.jar.JarFile;
import java.util.stream.Collectors;

// Unlike FB, which was always active, nothing here takes effect unless a mod depends on it
public final class FBMod {

    public static final String ID = "fermiumbooter";
    public static final String API_VERSION = "1.7.0";

    private static final String CONFIG_CLASS = "Lfermiumbooter/annotations/MixinConfig";
    private static final String CONFIG_DESC = CONFIG_CLASS + ";";
    private static final String TOGGLE_DESC = CONFIG_CLASS + "$MixinToggle;";
    private static final String COMPAT_DESC = CONFIG_CLASS + "$CompatHandling;";
    private static final String COMPAT_CONTAINER_DESC = CONFIG_CLASS + "$CompatHandlingContainer;";
    private static final String CONFIG_TOGGLE_DESC = CONFIG_CLASS + "$ConfigToggle;";
    private static final String CONFIG_TOGGLE_CONTAINER_DESC = CONFIG_CLASS + "$ConfigToggleContainer;";
    private static final String CONFIG_NAME_DESC = "Lnet/minecraftforge/common/config/Config$Name;";

    private static final Set<File> dependents = new LinkedHashSet<>();
    private static final List<File> toggleJars = new ArrayList<>();
    private static final Map<String, List<Supplier<Boolean>>> earlyQueue = new LinkedHashMap<>();
    private static final Map<String, List<Supplier<Boolean>>> lateQueue = new LinkedHashMap<>();
    private static final List<Toggle> toggles = new ArrayList<>();
    private static final List<String> classloadEarly = new ArrayList<>();
    private static final List<String> removals = new ArrayList<>();
    // Mods may toggle a configuration and enqueue it too, either one adds it
    private static final Set<String> toggled = new HashSet<>();
    private static final Map<String, Boolean> mixins = new ConcurrentHashMap<>();

    private static boolean apiUsed, decided, earlyApplied, lateApplied;

    private FBMod() { }

    public static boolean isEnabled() {
        return !dependents.isEmpty() || apiUsed;
    }

    public static void enqueue(boolean late, String configuration, Supplier<Boolean> supplier) {
        if (configuration == null || configuration.trim().isEmpty() || supplier == null) {
            logger().error("Ignoring mixin configuration [{}] as it or its supplier is missing.", configuration);
            return;
        }
        markApiUsed();
        if (decided && !isEnabled()) {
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
        markApiUsed();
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
        scan();
        decided = true;
        if (!isEnabled()) {
            return;
        }
        FMLInjectionData.containers.add(FBModContainer.class.getName());
        logger().info("Enabling {} support, depended on by {}{}.", ID, dependents.stream()
                .map(File::getName)
                .collect(Collectors.toList()), apiUsed ? " and coremods calling its API" : "");
        MixinSquared.install();
        for (String configuration : removals) {
            logger().info("Blacklisting {} as it was requested to be removed.", configuration);
            Config.blacklist(configuration);
        }
        for (File jar : toggleJars) {
            try {
                Launch.classLoader.addURL(jar.toURI().toURL());
            } catch (MalformedURLException e) {
                logger().error("Failed to add {} to the classloader early.", jar.getName(), e);
            }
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

    public static boolean shouldApply(String mixinClassName) {
        return mixins.computeIfAbsent(mixinClassName, FBMod::evaluate);
    }

    private static boolean evaluate(String mixinClassName) {
        ClassNode node;
        try {
            node = MixinService.getService().getBytecodeProvider().getClassNode(mixinClassName, false);
        } catch (ClassNotFoundException | IOException e) {
            logger().error("Failed to read the toggles of mixin {}, applying it.", mixinClassName, e);
            return true;
        }
        List<Option> options = new ArrayList<>();
        List<Map<String, Object>> compat = new ArrayList<>();
        for (List<AnnotationNode> annotations : Arrays.asList(node.visibleAnnotations, node.invisibleAnnotations)) {
            for (AnnotationNode annotation : annotations == null ? List.<AnnotationNode>of() : annotations) {
                switch (annotation.desc) {
                    case CONFIG_TOGGLE_DESC -> option(mixinClassName, values(annotation), options);
                    case CONFIG_TOGGLE_CONTAINER_DESC -> nested(annotation)
                            .forEach(toggle -> option(mixinClassName, toggle, options));
                    case COMPAT_DESC -> compat.add(values(annotation));
                    case COMPAT_CONTAINER_DESC -> compat.addAll(nested(annotation));
                    default -> { }
                }
            }
        }
        return new Toggle(List.of(mixinClassName), options, compat).conditional().test();
    }

    private static void option(String mixinClassName, Map<String, Object> toggle, List<Option> options) {
        String file = string(toggle, "file");
        String name = string(toggle, "name");
        if (file == null || name == null) {
            logger().error("Ignoring a toggle of mixin {} as it has no file or name.", mixinClassName);
            return;
        }
        options.add(new Option(file, string(toggle, "category"), name, null,
                !Boolean.FALSE.equals(toggle.get("defaultEnabled")), condition(toggle.get("condition")),
                Objects.requireNonNullElse(string(toggle, "toCompare"), "")));
    }

    private static Map<String, Object> values(AnnotationNode annotation) {
        Map<String, Object> values = new HashMap<>();
        if (annotation.values != null) {
            for (int i = 0; i < annotation.values.size(); i += 2) {
                Object value = annotation.values.get(i + 1);
                values.put((String) annotation.values.get(i), value instanceof String[] holder ? holder[1] : value);
            }
        }
        return values;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> nested(AnnotationNode container) {
        Object value = values(container).get("value");
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        return ((List<AnnotationNode>) list).stream().map(FBMod::values).collect(Collectors.toList());
    }

    private static String condition(Object value) {
        if (value instanceof ModAnnotation.EnumHolder holder) {
            value = holder.getValue();
        }
        return value instanceof String condition ? condition : "TRUE";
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

    // Calls made before applyEarly decides come from coremods which do not always declare the dependency
    private static void markApiUsed() {
        if (!decided) {
            apiUsed = true;
        }
    }

    private static void scan() {
        Set<File> jars = new LinkedHashSet<>();
        CleanroomModDiscoverer discoverer = CleanroomModDiscoverer.instance();
        for (String modId : discoverer.presentMods()) {
            jars.addAll(discoverer.modSources(modId));
        }
        for (File jar : jars) {
            if (jar.isFile()) {
                scan(jar);
            }
        }
    }

    // FB reads every class of every jar for @MixinConfig
    // Cleanroom's mod discovery already walks every class, so only the ones it found annotated are read here
    private static void scan(File source) {
        DiscoveredMod mod = CleanroomModDiscoverer.instance().discoveredMod(source);
        if (mod == null) {
            return;
        }
        List<Toggle> sourceToggles = new ArrayList<>();
        List<String> sourceClassloadEarly = new ArrayList<>();
        boolean dependent = mod.dependencies().contains(ID);
        if (!mod.fermiumConfigClasses().isEmpty()) {
            try (JarFile jar = new JarFile(source)) {
                for (String name : mod.fermiumConfigClasses()) {
                    try (InputStream in = jar.getInputStream(jar.getEntry(name))) {
                        record(new ASMModParser(in), sourceToggles, sourceClassloadEarly);
                    } catch (Exception ignored) { }
                }
            } catch (IOException e) {
                logger().error("Failed to scan {} for {} toggles.", source.getName(), ID, e);
            }
        }
        if (dependent || !sourceToggles.isEmpty() || !sourceClassloadEarly.isEmpty()) {
            dependents.add(source);
            if (!sourceToggles.isEmpty() || !sourceClassloadEarly.isEmpty()) {
                toggleJars.add(source);
            }
            toggles.addAll(sourceToggles);
            classloadEarly.addAll(sourceClassloadEarly);
        }
    }

    // Nested @CompatHandling in a container are also listed on their own without a field, so they are skipped
    @SuppressWarnings("unchecked")
    private static void record(ASMModParser parser, List<Toggle> sourceToggles, List<String> sourceClassloadEarly) {
        String config = null;
        Map<String, Map<String, Object>> fieldToggles = new LinkedHashMap<>();
        Map<String, String> fieldNames = new HashMap<>();
        Map<String, List<Map<String, Object>>> fieldCompat = new HashMap<>();
        for (ModAnnotation annotation : parser.getAnnotations()) {
            Map<String, Object> values = annotation.getValues();
            String member = annotation.getMember();
            switch (annotation.getASMType().getDescriptor()) {
                case CONFIG_DESC -> {
                    config = string(values, "name");
                    if (Boolean.TRUE.equals(values.get("classloadEarly"))) {
                        sourceClassloadEarly.add(parser.getASMType().getClassName());
                    }
                }
                case TOGGLE_DESC -> fieldToggles.put(member, values);
                case CONFIG_NAME_DESC -> fieldNames.put(member, string(values, "value"));
                case COMPAT_DESC -> {
                    if (member != null) {
                        fieldCompat.computeIfAbsent(member, k -> new ArrayList<>()).add(values);
                    }
                }
                case COMPAT_CONTAINER_DESC -> fieldCompat.computeIfAbsent(member, k -> new ArrayList<>())
                        .addAll((List<Map<String, Object>>) values.get("value"));
                default -> { }
            }
        }
        if (config != null) {
            for (Map.Entry<String, Map<String, Object>> toggle : fieldToggles.entrySet()) {
                Map<String, Object> values = toggle.getValue();
                List<String> configurations = new ArrayList<>();
                for (String key : new String[] { "mixinJson", "earlyMixin", "lateMixin" }) {
                    String configuration = string(values, key);
                    if (configuration != null) {
                        configurations.add(configuration);
                    }
                }
                if (configurations.isEmpty()) {
                    continue;
                }
                String field = toggle.getKey();
                String condition = condition(values.get("condition"));
                boolean bool = condition.equals("TRUE") || condition.equals("FALSE");
                Option option = new Option(config, null, fieldNames.getOrDefault(field, field), bool ? "B" : null,
                        Boolean.TRUE.equals(values.get("defaultValue")), condition,
                        Objects.requireNonNullElse(string(values, "toCompare"), ""));
                sourceToggles.add(
                        new Toggle(configurations, List.of(option), fieldCompat.getOrDefault(field, List.of())));
            }
        }
    }

    private static String string(Map<String, Object> values, String key) {
        Object value = values.get(key);
        return value instanceof String string && !string.isEmpty() ? string : null;
    }

    private static ILogger logger() {
        return MixinService.getService().getLogger(Tags.MOD_NAME + "|FBAPI");
    }

    private record Toggle(List<String> configurations, List<Option> options, List<Map<String, Object>> compat) {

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
            for (Map<String, Object> mod : this.compat) {
                String modId = string(mod, "modid");
                if (modId == null) {
                    continue;
                }
                boolean desired = !Boolean.FALSE.equals(mod.get("desired"));
                boolean disables = !Boolean.FALSE.equals(mod.get("disableMixin"));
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
