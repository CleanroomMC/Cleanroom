/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.client.strata;

import com.cleanroommc.cleanroom.mod.LegacyModHandle;
import com.cleanroommc.cleanroom.mod.ModLoading;
import com.cleanroommc.cleanroom.strata.source.Stratum;
import com.cleanroommc.cleanroom.util.CleanroomEnvironment;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.Namespaced;

import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import org.jspecify.annotations.Nullable;

import net.minecraft.creativetab.CreativeTabs;
import net.minecraft.init.Blocks;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.text.TextFormatting;
import net.minecraftforge.fml.client.FMLClientHandler;
import net.minecraftforge.fml.common.ModContainer;
import net.minecraftforge.fml.common.registry.ForgeRegistries;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Supplier;

/**
 * Every mod {@link StrataScreen} lists, with its art, item icon and the search filters, and the player's favourites.
 */
final class ModCatalog {

    /**
     * Mods listed as libraries although their descriptors don't say so, such as Forge's built-in containers.
     */
    static final Set<String> LIBRARIES = Set.of("forge", "FML", "mcp", "cleanroom", "cleanmix", "configanytime",
            "mixinbooter", "fugue", "kirino_ecs", "kirino_engine", "kirino_gl");
    /**
     * Dependencies nearly every mod has, which the dependency searches leave out.
     */
    static final Set<String> IGNORED_DEPENDENCIES = Set.of("minecraft", "forge", "FML", "mcp", "cleanroom");
    static final ResourceLocation MINECRAFT_LOGO = texture("minecraft");
    static final ImageInfo MISSING_BANNER_INFO = new ImageInfo(texture("missing_banner"), 120, 120);
    static final ImageInfo MISSING_BACKGROUND_INFO = new ImageInfo(texture("missing_background"), 512, 256);

    private static final Set<CreativeTabs> BROKEN_TAB_ICONS = new ReferenceOpenHashSet<>();
    private static final Map<String, ModEntry> MODS = new HashMap<>();
    private static final Favourites FAVOURITES = new Favourites(() -> CleanroomEnvironment.configDirectory()
            .resolve("cleanroom_mod_list_favourites.txt"));

    static final Map<String, BiPredicate<String, ModEntry>> SEARCH_FILTERS = Map.of("dependencies", (query, mod) -> {
                ModEntry target = MODS.get(query.toLowerCase(Locale.ENGLISH));
                return target != null && target.dependencies().contains(mod.id());
            },
            "dependents", (query, mod) -> mod.dependencies().stream().anyMatch(query::equalsIgnoreCase), "childmods", (
                    query, mod) -> {
                ModEntry target = MODS.get(query.toLowerCase(Locale.ENGLISH));
                return target != null && target.childIds().contains(mod.id());
            },
            "parentmod", (query, mod) -> mod.childIds().stream().anyMatch(query::equalsIgnoreCase));

    private static @Nullable ImageInfo cachedBackground;
    private static @Nullable ModEntry backgroundOwner;
    private static int totalMods;
    private static int totalLibraries;
    private static boolean loaded;

    private ModCatalog() { }

    private static ResourceLocation texture(String name) {
        return new ResourceLocation("cleanroom", "textures/gui/" + name + ".png");
    }

    static void ensureLoaded() {
        if (loaded) {
            return;
        }
        // OptiFine's container sits outside the mod list
        ArrayList<ModContainer> special = new ArrayList<>();
        FMLClientHandler.instance().addSpecialModEntries(special);
        special.forEach(container -> add(ModEntry.optiFine(LegacyModHandle.of(container))));
        ModLoading.mods().forEach(container -> add(ModEntry.of(ModLoading.handle(container))));

        ModEntry minecraft = add(ModEntry.minecraft());
        minecraft.bannerImage = new ImageInfo(MINECRAFT_LOGO, 1024, 256);
        minecraft.bannerLoaded = true;
        minecraft.itemStack = new ItemStack(Blocks.GRASS);

        ModEntry forge = MODS.get("forge");
        if (forge != null) {
            forge.itemStack = new ItemStack(Blocks.ANVIL);
        }

        FAVOURITES.load();
        int mods = 0;
        int libraries = 0;
        for (ModEntry mod : MODS.values()) {
            switch (mod.type()) {
                case LIBRARY -> libraries++;
                case DEFAULT -> mods++;
                default -> { }
            }
        }
        totalMods = mods;
        totalLibraries = libraries;
        loaded = true;
    }

