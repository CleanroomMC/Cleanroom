/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata;

import com.cleanroommc.cleanroom.boot.bedrock.Facets;
import com.cleanroommc.cleanroom.boot.bedrock.SourceIndex;
import com.cleanroommc.cleanroom.boot.bedrock.SourceScan;
import com.cleanroommc.cleanroom.common.text.LanguageHooks;
import com.cleanroommc.cleanroom.mod.forge.ForgeLifecycle;
import com.cleanroommc.cleanroom.strata.client.AssetDigest;
import com.cleanroommc.cleanroom.strata.client.NamespaceFolderPack;
import com.cleanroommc.cleanroom.strata.client.ResourceTypes;
import com.cleanroommc.cleanroom.strata.client.StrataResourceManager;
import com.cleanroommc.cleanroom.strata.client.VanillaSounds;
import com.cleanroommc.cleanroom.strata.command.CommandStrata;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.Debugging;

import org.jspecify.annotations.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.text.translation.LanguageMap;
import net.minecraftforge.client.ClientCommandHandler;
import net.minecraftforge.client.resource.IResourceType;
import net.minecraftforge.client.resource.SelectiveReloadStateHandler;
import net.minecraftforge.fml.client.FMLClientHandler;
import net.minecraftforge.fml.common.LoaderState;
import net.minecraftforge.fml.relauncher.Side;

import java.io.File;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * The client's side of Strata, which only the physical client loads.
 */
public final class ClientStrataHooks {

    private static volatile @Nullable ReadLang lang;
    private static volatile @Nullable StrataResourceManager game;
    private static boolean resourceReload;
    private static Set<IResourceType> draggedIn = ConcurrentHashMap.newKeySet();
    private static long reading;
    private static @Nullable ReloadedAssets reloadedAssets;

    private ClientStrataHooks() { }

    public static void lang(IResourceManager manager, Map<String, String> properties, List<String> languages) {
        LanguageHooks.loading(properties, listed(manager, languages)
                        ? VanillaLang.CLIENT_LANG.live(Side.CLIENT)
                        : Map.of());
    }

    public static ResourceLocation langFile(Map<String, String> properties, ResourceLocation file) {
        return LanguageHooks.filled(properties) ? new StrataResourceManager.LoadedLang(file) : file;
    }

    public static void reload(IResourceManager manager, StrataResourceManager strata) {
        boolean gameManager = manager == Minecraft.getMinecraft().getResourceManager();
        strata.publish(gameManager);
        if (!gameManager) {
            return;
        }
        game = strata;
        if (available()) {
            resourceReload = true;
            try {
                Predicate<IResourceType> types = SelectiveReloadStateHandler.INSTANCE.get();
                StrataSystem.clientPipeline()
                        .await(submit(StrataSystem.veins(Side.CLIENT)
                                        .stream()
                                        .filter(vein -> ResourceTypes.selects(types, vein))
                                        .toList()));
            } finally {
                resourceReload = false;
            }
        }
    }

    static CompletableFuture<StrataPipeline.Generation> reload(Collection<? extends Vein<?, ?>> veins) {
        if (!outdated(veins)) {
            return submit(veins);
        }
        Minecraft minecraft = Minecraft.getMinecraft();
        if (!minecraft.isCallingFromMinecraftThread()) {
            List<Vein<?, ?>> asked = List.copyOf(veins);
            return CompletableFuture.supplyAsync(() -> reload(asked), minecraft::addScheduledTask)
                    .thenCompose(Function.identity());
        }
        CleanroomLog.strata().info("strata/ changed since the last resource reload, so the resources reload first");
        Set<IResourceType> types = ResourceTypes.of(veins);
        try {
            FMLClientHandler.instance().refreshResources(types::contains);
        } catch (Throwable t) {
            return CompletableFuture.failedFuture(t);
        }
        return CompletableFuture.completedFuture(StrataSystem.clientPipeline().generation());
    }

    /**
     * What a selective reload accepts. It can include additional categories while it runs, and the listeners after it
     * must receive their resource types too.
     */
    public static Predicate<IResourceType> selection(Predicate<IResourceType> asked) {
        Set<IResourceType> types = ConcurrentHashMap.newKeySet();
        draggedIn = types;
        return asked.or(types::contains);
    }

