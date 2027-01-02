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

import com.cleanroommc.cleanroom.boot.transform.Access;
import com.cleanroommc.cleanroom.boot.transform.ClassEditor;
import com.cleanroommc.cleanroom.boot.transform.CodeEmitter;
import com.cleanroommc.cleanroom.boot.transform.Descriptor;
import com.cleanroommc.cleanroom.boot.transform.InstructionMatch;
import com.cleanroommc.cleanroom.boot.transform.Op;
import com.cleanroommc.cleanroom.boot.util.Boot;
import com.cleanroommc.cleanroom.util.Mapping;

import java.util.Objects;

import static com.cleanroommc.cleanroom.compatibility.CompatibilityTransformer.CLIENT_HOOKS;
import static com.cleanroommc.cleanroom.compatibility.CompatibilityTransformer.COMPATIBILITY_HOOKS;
import static com.cleanroommc.cleanroom.compatibility.CompatibilityTransformer.MOD_HOOKS;

/**
 * The patches small enough to be one method each. {@link PatchModules} builds a patch's plan from its method only when
 * one of its classes is present, so the patches of absent mods link nothing.
 * <p>
 * The methods are public because {@link PatchModules} reflects on them from another class loader.
 */
@Boot
public final class ModPatches {

    private static final String SWAMP_TREE = "zmaster587/advancedRocketry/world/decoration/MapGenSwampTree";
    private static final String OPEN_COMPUTERS_MODELS = "li/cil/oc/client/renderer/block/ModelInitialization"
            + "$$anonfun$onModelBake$1$$anonfun$applyOrElse$2";

    private ModPatches() { }

    /**
     * Advanced Rocketry 2.0 keeps a rocket's inventory open by adding a check behind the second {@code invokespecial}
     * of {@code EntityPlayer.onUpdate}, the call to {@code super}. The one before it calls the private {@code isInBed},
     * which Cleanroom's build does with {@code invokevirtual}, so the check goes behind the first.
     * <p>
     * Its counter starts at 1 and matches at 0. Flipping the branch behind the only comparison with
     * {@code invokespecial} makes it match at 1.
     */
    @PatchModule(id = "cleanroom:advanced_rocketry", classes = "zmaster587/advancedRocketry/asm/ClassTransformer",
            config = "advancedRocketry")
    public static void advancedRocketry(ClassEditor editor) {
        editor.methodsNamed("transform")
                .after(InstructionMatch.intConstant(Op.INVOKESPECIAL.bytecode()))
                .nextMatching(InstructionMatch.opcode(Op.IFNE))
                .invertBranch();
    }

    /**
     * Each Advanced Rocketry planet builds the same swamp tree canopy, half a million block positions, and only reads
     * it. They share the first one.
     */
    @PatchModule(id = "cleanroom:advanced_rocketry_swamp_tree", classes = SWAMP_TREE, config = "advancedRocketry")
    public static void advancedRocketrySwampTree(ClassEditor editor) {
        editor.method("buildCanopy", "()V")
                .guardEntry(code -> code.invokeStatic(MOD_HOOKS, "swampCanopy", Descriptor.method("java/util/Map")),
                        Op.IFNULL, code -> code.aload(0)
                                .invokeStatic(MOD_HOOKS, "swampCanopy", Descriptor.method("java/util/Map"))
                                .putField(SWAMP_TREE, "cachedCanopy", "java/util/Map")
                                .returnVoid())
                .beforeReturns(code -> code.aload(0)
                        .getField(SWAMP_TREE, "cachedCanopy", "java/util/Map")
                        .invokeStatic(MOD_HOOKS, "swampCanopy", Descriptor.method(Descriptor.VOID, "java/util/Map")));
    }

    /**
     * Barkifier's {@code getSubItems} copies the block registry's names to an array for every block it visits. JEI,
     * WTS, Embers, Rustic and Extra Utilities 2 each list its items, and in large packs each list took seconds. It
     * lists them through {@link ModClientHooks#barkifierSubItems}.
     */
    @PatchModule(id = "cleanroom:barkifier", classes = "tschipp/barkifier/ItemBarkifiedLog", config = "barkifier")
    public static void barkifier(ClassEditor editor) {
        editor.methodsNamed(Mapping.name("getSubItems", "func_150895_a"))
                .delegateToStatic(CLIENT_HOOKS, "barkifierSubItems", Descriptor.method(Descriptor.VOID,
                                "net/minecraft/item/Item", "net/minecraft/creativetab/CreativeTabs",
                                "net/minecraft/util/NonNullList"));
    }

    /**
     * BetterConfig loads a mod's own config classes behind the {@code ConfigManager.sync} call in
     * {@code FMLModContainer.constructMod}. {@code ConfigManager.loadData} makes that call for every mod before any is
     * constructed, so BetterConfig hooks in behind {@code processFieldAnnotations}, the call that followed it.
     */
    @PatchModule(id = "cleanroom:betterconfig", classes = "meldexun/betterconfig/asm/patches/FMLModContainerPatch")
    public static void betterConfig(ClassEditor editor) {
        editor.allMethods().on(InstructionMatch.stringConstant("sync")).replaceWithConstant("processFieldAnnotations");
    }