    private static ModEntry add(ModEntry mod) {
        MODS.put(mod.id().toLowerCase(Locale.ENGLISH), mod);
        return mod;
    }

    static Collection<ModEntry> all() {
        ensureLoaded();
        return MODS.values();
    }

    static @Nullable ModEntry get(String modId) {
        ensureLoaded();
        return MODS.get(modId.toLowerCase(Locale.ENGLISH));
    }

    static @Nullable ModEntry find(Stratum mod) {
        ensureLoaded();
        ModEntry primary = MODS.get(mod.name().toLowerCase(Locale.ENGLISH));
        if (primary != null) {
            return primary;
        }
        for (String id : mod.modIds()) {
            ModEntry candidate = MODS.get(id.toLowerCase(Locale.ENGLISH));
            if (candidate != null) {
                return candidate;
            }
        }
        return null;
    }

    static int totalMods() {
        ensureLoaded();
        return totalMods;
    }

    static int totalLibraries() {
        ensureLoaded();
        return totalLibraries;
    }

    static boolean isFavourite(String modId) {
        return FAVOURITES.has(modId);
    }

    static void toggleFavourite(String modId) {
        FAVOURITES.toggle(modId);
    }

    static void saveFavourites() {
        FAVOURITES.save();
    }

    static boolean matchesFilter(String query, ModEntry mod) {
        if (!query.startsWith("@")) {
            return false;
        }
        int end = query.indexOf(':');
        if (end == -1) {
            return false;
        }
        String type = query.substring(1, end).toLowerCase(Locale.ENGLISH);
        BiPredicate<String, ModEntry> predicate = SEARCH_FILTERS.get(type);
        return predicate != null && predicate.test(query.substring(end + 1), mod);
    }

    static String formatQuery(String fullQuery, String partial, int displayPos) {
        if (!fullQuery.startsWith("@")) {
            return partial;
        }
        int split = fullQuery.indexOf(':');
        if (split != -1 && displayPos > split) {
            return TextFormatting.WHITE + partial + TextFormatting.RESET;
        }
        int localSplit = split != -1 && displayPos + partial.length() >= split ? partial.indexOf(':') : -1;
        if (localSplit != -1) {
            return TextFormatting.GOLD + partial.substring(0, localSplit + 1) + TextFormatting.WHITE
                    + partial.substring(localSplit + 1) + TextFormatting.RESET;
        }
        return TextFormatting.GOLD + partial + TextFormatting.RESET;
    }

    static ImageInfo getBanner(String modId) {
        ModEntry data = get(modId);
        if (data == null) {
            return MISSING_BANNER_INFO;
        }
        if (data.bannerImage != null) {
            return data.bannerImage;
        }
        if (data.iconImage != null) {
            ImageInfo icon = data.iconImage;
            return new ImageInfo(icon.resource(), icon.width() * 10, icon.height() * 10);
        }
        return MISSING_BANNER_INFO;
    }

    static ImageInfo currentBackground() {
        return cachedBackground != null ? cachedBackground : MISSING_BACKGROUND_INFO;
    }

    static void loadBackground(ModEntry mod) {
        if (backgroundOwner == mod) {
            return;
        }
        // A mod's background keeps one texture name, so the old one has to go first
        releaseBackground();
        cachedBackground = ImageType.BACKGROUND.load(mod);
        backgroundOwner = mod;
    }

    /**
     * Frees the shown mod's background texture. {@link #currentBackground()} answers with the placeholder afterwards.
     */
    static void releaseBackground() {
        backgroundOwner = null;
        if (cachedBackground != null) {
            cachedBackground.release();
            cachedBackground = null;
        }
    }

