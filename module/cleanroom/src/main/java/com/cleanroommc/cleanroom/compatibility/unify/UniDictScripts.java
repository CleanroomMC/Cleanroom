/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.compatibility.unify;

import com.cleanroommc.cleanroom.boot.GameLoader;
import com.cleanroommc.cleanroom.label.Label;
import com.cleanroommc.cleanroom.label.Labels;
import com.cleanroommc.cleanroom.label.legacy.OreLabels;
import com.cleanroommc.cleanroom.unify.MachineRecipes;
import com.cleanroommc.cleanroom.unify.Unification;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.Named;
import com.cleanroommc.vectra.api.map.ints.Int2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;
import com.cleanroommc.vectra.api.set.ints.IntSet;
import com.cleanroommc.vectra.map.objs.Obj2ObjLinkedMap;

import com.google.gson.JsonParseException;
import gnu.trove.map.hash.THashMap;
import org.apache.commons.lang3.text.WordUtils;
import org.jspecify.annotations.Nullable;

import net.minecraft.item.ItemStack;
import net.minecraft.launchwrapper.Launch;

import java.lang.classfile.Annotation;
import java.lang.classfile.AnnotationElement;
import java.lang.classfile.ClassFile;
import java.lang.classfile.Opcode;
import java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute;
import java.lang.classfile.attribute.RuntimeVisibleParameterAnnotationsAttribute;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static java.lang.constant.ConstantDescs.CD_Object;
import static java.lang.constant.ConstantDescs.CD_String;
import static java.lang.constant.ConstantDescs.CD_int;
import static java.lang.constant.ConstantDescs.CD_void;
import static java.lang.constant.ConstantDescs.INIT_NAME;
import static java.lang.constant.ConstantDescs.MTD_void;

/**
 * Generates {@code mods.unidict.api} and {@code mods.unidict.removalByKind} for CraftTweaker scripts and evaluates
 * their calls against every ore name ending in a metal ingot name.
 */
public final class UniDictScripts {

    private static final String API = "com.cleanroommc.cleanroom.unify.script.UniDictApi";
    private static final String REMOVAL = "com.cleanroommc.cleanroom.unify.script.RemovalByKind";
    private static final ClassDesc HOOKS = ClassDesc.of(UniDictScripts.class.getName());
    private static final ClassDesc STRINGS = CD_String.arrayType();
    private static final ClassDesc OBJECTS = CD_Object.arrayType();
    private static final ClassDesc OPTIONAL = ClassDesc.of("stanhebben.zenscript.annotations.Optional");
    private static final List<Template> TEMPLATES = new CopyOnWriteArrayList<>();
    private static final Map<String, Map<String, Set<String>>> REMOVALS = Map.of("crafting",
            Collections.synchronizedMap(new HashMap<>()), "furnace", Collections.synchronizedMap(new HashMap<>()));

    private UniDictScripts() { }

    public static void newShapedRecipeTemplate(String output, int count, Object[][] inputs) {
        Object[][] grid = new Object[3][3];
        for (int y = 0; y < Math.min(3, inputs.length); y++) {
            for (int x = 0; x < Math.min(3, inputs[y].length); x++) {
                grid[y][x] = input(inputs[y][x]);
            }
        }
        TEMPLATES.add(new Template(output, count, true, grid));
    }

    public static void newShapelessRecipeTemplate(String output, int count, Object[] inputs) {
        TEMPLATES.add(new Template(output, count, false,
                new Object[][] { Arrays.stream(inputs).map(UniDictScripts::input).toArray() }));
    }

    public static @Nullable String from(@Nullable String name) {
        String from = String.valueOf(name).toLowerCase(Locale.ROOT);
        if (REMOVALS.containsKey(from)) {
            return from;
        }
        CleanroomLog.unify()
                .error("A script asked for mods.unidict.removalByKind.get(\"{}\"), which doesn't exist", name);
        return null;
    }

    public static void remove(String from, String kind, String @Nullable [] with) {
        REMOVALS.get(from).put(kind, with == null ? Set.of() : Set.of(with));
    }