    /**
     * Better Diving writes the default energy, oxygen and inventory tags of its items from an
     * {@code AttachCapabilitiesEvent} listener. Its items get an {@code initCapabilities} of their own, so their stacks
     * build their capabilities at once and carry those tags from the start.
     */
    @PatchModule(id = "cleanroom:better_diving",
            classes = {
                    "meldexun/better_diving/item/ItemDivingChest", "meldexun/better_diving/item/ItemEnergyStorage",
                    "meldexun/better_diving/item/ItemSeamoth", "meldexun/better_diving/item/ItemTool"
            },
            config = "betterDiving")
    public static void betterDiving(ClassEditor editor) {
        editor.addMethodIfNameAbsent("initCapabilities", Descriptor.method(
                        "net/minecraftforge/common/capabilities/ICapabilityProvider", "net/minecraft/item/ItemStack",
                        "net/minecraft/nbt/NBTTagCompound"),
                Access.PUBLIC, code -> code.pushNull().areturn());
    }

    /**
     * Better Records stops a record's queue with {@code Thread.stop}, which the universal rule turns into an interrupt.
     * The queue now checks for the interrupt after each song.
     */
    @PatchModule(id = "cleanroom:betterrecords",
            classes = "tech/feldman/betterrecords/client/sound/SoundManager$queueSongsAt$job$1",
            config = "betterRecords")
    public static void betterRecords(ClassEditor editor) {
        final String thread = "java/lang/Thread";
        editor.method("invoke", Descriptor.VOID_METHOD)
                .on(InstructionMatch.callNamed("playSound"))
                .insertAfter(code -> code
                        .invokeStatic(thread, "currentThread", Descriptor.method(thread))
                        .invokeVirtual(thread, "isInterrupted", Descriptor.method(Descriptor.BOOLEAN))
                        .ifThen(Op.IFNE, then -> then.returnVoid()));
    }

    /**
     * Better Sprinting finds {@code setSprinting} in {@code EntityPlayerSP.onLivingUpdate} 130 instructions past its
     * entry, which holds for Forge's build. Cleanroom's build has more labels, line numbers and frames in between, so
     * both reads of that distance ask {@link ModHooks#betterSprintingCall} where the call is.
     */
    @PatchModule(id = "cleanroom:bettersprinting",
            classes = "chylex/bettersprinting/system/core/TransformerEntityPlayerSP", config = "betterSprinting")
    public static void betterSprinting(ClassEditor editor) {
        // `entry + 130` becomes `betterSprintingCall(entry, method) + 0`, and `entry + 131` adds 1
        // Slot 1 holds MethodNode
        editor.methodsNamed("transformSprinting")
                .on(InstructionMatch.opcode(Op.SIPUSH).and(i -> i.intValue() == 130 || i.intValue() == 131))
                .replaceWith((insn, code) -> code
                        .aload(1)
                        .invokeStatic(MOD_HOOKS, "betterSprintingCall", Descriptor.method(Descriptor.INT,
                                        Descriptor.INT, "org/objectweb/asm/tree/MethodNode"))
                        .pushInt(insn.intValue() - 130));
    }

    /**
     * BiomeTweaker removes biome types from {@code BiomeDictionary.biomeInfoMap} by reflection, which Labels replaced.
     * The two methods that write types go to {@link ModHooks}. {@code checkFields} looks the map up before it finds the
     * field its generation weights need, so it takes another field in its place.
     */
    @PatchModule(id = "cleanroom:biometweaker", classes = "me/superckl/biometweaker/util/BiomeHelper")
    public static void biomeTweaker(ClassEditor editor) {
        final String biome = "net/minecraft/world/biome/Biome";
        editor.methodsNamed("modifyBiomeDicType")
                .delegateToStatic(MOD_HOOKS, "biomeTweakerType", Descriptor.method(Descriptor.VOID, biome,
                                "net/minecraftforge/common/BiomeDictionary$Type", Descriptor.BOOLEAN));
        editor.methodsNamed("removeAllBiomeDicType")
                .delegateToStatic(MOD_HOOKS, "biomeTweakerClear", Descriptor.method(Descriptor.VOID, biome));
        editor.methodsNamed("checkFields")
                .on(InstructionMatch.stringConstant("biomeInfoMap"))
                .replaceWithConstant("DEBUG");
    }

    /**
     * Controllable pages through the recipe book with its bumpers and triggers, and casts the book to the accessor
     * mixins that {@link MixinModule} cancels. Cleanroom has no recipe book, so both scroll methods do nothing.
     */
    @PatchModule(id = "cleanroom:controllable", classes = "com/mrcrayfish/controllable/client/ControllerInput",
            config = "controllable")
    public static void controllable(ClassEditor editor) {
        editor.methodsNamed("scrollRecipeTab", "scrollRecipePage").returnVoid();
    }