    public static boolean reloadsServer() {
        return SelectiveReloadStateHandler.INSTANCE.get().test(ResourceTypes.SERVER_DATA);
    }

    public static boolean isGame(StrataResourceManager strata) {
        return strata == game;
    }

    public static boolean reloadedAssets(StrataResourceManager strata, Vein<?, ?> vein) {
        ReloadedAssets reloaded = reloadedAssets;
        StrataPipeline.Generation generation = StrataSystem.clientPipeline().generation();
        return reloaded != null
                && reloaded.published() == strata.published()
                && reloaded.generation() == generation
                && generation.applied(vein);
    }

    public static @Nullable Set<String> resourceDomains(File file) {
        SourceIndex index = SourceIndex.current();
        SourceScan scan = index == null ? null : index.source(file.toPath());
        if (scan == null) {
            return null;
        }
        Set<String> namespaces = scan.facet(Facets.ASSETS);
        return namespaces == null ? Set.of() : namespaces;
    }

    static CompletableFuture<StrataPipeline.Generation> submit(Collection<? extends Vein<?, ?>> veins) {
        return StrataSystem.clientPipeline().reload(veins, Minecraft.getMinecraft()::addScheduledTask);
    }

    static String language() {
        return Minecraft.getMinecraft().gameSettings.language.toLowerCase(Locale.ROOT);
    }

    static void langApplied() {
        lang = new ReadLang(language(), reading);
        if (resourceReload) {
            return;
        }
        if (listed(Minecraft.getMinecraft().getResourceManager(), VanillaLang.locales(language()))) {
            LanguageMap.apply(VanillaLang.CLIENT_LANG.live(Side.CLIENT));
        }
    }

    static void init() {
        ClientCommandHandler.instance.registerCommand(new CommandStrata("strataclient", Side.CLIENT,
                Minecraft.getMinecraft()::addScheduledTask));
        Debugging.runWith("cleanroom.assets.digest", AssetDigest::init);
    }

    static void reading() {
        StrataResourceManager strata = game;
        reading = strata == null ? -1 : strata.published();
    }

    static void applied(StrataPipeline.Generation generation) {
        boolean first = reloadedAssets == null;
        reloadedAssets = new ReloadedAssets(reading, generation);
        if (generation.applied(VanillaLang.CLIENT_LANG)) {
            langApplied();
        }
        if (resourceReload) {
            draggedIn.addAll(ResourceTypes.of(generation.applied()));
            return;
        }
        if (first || !available()) {
            return;
        }
        Minecraft minecraft = Minecraft.getMinecraft();
        if (generation.applied(VanillaSounds.SOUNDS)) {
            minecraft.getSoundHandler().onResourceManagerReload(minecraft.getResourceManager());
        }
        if (generation.applied(VanillaLang.CLIENT_LANG)) {
            minecraft.getSearchTreeManager().onResourceManagerReload(minecraft.getResourceManager());
        }
    }

    private static boolean available() {
        ForgeLifecycle lifecycle = ForgeLifecycle.current();
        return lifecycle != null && lifecycle.hasReachedState(LoaderState.AVAILABLE);
    }

    private static boolean outdated(Collection<? extends Vein<?, ?>> veins) {
        return !(Minecraft.getMinecraft().isCallingFromMinecraftThread() && resourceReload)
                && veins.stream().anyMatch(vein -> vein.basin() == Basin.ASSETS)
                && NamespaceFolderPack.strataChanged();
    }

    private static boolean listed(IResourceManager manager, List<String> languages) {
        StrataResourceManager strata = game;
        if (strata == null) {
            return false;
        }
        String current = language();
        if (!new ReadLang(current, strata.published()).equals(lang)
                || manager != Minecraft.getMinecraft().getResourceManager()
                || !languages.equals(VanillaLang.locales(current))) {
            return false;
        }
        for (String namespace : strata.foreignDomains()) {
            for (String language : languages) {
                if (strata.foreignHolds(new ResourceLocation(namespace, "lang/" + language + ".lang"))) {
                    return false;
                }
            }
        }
        return true;
    }

    private record ReadLang(String language, long published) { }

    private record ReloadedAssets(long published, StrataPipeline.Generation generation) { }

}