    public static boolean any() {
        return !TEMPLATES.isEmpty() || REMOVALS.values().stream().anyMatch(removals -> !removals.isEmpty());
    }

    public static Scripted of(Unification unification) {
        return new Scripted(unification);
    }

    public static Map<ItemStack, ItemStack> smelting(Map<ItemStack, ItemStack> smelting, Unification unification) {
        if (REMOVALS.get("furnace").isEmpty()) {
            return smelting;
        }
        Scripted scripted = of(unification);
        Map<ItemStack, ItemStack> out = new Obj2ObjLinkedMap<>(smelting).asMap();
        out.values().removeIf(output -> scripted.removes("furnace", output));
        return out;
    }

    static void register() {
        ((GameLoader) Launch.classLoader).registerGeneratedClasses(Map.of(API, api(), REMOVAL, removal()));
        Class<?> tweaker = MachineRecipes.type("crafttweaker.CraftTweakerAPI");
        MachineRecipes.call(tweaker, "registerClass", MachineRecipes.type(API));
        MachineRecipes.call(tweaker, "registerClass", MachineRecipes.type(REMOVAL));
    }

    static byte[] api() {
        return ClassFile.of().build(ClassDesc.of(API), type -> {
            type.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL).with(zen("ZenClass", "mods.unidict.api"));
            for (String name : new String[] { "newShapedRecipeTemplate", "newShapelessRecipeTemplate" }) {
                MethodTypeDesc takes = MethodTypeDesc.of(CD_void, CD_String, CD_int,
                        name.equals("newShapedRecipeTemplate") ? OBJECTS.arrayType() : OBJECTS);
                type.withMethod(name, takes, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, m -> m.with(zen("ZenMethod",
                                null))
                                .withCode(c -> c.aload(0)
                                        .iload(1)
                                        .aload(2)
                                        .invokestatic(HOOKS, name, takes)
                                        .return_()));
            }
        });
    }

    static byte[] removal() {
        ClassDesc self = ClassDesc.of(REMOVAL);
        MethodTypeDesc ctor = MethodTypeDesc.of(CD_void, CD_String);
        MethodTypeDesc remove = MethodTypeDesc.of(CD_void, CD_String, STRINGS);
        return ClassFile.of()
                .build(self, type -> type
                                .withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL)
                                .with(zen("ZenClass", "mods.unidict.removalByKind"))
                                .withField("from", CD_String, ClassFile.ACC_PRIVATE | ClassFile.ACC_FINAL)
                                .withMethodBody(INIT_NAME, ctor, ClassFile.ACC_PRIVATE, c -> c.aload(0)
                                                .invokespecial(CD_Object, INIT_NAME, MTD_void)
                                                .aload(0)
                                                .aload(1)
                                                .putfield(self, "from", CD_String)
                                                .return_())
                                .withMethod("get", MethodTypeDesc.of(self, CD_String),
                                        ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, m -> m.with(zen("ZenMethod", null))
                                                .withCode(c -> c.aload(0)
                                                        .invokestatic(HOOKS, "from", MethodTypeDesc.of(CD_String,
                                                                        CD_String))
                                                        .astore(0)
                                                        .aload(0)
                                                        .ifThen(Opcode.IFNULL, none -> none.aconst_null().areturn())
                                                        .new_(self)
                                                        .dup()
                                                        .aload(0)
                                                        .invokespecial(self, INIT_NAME, ctor)
                                                        .areturn()))
                                .withMethod("remove", remove, ClassFile.ACC_PUBLIC, m -> m.with(zen("ZenMethod", null))
                                                .with(RuntimeVisibleParameterAnnotationsAttribute.of(List.of(List.of(),
                                                        List.of(Annotation.of(OPTIONAL)))))
                                                .withCode(c -> c.aload(0)
                                                        .getfield(self, "from", CD_String)
                                                        .aload(1)
                                                        .aload(2)
                                                        .invokestatic(HOOKS, "remove", remove.insertParameterTypes(0,
                                                                        CD_String))
                                                        .return_())));
    }

    private static RuntimeVisibleAnnotationsAttribute zen(String annotation, @Nullable String name) {
        ClassDesc type = ClassDesc.of("stanhebben.zenscript.annotations." + annotation);
        return RuntimeVisibleAnnotationsAttribute.of(name == null
                        ? Annotation.of(type)
                        : Annotation.of(type, AnnotationElement.ofString("value", name)));
    }

    private static @Nullable Object input(@Nullable Object input) {
        if (input == null || input instanceof String) {
            return input;
        }
        return switch (MachineRecipes.call(input, "getInternal")) {
            case ItemStack stack -> stack;
            case String ore -> new Ore(ore);
            case null, default -> null;
        };
    }

    public record Template(String output, int count, boolean shaped, Object[][] inputs) { }

    public record Ore(String name) implements Named { }

    public record Resource(String name, Obj2ObjOrderedMap<String, ItemStack> kinds) implements Named { }

    public static final class Scripted {

        private final List<Resource> resources = new ArrayList<>();
        private final Set<String> kinds = new HashSet<>();
        private final Int2ObjMap<Map.Entry<Resource, String>> items = Int2ObjMap.create();

        private Scripted(Unification unification) {
            Obj2ObjOrderedMap<String, List<ItemStack>> ores = Obj2ObjMap.linked();
            StringJoiner names = new StringJoiner("|", "(", ")$");
            boolean anyMetal = false;
            for (String ore : OreLabels.allNames()) {
                Label<ItemStack> label = Labels.ITEM.label(OreLabels.label(ore));
                List<ItemStack> elements = new ArrayList<>(unification.index().plain(label));
                elements.addAll(unification.index().trimmed(label));
                ores.put(ore, elements);
                if (ore.startsWith("ingot")) {
                    String name = ore.substring("ingot".length());
                    if (!UniDictConfig.NOT_METAL.matcher(name).find()) {
                        names.add(Pattern.quote(WordUtils.capitalize(name)));
                        anyMetal = true;
                    }
                }
            }
            if (!anyMetal) {
                return;
            }
            Pattern resource = Pattern.compile(names.toString());
            Map<String, Resource> found = new THashMap<>();
            ores.forEach((ore, elements) -> {
                Matcher matcher = resource.matcher(ore);
                if (!matcher.find()) {
                    return;
                }
                String kind = ore.substring(0, matcher.start());
                kinds.add(kind);
                if (!elements.isEmpty()) {
                    found.computeIfAbsent(matcher.group(), name -> new Resource(name, Obj2ObjMap.linked()))
                            .kinds()
                            .put(kind, elements.getFirst());
                }
            });
            found.keySet().removeAll(unification.rules().legacyBlacklist());
            resources.addAll(found.values());
            IntSet ignored = IntSet.create();
            for (String name : unification.rules().ignore()) {
                try {
                    Labels.ITEM.read(name).forEach(stack -> ignored.add(UniDictConfig.key(stack)));
                } catch (JsonParseException _) {
                    // Reported where the rules bake
                }
            }
            for (Resource each : resources) {
                each.kinds().reversed().forEach((kind, _) -> {
                    for (ItemStack element : ores.get(kind + each.name())) {
                        int key = UniDictConfig.key(element);
                        if (!ignored.contains(key)) {
                            items.put(key, Map.entry(each, kind));
                        }
                    }
                });
            }
        }

        public boolean removes(String from, ItemStack output) {
            Map.Entry<Resource, String> found = output.isEmpty() ? null : items.get(UniDictConfig.key(output));
            Set<String> with = found == null ? null : REMOVALS.get(from).get(found.getValue());
            return with != null
                    && with.stream()
                            .allMatch(kind -> !kinds.contains(kind) || found.getKey().kinds().containsKey(kind));
        }

        public List<Template> templates() {
            return TEMPLATES;
        }

        public List<Resource> resources(Template template) {
            Set<String> needed = new HashSet<>();
            for (Object[] row : template.inputs()) {
                for (Object input : row) {
                    if (input instanceof String kind) {
                        needed.add(kind);
                    }
                }
            }
            return needed.add(template.output())
                    ? resources.stream()
                            .filter(resource -> needed.stream().allMatch(resource.kinds()::containsKey))
                            .toList()
                    : List.of();
        }

    }

}