    /**
     * CraftTweaker compares every recipe's output with every output that scripts remove.
     * {@link ModHooks#craftTweakerOutputs} leaves only the ones that can match.
     */
    @PatchModule(id = "cleanroom:crafttweaker_removal",
            classes = "crafttweaker/mc1120/recipes/MCRecipeManager$ActionRemoveRecipesNoIngredients",
            config = "craftTweaker")
    public static void craftTweakerRemoval(ClassEditor editor) {
        editor.methodsNamed("matches")
                .on(InstructionMatch.interfaceCall("java/util/List", "iterator", "()Ljava/util/Iterator;"))
                .replaceWith(code -> code.aload(1)
                        .invokeStatic(MOD_HOOKS, "craftTweakerOutputs",
                                "(Ljava/util/List;Ljava/lang/Object;)Ljava/util/Iterator;"));
        editor.methodsNamed("apply")
                .beforeReturns(code -> code.invokeStatic(MOD_HOOKS, "craftTweakerForgetOutputs", "()V"));
    }

    /**
     * Crossbow calls the static {@code ICrossbowArrowData.get} from {@code EntityArrow} without the interface flag.
     * Cleanroom compiles Minecraft to a class version where the JVM rejects that, so the flag is set.
     */
    @PatchModule(id = "cleanroom:crossbow",
            classes = "git/jbredwards/crossbow/mod/asm/transformer/TransformerEntityArrow", config = "crossbow")
    public static void crossbow(ClassEditor editor) {
        // The false pushed right after the descriptor is the itf argument of MethodInsnNode
        editor.methodsNamed("transform")
                .after(InstructionMatch.stringConstant("(Lnet/minecraftforge/common/capabilities/ICapabilityProvider;)"
                                + "Lgit/jbredwards/crossbow/mod/common/capability/ICrossbowArrowData;"))
                .next(InstructionMatch.opcode(Op.ICONST_0))
                .replaceWithOp(Op.ICONST_1);
    }

    /**
     * DumbLibrary's model commands read {@code UnpackedBakedQuad.unpackedData}, which is gone. They move the packed
     * vertices of every other quad, and an {@code UnpackedBakedQuad} holds packed vertices too, so they never see one.
     */
    @PatchModule(id = "cleanroom:dumblibrary", classes = "net/dumbcode/dumblibrary/client/model/ModelCommandRegistry")
    public static void dumbLibrary(ClassEditor editor) {
        editor.allMethods()
                .on(InstructionMatch.instanceOf("net/minecraftforge/client/model/pipeline/UnpackedBakedQuad"))
                .replaceWith(code -> code.pop().pushBoolean(false));
    }

    /**
     * Enchantment Control adds its names to {@code Locale} at the second {@code invokespecial} of
     * {@code loadLocaleDataFiles}, which Cleanroom's build does not have, and Strata's language loading returns before
     * it. Its patch goes through {@link ModHooks#enchantmentControlLocale}, which adds them before each return.
     */
    @PatchModule(id = "cleanroom:enchcontrol", classes = "austeretony/enchcontrol/common/core/EnumInputClass",
            config = "enchantmentsControl")
    public static void enchantmentControl(ClassEditor editor) {
        editor.methodsNamed("pathcMCLocale")
                .replaceBody(code -> code.aload(1)
                        .invokeStatic(MOD_HOOKS, "enchantmentControlLocale", Descriptor.method(Descriptor.BOOLEAN,
                                        "org/objectweb/asm/tree/ClassNode"))
                        .ireturn());
    }

    /**
     * Ender Utilities counts scroll steps in units of 120, the step size LWJGL 2 reported on Windows. Each wheel delta
     * becomes a signed step of 120.
     */
    @PatchModule(id = "cleanroom:enderutilities", classes = "fi/dy/masa/enderutilities/event/InputEventHandler",
            config = "enderUtilities")
    public static void enderUtilities(ClassEditor editor) {
        editor.methodsNamed("onMouseEvent")
                .on(InstructionMatch.callNamed("net/minecraftforge/client/event/MouseEvent", "getDwheel"))
                .insertAfter(code -> code
                        .invokeStatic("java/lang/Integer", "signum", Descriptor.method(Descriptor.INT, Descriptor.INT))
                        .bipush(120)
                        .instruction(Op.IMUL));
    }

    /**
     * Forge Multipart hands internal names to {@code Type.getType}, which ASM 9 rejects. Those calls go through
     * {@link ModHooks#getType}, which falls back to {@code Type.getObjectType}.
     */
    @PatchModule(id = "cleanroom:forgemultipart", classes = "codechicken/multipart/asm/ASMMixinCompiler$",
            config = "forgeMultipart")
    public static void forgeMultipartCompiler(ClassEditor editor) {
        final String getType = "(Ljava/lang/String;)Lorg/objectweb/asm/Type;";
        editor.methodsNamed("staticTransform$1")
                .on(InstructionMatch.call(null, "org/objectweb/asm/Type", "getType", getType, null))
                .redirectToStatic(MOD_HOOKS, "getType", getType);
    }

