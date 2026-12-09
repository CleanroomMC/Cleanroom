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

import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.About;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Art;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Dependency;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Order;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Person;
import com.cleanroommc.cleanroom.mod.LegacyModHandle;
import com.cleanroommc.cleanroom.mod.LibraryContainer;
import com.cleanroommc.cleanroom.mod.ModHandle;
import com.cleanroommc.cleanroom.mod.ModLoading;
import com.cleanroommc.cleanroom.mod.Mods;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.Keyed;
import com.cleanroommc.cleanroom.util.Named;

import org.jspecify.annotations.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiOptions;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.GuiVideoSettings;
import net.minecraft.client.resources.I18n;
import net.minecraft.client.resources.IResourcePack;
import net.minecraft.item.ItemStack;
import net.minecraft.util.text.TextFormatting;
import net.minecraftforge.common.ForgeVersion;
import net.minecraftforge.fml.client.FMLClientHandler;
import net.minecraftforge.fml.client.IModGuiFactory;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * One mod as the mod list shows it, read from its {@link ModDescriptor}. Minecraft and OptiFine have no descriptor of
 * their own, so their factories write one out.
 */
public final class ModEntry implements Named, Keyed {

    private static final String OPTIFINE_VERSION_PREFIX = "OptiFine_1.12.2_";

    private final String id;
    private final String name;
    private final String version;
    private final String innerVersion;
    private final Type type;
    private final About about;
    private final Set<String> dependencies;
    private final Set<String> childIds;
    private final @Nullable ModHandle handle;
    private final @Nullable BiFunction<Minecraft, GuiScreen, GuiScreen> builtinConfig;

    // ModCatalog loads these when the mod is first shown
    @Nullable ImageInfo bannerImage;
    @Nullable ImageInfo iconImage;
    @Nullable ItemStack itemStack;
    boolean bannerLoaded;
    boolean iconLoaded;

    private ModEntry(ModHandle handle, String version, About about,
            @Nullable BiFunction<Minecraft, GuiScreen, GuiScreen> builtinConfig) {
        ModDescriptor descriptor = handle.descriptor();
        this.id = descriptor.id();
        this.name = descriptor.name();
        this.version = version;
        this.innerVersion = descriptor.version();
        this.type = descriptor.kind() == ModDescriptor.Kind.LIBRARY || ModCatalog.LIBRARIES.contains(this.id)
                ? Type.LIBRARY
                : handle.parent() != null ? Type.CHILD : Type.DEFAULT;
        this.about = about;
        this.dependencies = Stream.concat(descriptor.relations()
                        .dependencies()
                        .stream()
                        .filter(dependency -> dependency.order() == Order.AFTER)
                        .map(Dependency::id),
                descriptor.relations().after().stream())
                .filter(modId -> !ModCatalog.IGNORED_DEPENDENCIES.contains(modId))
                .collect(Collectors.toUnmodifiableSet());
        this.childIds = handle.children()
                .stream()
                .map(child -> child.descriptor().id())
                .collect(Collectors.toUnmodifiableSet());
        this.handle = handle;
        this.builtinConfig = builtinConfig;
    }

    private ModEntry(String id, String name, String version, About about,
            BiFunction<Minecraft, GuiScreen, GuiScreen> builtinConfig) {
        this.id = id;
        this.name = name;
        this.version = version;
        this.innerVersion = version;
        this.type = Type.LIBRARY;
        this.about = about;
        this.dependencies = Set.of();
        this.childIds = Set.of();
        this.handle = null;
        this.builtinConfig = builtinConfig;
    }

    public static ModEntry of(ModHandle handle) {
        return new ModEntry(handle, displayVersion(handle), handle.descriptor().about(), null);
    }

