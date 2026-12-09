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

import com.cleanroommc.cleanroom.mod.ModLoading;
import com.cleanroommc.cleanroom.mod.Mods;
import com.cleanroommc.cleanroom.unify.Integrations;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.KeyDiff;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;

import com.google.common.collect.Sets;
import org.jspecify.annotations.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.FurnaceRecipes;
import net.minecraft.item.crafting.IRecipe;
import net.minecraftforge.fml.common.ModContainer;
import net.minecraftforge.fml.common.registry.ForgeRegistries;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import static com.cleanroommc.cleanroom.unify.MachineRecipes.call;
import static com.cleanroommc.cleanroom.unify.MachineRecipes.get;
import static com.cleanroommc.cleanroom.unify.MachineRecipes.set;
import static com.cleanroommc.cleanroom.unify.MachineRecipes.type;

/**
 * Hides the elements that aren't main from JEI and HEI, and keeps HEI's crafting and furnace recipes current after
 * reloads. Client only.
 */
@SideOnly(Side.CLIENT)
public final class JeiUnification {

    // Touched on the client thread only
    private static @Nullable Object blacklist;
    private static Map<String, ItemStack> blacklisted = Map.of();
    private static @Nullable Object helpers;
    private static volatile @Nullable CraftingView craftingView;
    private static volatile @Nullable SmeltingView smeltingView;

    private JeiUnification() { }

    /**
     * Adds a plugin of our own to theirs, because Cleanroom doesn't build against JEI. JEI registers it again on every
     * start.
     *
     * @param hides the elements to hide, by name
     */
    @SuppressWarnings("unchecked")
    public static void register(Supplier<Map<String, ItemStack>> hides) {
        Class<?> plugin = type("mezz.jei.api.IModPlugin");
        Object proxy = get(type("mezz.jei.JustEnoughItems"), "proxy");
        InvocationHandler handler = (self, method, args) -> switch (method.getName()) {
            case "register" -> {
                Object helpers = call(args[0], "getJeiHelpers");
                Object started = call(helpers, "getIngredientBlacklist");
                JeiUnification.helpers = helpers;
                Map<String, ItemStack> hidden = hides.get();
                hidden.values().forEach(stack -> call(started, "addIngredientToBlacklist", stack));
                blacklist = started;
                blacklisted = hidden;
                CleanroomLog.unify().info("Hid {} unified element(s) in JEI", hidden.size());
                Integrations.run("jei", JeiUnification::nameRecipes);
                yield null;
            }
            case "onRuntimeAvailable" -> {
                if ("Had Enough Items".equals(Mods.get("jei").name())) {
                    Object registry = call(args[0], "getRecipeRegistry");
                    craftingView = new CraftingView(registry, ForgeRegistries.RECIPES.getValuesCollection());
                    Object helpers = JeiUnification.helpers;
                    Integrations.run("hei", () -> {
                        Class<?> maker = type("mezz.jei.plugins.vanilla.furnace.SmeltingRecipeMaker");
                        smeltingView = new SmeltingView(registry, () -> (List<?>) call(maker, "getFurnaceRecipes",
                                        helpers));
                    });
                }
                yield null;
            }
            case "equals" -> self == args[0];
            case "hashCode" -> System.identityHashCode(self);
            case "toString" -> "Cleanroom unification";
            default -> method.isDefault() ? InvocationHandler.invokeDefault(self, method, args) : null;
        };
        ((List<Object>) get(proxy, "plugins")).add(Proxy.newProxyInstance(plugin.getClassLoader(),
                new Class<?>[] { plugin }, handler));
    }

    public static void hide(Map<String, ItemStack> hidden) {
        Object current = blacklist;
        if (current == null) {
            return;
        }
        Map<String, ItemStack> was = blacklisted;
        try {
            KeyDiff<String> diff = KeyDiff.of(was, hidden);
            diff.removed().forEach(name -> call(current, "removeIngredientFromBlacklist", was.get(name)));
            diff.added().forEach(name -> call(current, "addIngredientToBlacklist", hidden.get(name)));
        } catch (RuntimeException | LinkageError e) {
            CleanroomLog.unify().error("Couldn't update what JEI hides after the unification changed", e);
            return;
        }
        blacklisted = hidden;
    }