    /**
     * The {@link #forgeMultipartCompiler} patch, for Forge Multipart's {@code StackAnalyser}.
     */
    @PatchModule(id = "cleanroom:forgemultipart_stack_analyser", classes = "codechicken/multipart/asm/StackAnalyser",
            config = "forgeMultipart")
    public static void forgeMultipartStackAnalyser(ClassEditor editor) {
        final String getType = "(Ljava/lang/String;)Lorg/objectweb/asm/Type;";
        editor.methodsNamed("visitInsn")
                .on(InstructionMatch.call(null, "org/objectweb/asm/Type", "getType", getType, null))
                .redirectToStatic(MOD_HOOKS, "getType", getType);
    }

    /**
     * FTB Quests lists the items each quest's filter accepts when a world sends its quests. Item Filters makes every
     * stack in the game for each filter, so the filters of one refresh share the stacks.
     */
    @PatchModule(id = "cleanroom:ftbquests", classes = "com/feed_the_beast/ftbquests/integration/jei/QuestRegistry",
            config = "ftbQuests")
    public static void ftbQuests(ClassEditor editor) {
        editor.methodsNamed("refresh")
                .atEntry(code -> code.invokeStatic(MOD_HOOKS, "itemFiltersShare", "()V"))
                .beforeReturns(code -> code.invokeStatic(MOD_HOOKS, "itemFiltersForget", "()V"));
    }

    @PatchModule(id = "cleanroom:itemfilters", classes = "com/latmod/mods/itemfilters/filters/FilterBase",
            config = "ftbQuests")
    public static void itemFilters(ClassEditor editor) {
        String list = "net/minecraft/util/NonNullList";
        editor.methodsNamed("getValidItems")
                .on(InstructionMatch.staticCall(list, Mapping.name("create", "func_191196_a"), Descriptor.method(list)))
                .redirectToStatic(MOD_HOOKS, "itemFiltersStacks", Descriptor.method(list));
        editor.methodsNamed("getValidItems")
                .on(InstructionMatch.virtualCall("net/minecraft/util/registry/RegistryNamespaced", "iterator",
                        "()Ljava/util/Iterator;"))
                .replaceWith(code -> code.pop()
                        .invokeStatic("java/util/Collections", "emptyIterator", "()Ljava/util/Iterator;"));
    }

    /**
     * Future MC stores a flag in {@code EntityLivingBase.travel}'s local 21 under SRG names, where Forge's build keeps
     * it. Cleanroom's build keeps it in local 9 under any names.
     * <p>
     * The slot is {@code isObfuscated ? 21 : 9}, so the {@code bipush} right after the {@code ifeq} becomes 9.
     */
    @PatchModule(id = "cleanroom:futuremc", classes = "thedarkcolour/futuremc/asm/CoreTransformer", config = "futureMC")
    public static void futureMC(ClassEditor editor) {
        editor.methodsNamed("patchEntityLivingBase")
                .after(InstructionMatch.opcode(Op.IFEQ))
                .next(InstructionMatch.opcode(Op.BIPUSH))
                .once()
                .replaceWithInt(9);
    }

    /**
     * GroovyScript's script reload writes the ore dictionary while the game runs, which {@code OreDictionary} refuses.
     * Its {@code ore_dict} writes go through hooks that let them pass.
     */
    @PatchModule(id = "cleanroom:groovyscript", classes = "com/cleanroommc/groovyscript/compat/vanilla/OreDict")
    public static void groovyScript(ClassEditor editor) {
        editor.allMethods()
                .on(InstructionMatch.callNamed("net/minecraftforge/oredict/OreDictionary", "registerOre"))
                .replaceWith((call, code) -> code.invokeStatic(MOD_HOOKS, "groovyScriptRegisterOre",
                        Objects.requireNonNull(call.memberDescriptor())))
                .on(InstructionMatch.callNamed("java/util/List", "removeIf"))
                .replaceWith((call, code) -> code.invokeStatic(MOD_HOOKS, "groovyScriptRemoveOres",
                        Descriptor.prependParameter(Objects.requireNonNull(call.memberDescriptor()),
                                Objects.requireNonNull(call.owner()))));
    }

    /**
     * Hwyla sorts its plugins with a comparator that puts any of its own plugins first, even when both sides are its
     * own. That breaks the comparator contract, so the sort throws for some orders of its identity-hashed plugin map.
     * The comparator becomes {@link ModHooks#hwylaPluginOrder}.
     */
    @PatchModule(id = "cleanroom:hwyla", classes = "mcp/mobius/waila/proxy/ProxyCommon", config = "hwyla")
    public static void hwyla(ClassEditor editor) {
        final String entry = "java/util/Map$Entry";
        editor.methodsNamed("lambda$loadComplete$0")
                .delegateToStatic(MOD_HOOKS, "hwylaPluginOrder", Descriptor.method(Descriptor.INT, entry, entry));
    }