    static ModEntry minecraft() {
        // Description provided by minecraft.wiki (CC BY-NC-SA 3.0)
        About about = new About(null,
                "Minecraft is a 3D sandbox adventure game developed by Mojang Studios where players can "
                        + "interact with a fully customizable three-dimensional world made of blocks and entities. "
                        + "Its diverse gameplay options allow players to choose the way they play, creating "
                        + "countless possibilities.",
                "All Rights Reserved (https://www.minecraft.net/en-us/eula)", List.of(new Person("Mojang AB", null,
                        null)),
                List.of(), null, Map.of("homepage", "https://www.minecraft.net", "issues",
                        "https://bugs.mojang.com/browse/MC"),
                new Art(null, null, null, null, List.of()), null);
        return new ModEntry("minecraft", "Minecraft", "1.12.2", about, (mc, parent) -> new GuiOptions(parent,
                        mc.gameSettings));
    }

    static ModEntry optiFine(ModHandle handle) {
        About base = handle.descriptor().about();
        // Copied from https://www.optifine.net/home
        About about = new About(null,
                """
                OptiFine is a Minecraft optimization mod.
                It allows Minecraft to run faster and look better with full support for HD textures and many configuration options.
                """,
                "All Rights Reserved", List.of(new Person("sp614x", null, null)), List.of(), base.credits(), Map.of(
                        "homepage", "https://www.optifine.net/home", "issues",
                        "https://github.com/sp614x/optifine/issues"),
                new Art(base.art().icon(), "minecraft:command_block", base.art().banner(), base.art().background(),
                        List.of()),
                null);
        String version = displayVersion(handle);
        return new ModEntry(handle,
                version.startsWith(OPTIFINE_VERSION_PREFIX)
                        ? version.substring(OPTIFINE_VERSION_PREFIX.length())
                        : version,
                about, (mc, parent) -> new GuiVideoSettings(parent, mc.gameSettings));
    }

    private static String displayVersion(ModHandle handle) {
        return handle instanceof LegacyModHandle legacy
                ? legacy.asModContainer().getDisplayVersion()
                : handle.descriptor().version();
    }

    private static String name(ModDescriptor mod) {
        return translated(mod.id(), "name", mod.name());
    }

    /**
     * {@code mod.<id>.<field>} from the language files, else {@code fallback}.
     */
    private static String translated(String id, String field, String fallback) {
        String key = "mod." + id + "." + field;
        return I18n.hasKey(key) ? I18n.format(key) : fallback;
    }

    private static String text(@Nullable String text) {
        return text == null ? "" : text;
    }

    public Type type() {
        return this.type;
    }

    @Override
    public String id() {
        return this.id;
    }

    @Override
    public String name() {
        return translated(this.id, "name", this.name);
    }

    public String version() {
        return this.version;
    }

    /**
     * The version used for dependency checks. Forge mods can display a different one.
     */
    public String innerVersion() {
        return this.innerVersion;
    }

    /**
     * @return empty when the mod has no description and no summary
     */
    public String description() {
        String description = translated(this.id, "description", text(this.about.description()));
        return description.isEmpty() ? translated(this.id, "summary", text(this.about.summary())) : description;
    }

    public @Nullable String license() {
        return this.about.license();
    }

    public @Nullable String credits() {
        return this.about.credits();
    }

    public @Nullable String authors() {
        List<Person> authors = this.about.authors();
        return authors.isEmpty() ? null : authors.stream().map(Person::name).collect(Collectors.joining(", "));
    }

    public @Nullable String homepage() {
        return this.about.links().get("homepage");
    }

    public @Nullable String issueTracker() {
        return this.about.links().get("issues");
    }

    public @Nullable String itemIcon() {
        return this.about.art().item();
    }

    public @Nullable String icon() {
        return this.path(this.about.art().icon());
    }

    public @Nullable String banner() {
        return this.path(this.about.art().banner());
    }

    public @Nullable String background() {
        return this.path(this.about.art().background());
    }

    /**
     * The mods this one loads after, without the ones every mod depends on.
     */
    public Set<String> dependencies() {
        return this.dependencies;
    }

    public Set<String> childIds() {
        return this.childIds;
    }

