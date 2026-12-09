/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.compatibility;

import com.cleanroommc.cleanroom.boot.transform.ClassEditor;
import com.cleanroommc.cleanroom.boot.transform.ClassTarget;
import com.cleanroommc.cleanroom.boot.transform.CodeEmitter;
import com.cleanroommc.cleanroom.boot.transform.Descriptor;
import com.cleanroommc.cleanroom.boot.transform.InstructionMatch;
import com.cleanroommc.cleanroom.boot.util.Boot;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import static java.util.Map.entry;

/**
 * Makes the shared state of mod model loaders safe to load on several threads, and marks them so Strata stops handing
 * their models to the client thread. A class without the expected fields and methods is left as it is, so such a loader
 * stays guarded.
 */
@Boot
@PatchModule(config = "modelLoaders")
public final class ModelLoaderModule extends CompatibilityTransformer {

    private static final String CTM = "team/chisel/ctm/client/model/parsing/ModelLoaderCTM";
    private static final String MARKER = "com/cleanroommc/cleanroom/strata/client/ParallelModelLoader";
    private static final String MAP = "Ljava/util/Map;";
    private static final String SET = "Ljava/util/Set;";
    private static final String CONCURRENT_HASH_MAP = "java/util/concurrent/ConcurrentHashMap";

    /**
     * Maps that loads fill, never with null, and read often enough to be concurrent.
     */
    private static final Map<String, String> CONCURRENT_MAPS = Map.of("forestry/core/utils/ModelUtil",
            "blockDefinitions", CTM, "loadedModels", "blusunrize/immersiveengineering/client/models/obj/IEOBJLoader",
            "cache");