    public static void updateCrafting() {
        CraftingView view = craftingView;
        if (view != null) {
            Integrations.run("hei", () -> view.update(ForgeRegistries.RECIPES.getValuesCollection()));
        }
    }

    public static void updateSmelting() {
        SmeltingView view = smeltingView;
        if (view != null) {
            // Singleplayer unifies the furnace on the server thread
            Minecraft.getMinecraft().addScheduledTask(() -> Integrations.run("hei", view::update));
        }
    }

    /**
     * Shows Cleanroom as the maker of the unified recipes. Their ids stay in UniDict's namespace, because scripts remove
     * them by those.
     */
    private static void nameRecipes() {
        Map<String, ModContainer> mods = new HashMap<>(ModLoading.named());
        mods.put("unidict", mods.get("cleanroom"));
        set(call(type("mezz.jei.startup.ForgeModIdHelper"), "getInstance"), "modMap", mods);
    }

    // HEI indexes recipes before Strata installs the unified registry
    // A replacement can keep the same name
    static final class CraftingView {

        private static final String CATEGORY = "minecraft.crafting";

        private final Object registry;

        private List<IRecipe> indexed;

        CraftingView(Object registry, Collection<IRecipe> recipes) {
            this.registry = registry;
            indexed = List.copyOf(recipes);
        }

        void update(Collection<IRecipe> recipes) {
            KeyDiff<IRecipe> diff = KeyDiff.ofIdentity(indexed, recipes);
            diff.removed().forEach(recipe -> toggle(recipe, "hideRecipe"));
            diff.added().forEach(recipe -> toggle(recipe, "addRecipe"));
            indexed = List.copyOf(recipes);
        }

        private void toggle(IRecipe recipe, String action) {
            Object wrapper = call(registry, "getRecipeWrapper", recipe, CATEGORY);
            if (wrapper != null) {
                call(registry, action, wrapper, CATEGORY);
            }
        }

    }

    // HEI groups the furnace's recipes by output into wrappers when it starts
    // Wrappers are told apart by what they show
    // and one that comes back is shown again, because HEI keeps every wrapper it was ever given
    static final class SmeltingView {

        private static final String CATEGORY = "minecraft.smelting";

        private final Object registry;
        private final Supplier<List<?>> maker;
        private final Map<Object, Object> wrappers = new HashMap<>();

        private Set<Object> shown;

        SmeltingView(Object registry, Supplier<List<?>> maker) {
            this.registry = registry;
            this.maker = maker;
            // Other plugins' wrappers in the category stay out
            Obj2ObjOrderedMap<Object, Object> current = current();
            Set<Class<?>> types = new HashSet<>();
            current.forEach((_, wrapper) -> types.add(wrapper.getClass()));
            Object category = call(registry, "getRecipeCategory", CATEGORY);
            for (Object wrapper : (List<?>) call(registry, "getRecipeWrappers", category)) {
                if (types.contains(wrapper.getClass())) {
                    Object key = key(wrapper);
                    if (current.containsKey(key)) {
                        wrappers.put(key, wrapper);
                    }
                }
            }
            shown = Set.copyOf(wrappers.keySet());
        }

        private static Object key(Object wrapper) {
            Set<Object> inputs = new HashSet<>();
            for (Object input : (List<?>) get(wrapper, "input")) {
                inputs.add(((ItemStack) input).serializeNBT());
            }
            ItemStack output = (ItemStack) get(wrapper, "output");
            return List.of(inputs, output.serializeNBT(), FurnaceRecipes.instance().getSmeltingExperience(output));
        }

        void update() {
            Map<Object, Object> current = current().asMap();
            Sets.difference(shown, current.keySet())
                    .forEach(key -> call(registry, "hideRecipe", wrappers.get(key), CATEGORY));
            Sets.difference(current.keySet(), shown)
                    .forEach(key -> call(registry, "addRecipe", wrappers.computeIfAbsent(key, current::get), CATEGORY));
            shown = Set.copyOf(current.keySet());
        }

        private Obj2ObjOrderedMap<Object, Object> current() {
            Obj2ObjOrderedMap<Object, Object> current = Obj2ObjMap.linked();
            maker.get().forEach(wrapper -> current.put(key(wrapper), wrapper));
            return current;
        }

    }

}