    public @Nullable String childNames() {
        return this.handle == null || this.childIds.isEmpty()
                ? null
                : this.handle
                        .children()
                        .stream()
                        .map(child -> name(child.descriptor()))
                        .collect(Collectors.joining(", "));
    }

    /**
     * @return the mod that nests this one, or the mods that asked for this library
     */
    public @Nullable String parentName() {
        if (this.handle == null) {
            return null;
        }
        if (ModLoading.container(this.handle) instanceof LibraryContainer library && !library.requesters().isEmpty()) {
            return library.requesters().stream().map(id -> {
                ModDescriptor mod = Mods.get(id);
                ModDescriptor requester = mod != null ? mod : Mods.library(id);
                return requester == null ? id : name(requester);
            }).collect(Collectors.joining(", "));
        }
        ModHandle parent = this.handle.parent();
        return parent == null ? null : name(parent.descriptor());
    }

    @Nullable
    IResourcePack resourcePack() {
        return FMLClientHandler.instance().getResourcePackFor(this.id);
    }

    boolean hasConfig() {
        if (this.builtinConfig != null) {
            return true;
        }
        IModGuiFactory factory = this.guiFactory();
        return factory != null && factory.hasConfigGui();
    }

    void openConfig(Minecraft mc, GuiScreen parent) {
        if (this.builtinConfig != null) {
            mc.displayGuiScreen(this.builtinConfig.apply(mc, parent));
            return;
        }
        IModGuiFactory factory = this.guiFactory();
        if (factory == null) {
            return;
        }
        try {
            mc.displayGuiScreen(factory.createConfigGui(parent));
        } catch (Exception e) {
            CleanroomLog.strata().error("Failed to build config GUI for mod '{}'", this.id, e);
        }
    }

    /**
     * @return null when Forge has nothing to show for this mod's version
     */
    @Nullable
    Update update() {
        if (this.handle == null) {
            return null;
        }
        ForgeVersion.CheckResult result = ForgeVersion.getCleanResult(ModLoading.container(this.handle));
        return result != null && result.status.shouldDraw()
                ? new Update(result.status, String.valueOf(result.latestFound), result.homepage)
                : null;
    }

    /**
     * A Cleanroom mod's art paths are relative to its source's root. A Forge mod's stay as {@code mcmod.info} has them,
     * since a banner without a leading slash means the mod's pack image.
     */
    private @Nullable String path(@Nullable String path) {
        return path == null || path.isBlank() || this.handle instanceof LegacyModHandle || path.startsWith("/")
                ? path
                : "/" + path;
    }

    private @Nullable IModGuiFactory guiFactory() {
        return this.handle == null
                ? null
                : FMLClientHandler.instance().getGuiFactoryFor(ModLoading.container(this.handle));
    }

    public enum Type {

        DEFAULT(TextFormatting.WHITE),
        LIBRARY(TextFormatting.DARK_GRAY),
        CHILD(TextFormatting.AQUA);

        final TextFormatting style;

        Type(TextFormatting style) {
            this.style = style;
        }

    }

    /**
     * @param url the page to download {@code latest} from
     */
    record Update(ForgeVersion.Status status, String latest, @Nullable String url) {

        boolean updatable() {
            return this.status == ForgeVersion.Status.OUTDATED || this.status == ForgeVersion.Status.BETA_OUTDATED;
        }

        @Nullable
        String text() {
            return switch (this.status) {
                case BETA -> TextFormatting.GOLD + I18n.format("cleanroom.gui.beta");
                case AHEAD -> TextFormatting.LIGHT_PURPLE + I18n.format("cleanroom.gui.ahead", this.latest);
                case BETA_OUTDATED -> TextFormatting.GOLD + this.available("cleanroom.gui.beta_update_available");
                case OUTDATED -> TextFormatting.GREEN + this.available("cleanroom.gui.update_available");
                default -> null;
            };
        }

        private String available(String key) {
            return this.url == null || this.url.isBlank()
                    ? I18n.format(key + "_no_page", this.latest)
                    : I18n.format(key, this.latest, this.url);
        }

    }

}