    /**
     * LagGoggles' {@code Initializer} retargets calls by changing their opcode and descriptor but not
     * {@code MethodInsnNode.itf}, so a call moved onto an interface fails verification. After it writes the descriptor,
     * {@code itf} is set from the new opcode in local 6. Local 10 holds the {@code MethodInsnNode}.
     */
    @PatchModule(id = "cleanroom:laggoggles", classes = "com/github/terminatornl/laggoggles/tickcentral/Initializer",
            config = "lagGoggles")
    public static void lagGoggles(ClassEditor editor) {
        final String methodInsnNode = "org/objectweb/asm/tree/MethodInsnNode";
        editor.methods(method -> method.name().equals("convertTargetInstruction")
                && Descriptor.parameterCount(method.descriptor()) == 8)
                .on(InstructionMatch.instanceFieldWrite(methodInsnNode, "desc", Descriptor.STRING))
                .insertAfter(code -> code.aload(10)
                        .iload(6)
                        .invokeStatic(MOD_HOOKS, "isInterface", Descriptor.method(Descriptor.BOOLEAN, Descriptor.INT))
                        .putField(methodInsnNode, "itf", Descriptor.BOOLEAN));
    }

    /**
     * LibrarianLib calls Gson's {@code $Gson$Types}, which Gson 2.12 renamed {@code GsonTypes}. The methods it calls,
     * {@code resolve} and the reflected {@code getGenericSupertype}, kept their signatures.
     */
    @PatchModule(id = "cleanroom:librarianlib",
            classes = {
                    "com/teamwizardry/librarianlib/features/saving/FieldType",
                    "com/teamwizardry/librarianlib/features/saving/FieldTypeKt"
            },
            config = "librarianLib")
    public static void librarianLib(ClassEditor editor) {
        final String oldTypes = "com/google/gson/internal/$Gson$Types";
        final String newTypes = "com/google/gson/internal/GsonTypes";
        editor.allMethods()
                .on(InstructionMatch.callOn(oldTypes))
                .replaceWith((invoke, code) -> code.invokeStatic(newTypes, invoke.memberName(),
                        invoke.memberDescriptor()))
                .on(InstructionMatch.classConstant(oldTypes))
                .replaceWithConstant(Descriptor.classConstant(newTypes));
    }

    /**
     * Lockdown reads the main menu's buttons by index, counting a Realms button that Cleanroom's menu does not have.
     * Its reads go through {@link ModClientHooks#lockdownButton}.
     */
    @PatchModule(id = "cleanroom:lockdown", classes = "adubbz/lockdown/gui/GuiMainMenuTweaked", config = "lockdown")
    public static void lockdown(ClassEditor editor) {
        editor.methodsNamed(Mapping.name("initGui", "func_73866_w_"))
                .on(InstructionMatch.callNamed("java/util/List", "get"))
                .redirectToStatic(CLIENT_HOOKS, "lockdownButton", Descriptor.method(Descriptor.OBJECT, "java/util/List",
                                Descriptor.INT));
    }

    /**
     * Logistics Pipes hashes the {@code Textifier} text of the Thermal Dynamics and MCMultipart methods it patches, and
     * exits the game when the hash matches no known version. Its hashes come from ASM 5, so the text is put back in
     * that form before hashing.
     */
    @PatchModule(id = "cleanroom:logisticspipes", classes = "logisticspipes/asm/util/ASMHelper",
            config = "logisticsPipes")
    public static void logisticsPipes(ClassEditor editor) {
        editor.methodsNamed("getCheckSumForMethod")
                .on(InstructionMatch.callNamed("getContentForMethod"))
                .insertAfter(code -> code.invokeStatic(MOD_HOOKS, "logisticsPipesText", Descriptor.method(
                                Descriptor.STRING, Descriptor.STRING)));
    }

    /**
     * Lootr keeps the loaded chunks in a static {@code WeakHashMap}, which both the client and the server thread of a
     * singleplayer game add to. Two writes at once can link its entries into a loop, and the next write never returns.
     */
    @PatchModule(id = "cleanroom:lootr", classes = "noobanidus/mods/lootr/event/HandleCart", config = "lootr")
    public static void lootr(ClassEditor editor) {
        editor.staticInitializer()
                .on(InstructionMatch.callNamed("java/util/Collections", "newSetFromMap"))
                .insertAfter(code -> code.invokeStatic("java/util/Collections", "synchronizedSet", Descriptor.method(
                                "java/util/Set", "java/util/Set")));
    }

    /**
     * MCEF reports its download progress in a Swing window unless Forge's splash is on, and Swing can't open while AWT
     * is headless. It reports through its {@code ProgressManager} listener instead.
     */
    @PatchModule(id = "cleanroom:mcef", classes = "net/montoyo/mcef/client/ClientProxy", config = "mcef")
    public static void mcef(ClassEditor editor) {
        final String updateFrame = "net/montoyo/mcef/client/UpdateFrame";
        final String listener = "net/montoyo/mcef/utilities/ForgeProgressListener";
        editor.methodsNamed("onInit")
                .on(InstructionMatch.allocation(updateFrame))
                .replaceWith(code -> code.newObject(listener))
                .on(InstructionMatch.callNamed(updateFrame, Descriptor.INIT))
                .replaceWith(code -> code.invokeConstructor(listener, Descriptor.VOID_METHOD));
    }