    private static final Map<String, Patch> PATCHES = Map.ofEntries(entry(
                    "forestry/arboriculture/models/WoodModelLoader", Patch.marked()),
            entry("team/chisel/ctm/client/model/parsing/ModelLoaderCTM", Patch.marked()), entry(
                    "blusunrize/immersiveengineering/client/models/obj/IEOBJLoader", Patch.marked()),
            entry("slimeknights/tconstruct/library/client/CustomTextureCreator", Patch.helper()
                            .locked("registerTexture", "registerTextures", "registerTextureForPart")),
            entry("slimeknights/tconstruct/library/client/model/ModelHelper",
                    Patch.helper().locked("loadTransformFromJson")),
            entry("slimeknights/tconstruct/library/client/model/ModifierModelLoader",
                    Patch.marked().locked("loadModel")),
            entry("slimeknights/tconstruct/library/client/model/MaterialModelLoader", Patch.marked()), entry(
                    "slimeknights/tconstruct/library/client/model/ToolModelLoader", Patch.marked()),
            entry("c4/conarm/client/utils/ArmorModelLoader", Patch.marked()), entry(
                    "lance5057/tDefense/core/library/TDModelLoader", Patch.marked()),
            entry("me/desht/pneumaticcraft/client/model/TintedOBJLoader", Patch.marked().maps("cache", "errors")),
            entry("shetiphian/core/forgefixes/OBJLoader", Patch.marked().maps("cache", "errors")), entry(
                    "net/machinemuse/numina/client/model/obj/MuseOBJLoader", Patch.marked().maps("cache", "errors")),
            entry("funwayguy/bdsandm/client/obj/OBJLoaderColored", Patch.marked().maps("cache", "errors")), entry(
                    "lucraft/mods/heroesexpansion/client/models/TintedOBJLoader", Patch.marked()
                            .maps("cache", "errors")),
            entry("me/creepinson/creepinoutils/util/client/gl/AnimatedOBJLoader", Patch.marked()
                            .maps("cache", "errors")),
            entry("dmfmm/starvationahoy/client/OBJLoaderz", Patch.marked().maps("cache", "errors")), entry(
                    "com/mjr/mjrlegendslib/client/model/OBJLoaderCustom", Patch.marked().maps("cache")),
            entry("com/stevekung/moreplanets/client/renderer/OBJLoaderMP", Patch.marked().maps("cache")), entry(
                    "micdoodle8/mods/galacticraft/core/client/model/OBJLoaderGC", Patch.marked().maps("cache")),
            entry("net/rom/exoplanets/internal/client/ExoModelLoader", Patch.marked().maps("cache")), entry(
                    "scud/Load/OBJLoaderCustom", Patch.marked().maps("cache")),
            entry("fr/militario/spacex/sides/SpaceXOBJLoader", Patch.marked().maps("cache")), entry(
                    "net/slimevoid/dynamictransport/client/renderer/BackedModelLoader", Patch.marked().maps("cache")),
            entry("com/github/atomicblom/weirdinggadget/client/opengex/OpenGEXModelLoader",
                    Patch.marked().maps("cache")),
            entry("com/github/atomicblom/projecttable/client/opengex/OpenGEXModelLoader", Patch.marked().maps("cache")),
            entry("mekanism/client/render/obj/MekanismOBJLoader", Patch.marked().maps("modelCache")), entry(
                    "mustapelto/deepmoblearning/client/models/ModelDataModel$LoaderDataModel",
                    Patch.marked().maps("modelCache")),
            entry("mustapelto/deepmoblearning/client/models/ModelLivingMatter$LoaderLivingMatter",
                    Patch.marked().maps("modelCache")),
            entry("mustapelto/deepmoblearning/client/models/ModelPristineMatter$LoaderPristineMatter",
                    Patch.marked().maps("modelCache")),
            entry("library/common/BakedModelLoader", Patch.marked().maps("models")), entry(
                    "troh_library/common/BakedModelLoader", Patch.marked().maps("models")),
            entry("net/dark_roleplay/library/experimental/connected_model/ConnectedModelLoader",
                    Patch.marked().maps("bakers")),
            entry("net/fexcraft/mod/fvtm/render/block/FvtmBlockModelLoader", Patch.marked().maps("MODELS")), entry(
                    "com/gamefantom/sincity/client/LegacyModels", Patch.marked().maps("cache")),
            entry("com/mcfoxes/vehicles/client/ObjBlockModels", Patch.marked().maps("known")), entry(
                    "com/michaelsebero/portium/client/ModernModels", Patch.marked().maps("custom")),
            entry("xy177/farmersfuturedelight/client/model/ModernSpawnEggModel$OptionalLoader",
                    Patch.marked().sets("available")),
            entry("com/nokhxyr/mostlight/client/LampModelLoaders", Patch.marked().maps("files").sets("missing")), entry(
                    "com/gamefantom/mangakacraft/LegacyObjLoader", Patch.marked()
                            .maps("definitions", "meshes")
                            .sets("TEXTURES")),
            entry("logisticspipes/renderer/newpipe/LogisticsNewPipeModel$LogisticsNewPipeModelLoader", Patch.marked()),
            entry("logisticspipes/renderer/newpipe/LogisticsNewPipeModel", Patch.helper().maps("nameTextureIdMap")),
            entry("thebetweenlands/client/render/model/loader/CustomModelLoader", Patch.marked()), entry(
                    "thebetweenlands/client/render/model/loader/extension/SimpleItemLoaderExtension",
                    Patch.helper().maps("dummyReplacementMap")),
            entry("thebetweenlands/client/render/model/loader/extension/AdvancedItemLoaderExtension",
                    Patch.helper().maps("modelContexts")),
            entry("de/sanandrew/mods/sanlib/client/model/EmissiveModelLoader", Patch.marked()), entry(
                    "de/sanandrew/mods/sanlib/lib/util/ReflectionUtils", Patch.helper()
                            .maps("CACHED_METHODS", "CACHED_FIELDS", "CACHED_CTOR")),
            entry("net/fexcraft/mod/fvtm/render/block/RoadLinesModelLoader", Patch.marked()), entry(
                    "net/fexcraft/mod/uni/impl/IDLM", Patch.helper().locked("get")),
            entry("quaternary/incorporeal/feature/cygnusnetwork/client/model/CygnusWordModelLoader", Patch.marked()),
            entry("quaternary/incorporeal/feature/cygnusnetwork/client/model/CygnusWordModel", Patch.helper()
                            .locked("initModelsIfNeeded", "bakeModelsIfNeeded")),
            entry("io/github/phantamanta44/libnine/client/model/ParameterizedItemModelLoader", Patch.marked()), entry(
                    "io/github/phantamanta44/libnine/client/model/SumItemModel$Loader", Patch.marked()),
            entry("io/github/phantamanta44/libnine/client/model/L9CachingModelLoader", Patch.helper().maps("cache")),
            entry("io/github/phantamanta44/libnine/client/model/L9Models$ModelCache", Patch.helper().maps("cache")),
            entry("io/github/phantamanta44/libnine/client/model/ParameterizedItemModelLoader$ResourceInjector",
                    Patch.helper().maps("resources").locked("injectResource")),
            entry("com/hbm/main/client/DynamicPlaceholderModelLoader", Patch.marked()), entry(
                    "com/hbm/items/ClaimedModelLocationRegistry", Patch.helper().locked("find")),
            entry("cd4017be/lib/render/SpecialModelLoader", Patch.marked().locked("accepts", "loadModel")), entry(
                    "net/fexcraft/lib/mc/render/FCLBlockModelLoader", Patch.marked().locked("accepts", "loadModel")),
            entry("com/srpcotesia/client/model/block/loader/ModelParaBushLoader", Patch.marked().locked("accepts")),
            entry("fr/dynamx/client/renders/model/renderer/DxItemModelLoader", Patch.marked().locked("loadModel")),
            entry("net/dark_roleplay/medieval/objects/blocks/building/dry_clay/ModelLoaderHangingBridge",
                    Patch.marked().locked("loadModel")),
            entry("net/dark_roleplay/medieval/objects/blocks/building/timbered_clay/ModelLoaderTimberedClay",
                    Patch.marked().locked("loadModel")),
            entry("net/dark_roleplay/medieval/objects/blocks/decoration/rope_fence/ModelLoaderRopeFence",
                    Patch.marked().locked("loadModel")));