    static void loadBanner(ModEntry data) {
        if (data.bannerLoaded) {
            return;
        }
        data.bannerLoaded = true;
        ImageInfo banner = ImageType.BANNER.load(data);
        if (banner != null) {
            data.bannerImage = banner;
        }
    }

    /**
     * Loads the mod's icon, else its banner when that is square.
     */
    static void loadIcon(ModEntry data) {
        if (data.iconLoaded) {
            return;
        }
        data.iconLoaded = true;
        data.iconImage = ImageType.ICON.load(data);
        if (data.iconImage != null) {
            return;
        }
        ImageInfo banner = data.bannerImage != null ? data.bannerImage : ImageType.BANNER.load(data);
        if (banner == null) {
            return;
        }
        if (banner.width() == banner.height()) {
            data.iconImage = banner;
            data.bannerImage = banner;
            data.bannerLoaded = true;
        } else if (data.bannerImage == null) {
            banner.release();
        }
    }

    static void loadItemIcon(ModEntry mod) {
        if (mod.itemStack != null) {
            return;
        }
        mod.itemStack = new ItemStack(Blocks.GRASS);
        String id = mod.id();

        String itemIcon = mod.itemIcon();
        if (itemIcon != null && !itemIcon.isBlank()) {
            try {
                String[] parts = itemIcon.split(":");
                Item item = Item.getByNameOrId(parts.length == 1 ? parts[0] : parts[0] + ":" + parts[1]);
                if (item != null) {
                    int meta = parts.length > 2 ? Integer.parseInt(parts[2]) : 0;
                    mod.itemStack = new ItemStack(item, 1, meta);
                    return;
                }
            } catch (Exception e) {
                CleanroomLog.strata().warn("Failed to parse item icon '{}' for mod '{}'", itemIcon, id, e);
            }
        }

        for (CreativeTabs tab : CreativeTabs.CREATIVE_TAB_ARRAY) {
            if (tab == null || BROKEN_TAB_ICONS.contains(tab)) {
                continue;
            }
            // `null` when a mod's tab has no icon
            ItemStack tabItem;
            try {
                tabItem = tab.getIcon();
            } catch (Throwable t) {
                BROKEN_TAB_ICONS.add(tab);
                CleanroomLog.strata()
                        .warn("Failed to get item icon from tab '{}', it will be skipped", tab.getTabLabel(), t);
                continue;
            }
            if (tabItem == null || tabItem.isEmpty()) {
                continue;
            }
            Namespaced resource = tabItem.getItem().getRegistryName();
            if (resource != null && resource.namespace().equals(id)) {
                mod.itemStack = tabItem;
                return;
            }
        }

        for (Item item : ForgeRegistries.ITEMS) {
            if (item == null) {
                continue;
            }
            Namespaced resource = item.getRegistryName();
            if (resource != null && resource.namespace().equals(id)) {
                mod.itemStack = new ItemStack(item);
                return;
            }
        }
    }

    /**
     * Favourite mod ids, one per line. An id stays until the player removes it, also while its mod isn't installed.
     */
    static final class Favourites {

        private final Set<String> mods = new LinkedHashSet<>();
        private final Supplier<Path> file;

        private boolean needsSave;

        Favourites(Supplier<Path> file) {
            this.file = file;
        }

        void toggle(String modId) {
            if (!this.mods.remove(modId)) {
                this.mods.add(modId);
            }
            this.needsSave = true;
        }

        boolean has(String modId) {
            return this.mods.contains(modId);
        }

        void load() {
            this.mods.clear();
            Path file = this.file.get();
            if (!Files.exists(file)) {
                return;
            }
            try {
                List<String> lines = Files.readAllLines(file);
                lines.stream().map(String::strip).filter(line -> !line.isEmpty()).forEach(this.mods::add);
            } catch (IOException e) {
                CleanroomLog.strata().warn("Failed to load mod list favourites", e);
            }
        }

        void save() {
            if (!this.needsSave) {
                return;
            }
            try {
                Path file = this.file.get();
                Files.createDirectories(file.getParent());
                Files.write(file, this.mods);
                this.needsSave = false;
            } catch (IOException e) {
                CleanroomLog.strata().warn("Failed to save mod list favourites", e);
            }
        }

    }

}