    /**
     * More Sound Config asks OpenAL for {@code ALC_enumerate_all_EXT}, which LWJGL 3 does not find under that spelling.
     */
    @PatchModule(id = "cleanroom:moresoundconfig", classes = "ichttt/mods/moresoundconfig/SoundDevices",
            config = "moreSoundConfig")
    public static void moreSoundConfig(ClassEditor editor) {
        editor.methodsNamed("reloadDeviceList0")
                .replaceStringConstant("ALC_enumerate_all_EXT", "ALC_ENUMERATE_ALL_EXT");
    }

    /**
     * OpenComputers compiles a pattern for each of its models against every baked model in the game. Each pattern
     * starts with OpenComputers' own namespace, so models of other mods are passed over first, and the pattern
     * then only checks how the name starts.
     */
    @PatchModule(id = "cleanroom:opencomputers", classes = OPEN_COMPUTERS_MODELS, config = "openComputers")
    public static void openComputers(ClassEditor editor) {
        String location = "net/minecraft/client/renderer/block/model/ModelResourceLocation";
        // The parameter is a Tuple2 of Cleanroom's Scala 2.11 or of a mod's own
        editor.methods(method -> method.name().equals("apply") && method.descriptor().endsWith("/Tuple2;)V"))
                .guardEntry(code -> code.pushConstant("opencomputers")
                                .aload(0)
                                .getField(OPEN_COMPUTERS_MODELS, "x2$2", location)
                                .invokeVirtual(location, Mapping.name("getNamespace", "func_110624_b"),
                                        Descriptor.method("java/lang/String"))
                                .invokeVirtual("java/lang/String", "equals", "(Ljava/lang/Object;)Z"),
                        Op.IFNE, code -> code.returnVoid())
                .on(InstructionMatch.virtualCall("java/lang/String", "matches", "(Ljava/lang/String;)Z"))
                .redirectToStatic(MOD_HOOKS, "openComputersModel", "(Ljava/lang/String;Ljava/lang/String;)Z");
    }

    /**
     * Patchouli takes any path that exists for a book folder, so a stray file in the books folder stops its scan. Its
     * {@code Files.exists} check becomes {@code Files.isDirectory}.
     */
    @PatchModule(id = "cleanroom:patchouli", classes = "vazkii/patchouli/common/book/BookRegistry",
            config = "patchouli")
    public static void patchouli(ClassEditor editor) {
        editor.methodsNamed("lambda$null$0")
                .on(InstructionMatch.callNamed("java/nio/file/Files", "exists"))
                .replaceWith((insn, code) -> code.invokeStatic("java/nio/file/Files", "isDirectory",
                        Objects.requireNonNull(insn.memberDescriptor())));
    }

    /**
     * ProjectRed takes {@code BlockRedstoneWire.canProvidePower} as the class's first declared field, which it is not
     * in Cleanroom's build. It looks the field up by name instead.
     */
    @PatchModule(id = "cleanroom:projectred", classes = "mrtjp/projectred/core/WirePropagator$",
            config = "projectRedCore")
    public static void projectRed(ClassEditor editor) {
        final String field = "java/lang/reflect/Field";
        editor.methodsNamed("liftedTree1$1")
                .replaceBody(code -> code.pushClass("net/minecraft/block/BlockRedstoneWire")
                        .pushConstant(Mapping.name("canProvidePower", "field_150181_a"))
                        .invokeStatic("net/minecraftforge/fml/common/ObfuscationReflectionHelper", "findField",
                                Descriptor.method(field, Descriptor.CLASS, Descriptor.STRING))
                        .dup()
                        .pushInt(1)
                        .invokeVirtual(field, "setAccessible", Descriptor.method(Descriptor.VOID, Descriptor.BOOLEAN))
                        .areturn());
    }

    /**
     * Project Red bakes each gate part in 48 orientations, each a full copy of the part's vertices. Every baked copy
     * shares its UVs and normals with the others, and its positions within itself.
     */
    @PatchModule(id = "cleanroom:projectred_integration", classes = "mrtjp/projectred/integration/ComponentStore$",
            config = "projectRedIntegration")
    public static void projectRedIntegration(ClassEditor editor) {
        editor.methodsNamed("bakeCopy")
                .beforeReturns(code -> code.dup()
                        .invokeStatic(MOD_HOOKS, "projectRedShare", Descriptor.method(Descriptor.VOID,
                                        Descriptor.OBJECT)));
    }