    public ModelLoaderModule() {
        super("cleanroom:model_loaders", allTargets());
    }

    private static Set<String> allTargets() {
        Set<String> targets = new HashSet<>(PATCHES.keySet());
        targets.addAll(CONCURRENT_MAPS.keySet());
        return targets;
    }

    private static void beforeWrite(ClassEditor editor, String owner, String field, String type,
            Consumer<CodeEmitter> code) {
        editor.allMethods().on(InstructionMatch.fieldWrite(owner, field, type)).insertBefore(code);
    }

    private static void synchronize(ClassEditor editor, String owner, List<String> fields, String type,
            String wrapper) {
        for (String field : fields) {
            beforeWrite(editor, owner, field, type, code -> code.invokeStatic("java/util/Collections", wrapper,
                            "(" + type + ")" + type));
        }
    }

    @Override
    public void transform(ClassTarget target, ClassEditor editor) {
        String name = target.name();
        String concurrent = CONCURRENT_MAPS.get(name);
        if (concurrent != null) {
            if (!editor.view().hasField(concurrent, MAP)) {
                return;
            }
            beforeWrite(editor, name, concurrent, MAP,
                    code -> code.pop()
                            .newObject(CONCURRENT_HASH_MAP)
                            .dup()
                            .invokeConstructor(CONCURRENT_HASH_MAP, Descriptor.VOID_METHOD));
        }
        if (CTM.equals(name)) {
            beforeWrite(editor, name, "parsedLocations", SET, code -> code.pop()
                            .invokeStatic(CONCURRENT_HASH_MAP, "newKeySet",
                                    "()L" + CONCURRENT_HASH_MAP + "$KeySetView;"));
        }
        Patch patch = PATCHES.get(name);
        if (patch == null
                || !patch.maps().stream().allMatch(field -> editor.view().hasField(field, MAP))
                || !patch.sets().stream().allMatch(field -> editor.view().hasField(field, SET))
                || !patch.methods().stream().allMatch(method -> editor.view().hasMethodNamed(method))) {
            return;
        }
        synchronize(editor, name, patch.maps(), MAP, "synchronizedMap");
        synchronize(editor, name, patch.sets(), SET, "synchronizedSet");
        if (!patch.methods().isEmpty()) {
            editor.methods(method -> patch.methods().contains(method.name())).makeSynchronized();
        }
        if (patch.loader()) {
            editor.addInterface(MARKER);
        }
    }

    /**
     * What loads write in one class.
     *
     * @param loader  whether the class is a model loader to mark
     * @param maps    maps to synchronize, which may hold null
     * @param sets    sets to synchronize
     * @param methods methods to synchronize by name, none of which loads another mod's model
     */
    private record Patch(boolean loader, List<String> maps, List<String> sets, List<String> methods) {

        static Patch marked() {
            return new Patch(true, List.of(), List.of(), List.of());
        }

        static Patch helper() {
            return new Patch(false, List.of(), List.of(), List.of());
        }

        Patch maps(String... names) {
            return new Patch(loader, List.of(names), sets, methods);
        }

        Patch sets(String... names) {
            return new Patch(loader, maps, List.of(names), methods);
        }

        Patch locked(String... names) {
            return new Patch(loader, maps, sets, List.of(names));
        }

    }

}