    /**
     * Decocraft's model library computes the vertices of every model node in 16 rotations and keeps them all, millions
     * of vectors in a big pack. Each model drops all but the first rotation once its constructor has measured them.
     */
    @PatchModule(id = "cleanroom:ptrlib", classes = "com/mia/craftstudio/minecraft/CraftStudioModelWrapper",
            config = "ptrLib")
    public static void ptrLib(ClassEditor editor) {
        final String wrapper = "com/mia/craftstudio/minecraft/CraftStudioModelWrapper";
        editor.constructors()
                .beforeReturns(code -> code.loadThis()
                        .getField(wrapper, "nodeCache", wrapper + "$NodeHashCache")
                        .invokeStatic(MOD_HOOKS, "ptrLibTrimVertices", Descriptor.method(Descriptor.VOID,
                                        "java/util/Map")));
    }

    /**
     * RebornCore's {@code OreUtil.remove} empties an ore name by putting a new list into
     * {@code OreDictionary.idToStack} through reflection, where Cleanroom's mirror lists belong. It clears the name's
     * mirror instead, which Labels takes as removing each element.
     */
    @PatchModule(id = "cleanroom:reborncore", classes = "reborncore/common/util/OreUtil", config = "rebornCore")
    public static void rebornCore(ClassEditor editor) {
        final String nonNullList = "net/minecraft/util/NonNullList";
        editor.method("remove", Descriptor.method(Descriptor.VOID, Descriptor.STRING))
                .replaceBody(code -> code.aload(0)
                        .invokeStatic("net/minecraftforge/oredict/OreDictionary", "getOres", Descriptor.method(
                                        nonNullList, Descriptor.STRING))
                        .invokeVirtual(nonNullList, "clear", Descriptor.VOID_METHOD)
                        .returnVoid());
    }

    /**
     * Serene Seasons finds its insertion points in {@code EntityRenderer.addRainParticles} 1 and 2 instructions before
     * {@code canRain}, which holds for Forge's build. Cleanroom's build has a label and a line number in between, so
     * the distances become 3 and 4.
     * <p>
     * Rewrites each {@code iconst_1; isub} to {@code iconst_3; isub} and each {@code iconst_2; isub} to
     * {@code iconst_4; isub}.
     */
    @PatchModule(id = "cleanroom:sereneseasons", classes = "sereneseasons/asm/transformer/EntityRendererTransformer",
            config = "sereneSeasons")
    public static void sereneSeasons(ClassEditor editor) {
        editor.methodsNamed("transformEntityRenderer")
                .sequence(InstructionMatch.opcodes(Op.ICONST_1, Op.ICONST_2), InstructionMatch.opcode(Op.ISUB))
                .replaceBoth((first, code) -> code.pushInt(first.op() == Op.ICONST_1 ? 3 : 4),
                        code -> code.instruction(Op.ISUB));
    }

    /**
     * Simply Hot Springs builds a fastutil map with a load factor of 1. Minecraft's fastutil 7 accepted that, but the
     * fastutil 8 Cleanroom ships throws, so the map gets fastutil's default load factor.
     */
    @PatchModule(id = "cleanroom:simply_hot_springs",
            classes = "connor135246/simplyhotsprings/util/SimplyHotSpringsConfig", config = "simplyHotSprings")
    public static void simplyHotSprings(ClassEditor editor) {
        editor.staticInitializer().on(InstructionMatch.opcode(Op.FCONST_1)).replaceWithConstant(0.75F);
    }

    /**
     * Sounds Extended's {@code MP3Player.stop} suspends its playback thread for good, which Java 20 made throw. Closing
     * the player ends the thread's decode loop instead.
     */
    @PatchModule(id = "cleanroom:soundsextended", classes = "sounds_extended/MP3Player", config = "soundsExtended")
    public static void soundsExtended(ClassEditor editor) {
        final String self = "sounds_extended/MP3Player";
        final String player = "sounds_extended/player/advanced/AdvancedPlayer";
        editor.methodsNamed("stop")
                .atEntry(code -> code.loadThis()
                        .getField(self, "player", player)
                        .ifThen(Op.IFNONNULL, close -> close.loadThis()
                                        .getField(self, "player", player)
                                        .invokeVirtual(player, "close", Descriptor.VOID_METHOD)))
                .on(InstructionMatch.callNamed("java/lang/Thread", "suspend"))
                .replaceWith(CodeEmitter::pop);
    }

    /**
     * Subaquatic reads two numbers off Forge's build of Minecraft that differ in Cleanroom's. Its biome plugin finds
     * the frozen ocean's constructor 16 instructions past its {@code new}, and Cleanroom's build puts a label and a
     * line number in between.
     */
    @PatchModule(id = "cleanroom:subaquatic_biome",
            classes = "git/jbredwards/subaquatic/mod/asm/plugin/vanilla/world/PluginBiome", config = "subaquatic")
    public static void subaquaticBiome(ClassEditor editor) {
        editor.methodsNamed("transform")
                .on(InstructionMatch.opcode(Op.BIPUSH).and(InstructionMatch.intConstant(16)))
                .replaceWith(code -> code.bipush(18));
    }

    /**
     * Subaquatic's entity plugin loads {@code Entity}'s local 71 under SRG names, which is local 26 in Cleanroom's
     * build under any names.
     */
    @PatchModule(id = "cleanroom:subaquatic",
            classes = "git/jbredwards/subaquatic/mod/asm/plugin/vanilla/entity/PluginEntity", config = "subaquatic")
    public static void subaquaticEntity(ClassEditor editor) {
        editor.methodsNamed("transform")
                .on(InstructionMatch.opcode(Op.BIPUSH).and(InstructionMatch.intConstant(71)))
                .replaceWith(code -> code.bipush(26));
    }

    /**
     * SussyPatches finds a setter for {@code Event.phase} as an {@code EventPriority}, which Cleanroom stores as a
     * byte. The lookup goes through {@link CompatibilityHooks#findSetter}, which hands back a converting setter.
     */
    @PatchModule(id = "cleanroom:sussypatches", classes = "dev/tianmi/sussypatches/api/event/RenderItemOverlayEvent")
    public static void sussyPatches(ClassEditor editor) {
        final String lookup = "java/lang/invoke/MethodHandles$Lookup";
        editor.methodsNamed("initPhaseSetter")
                .on(InstructionMatch.callNamed(lookup, "findSetter"))
                .redirectToStatic(COMPATIBILITY_HOOKS, "findSetter", Descriptor.method("java/lang/invoke/MethodHandle",
                                lookup, Descriptor.CLASS, Descriptor.STRING, Descriptor.CLASS));
    }

    /**
     * Thaumcraft derives an item's aspects from the recipes that make it, and asks every recipe in the game for its
     * output to find them, for each item. {@link ModHooks#thaumcraftRecipes} leaves only the recipes that make it.
     */
    @PatchModule(id = "cleanroom:thaumcraft", classes = "thaumcraft/common/lib/crafting/ThaumcraftCraftingManager",
            config = "thaumcraft")
    public static void thaumcraft(ClassEditor editor) {
        String registry = "net/minecraft/util/registry/RegistryNamespaced";
        editor.methodsNamed("generateTagsFromCraftingRecipes")
                .on(InstructionMatch.virtualCall(registry, Mapping.name("getKeys", "func_148742_b"),
                        Descriptor.method("java/util/Set")))
                .replaceWith(code -> code.aload(0)
                        .invokeStatic(MOD_HOOKS, "thaumcraftRecipes", Descriptor.method("java/util/Set", registry,
                                        "net/minecraft/item/ItemStack")));
    }

    /**
     * TombManyGraves listens for {@code ModelBakeEvent} from postInit, after the first bake, so its graves only copy
     * the block below them once resources reload. The listener is registered at the start of preInit instead.
     */
    @PatchModule(id = "cleanroom:tombmanygraves", classes = "com/m4thg33k/tombmanygraves/proxy/ClientProxy",
            config = "tombManyGraves")
    public static void tombManyGraves(ClassEditor editor) {
        final String events = "com/m4thg33k/tombmanygraves/events/ClientEvents";
        final String bus = "net/minecraftforge/fml/common/eventhandler/EventBus";
        editor.methodsNamed("preinit")
                .atEntry(code -> code.getStatic("net/minecraftforge/common/MinecraftForge", "EVENT_BUS",
                        "L" + bus + ";")
                        .newObject(events)
                        .dup()
                        .invokeConstructor(events, Descriptor.VOID_METHOD)
                        .invokeVirtual(bus, "register", Descriptor.method(Descriptor.VOID, Descriptor.OBJECT)));
        // Drops postInit's registration, which would wrap the grave model a second time
        editor.methodsNamed("postinit")
                .after(InstructionMatch.constructorCall(events))
                .next(InstructionMatch.virtualCall(bus, "register", Descriptor.method(Descriptor.VOID,
                                Descriptor.OBJECT)))
                .replaceWith(code -> code.pop().pop());
    }

    /**
     * WanionLib's {@code Util.itemStackHasOres} looks the stack up in {@code OreDictionary.stackToId}, which is empty.
     */
    @PatchModule(id = "cleanroom:wanionlib", classes = "wanion/lib/common/Util")
    public static void wanionLib(ClassEditor editor) {
        editor.methodsNamed("itemStackHasOres")
                .delegateToStatic(MOD_HOOKS, "wanionHasOres", Descriptor.method(Descriptor.BOOLEAN,
                                "net/minecraft/item/ItemStack"));
    }

    /**
     * Water Power builds a private lookup through internals that Java 17 closed. Its own lookup has the access it
     * needs.
     */
    @PatchModule(id = "cleanroom:waterpower", classes = "waterpower/annotations/ClassEngine", config = "waterPower")
    public static void waterPower(ClassEditor editor) {
        final String lookup = "java/lang/invoke/MethodHandles$Lookup";
        editor.methods(m -> m.name().equals("getLookup")
                && Descriptor.returnType(m.descriptor()).equals(Descriptor.type(lookup)))
                .replaceBody(code -> code
                        .invokeStatic("java/lang/invoke/MethodHandles", "lookup", Descriptor.method(lookup))
                        .areturn());
    }

}
