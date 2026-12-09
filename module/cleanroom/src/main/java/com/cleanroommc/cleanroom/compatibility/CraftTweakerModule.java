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
import com.cleanroommc.cleanroom.boot.transform.ClassTarget;
import com.cleanroommc.cleanroom.boot.transform.Descriptor;
import com.cleanroommc.cleanroom.boot.transform.InstructionMatch;
import com.cleanroommc.cleanroom.boot.util.Boot;

/**
 * CraftTweaker names an unnamed recipe by hashing its script text. Tags in that text can hold {@code game.localize}
 * results, which differ between a dedicated server and each client language, so the client never finds the server's
 * recipe id. The text is hashed without its {@code .withTag(...)} parts, and CraftTweaker's collision step still
 * separates recipes that differ only by tags, in script order on both sides.
 * <p>
 * CraftTweaker's shaped and shapeless recipes also describe their grids to the crafting index. Their ingredient lists
 * convert ore entries to {@code OreIngredient}, plain stacks to stack ingredients and anything else to an ingredient
 * the index reads as any stack, so the lists cover every grid CraftTweaker's own matching accepts.
 */
@Boot
@PatchModule(classes = CraftTweakerModule.TARGET, config = "craftTweaker")
public final class CraftTweakerModule extends CompatibilityTransformer {

    static final String TARGET = "crafttweaker/mc1120/recipes/MCRecipeManager$ActionBaseAddRecipe";
    private static final String SHAPED = "crafttweaker/mc1120/recipes/MCRecipeShaped";
    private static final String SHAPELESS = "crafttweaker/mc1120/recipes/MCRecipeShapeless";
    private static final String BASE = "crafttweaker/mc1120/recipes/MCRecipeBase";
    private static final String NON_NULL_LIST = "net/minecraft/util/NonNullList";
    private static final String SHAPED_RECIPE = "net/minecraftforge/common/crafting/IShapedRecipe";
    private static final String PATTERN_RECIPE = "com/cleanroommc/cleanroom/common/crafting/PatternRecipe";
    private static final String PATTERN = "com/cleanroommc/cleanroom/common/crafting/CraftingPattern";
    private static final String SHAPELESS_PATTERN = "com/cleanroommc/cleanroom/common/crafting/CraftingPattern$Shapeless";
    private static final String TEXT = Descriptor.method(Descriptor.STRING, Descriptor.STRING);

    public CraftTweakerModule() {
        super("cleanroom:crafttweaker", TARGET, SHAPED, SHAPELESS);
    }

    @Override
    public void transform(ClassTarget target, ClassEditor editor) {
        if (TARGET.equals(target.name())) {
            editor.methodsNamed("calculateName")
                    .on(InstructionMatch.callNamed("toCommandString"))
                    .insertAfter(code -> code.invokeStatic(MOD_HOOKS, "withoutTags", TEXT));
            return;
        }
        boolean shaped = SHAPED.equals(target.name());
        editor.addInterface(PATTERN_RECIPE).addMethod("pattern", Descriptor.method(PATTERN), Access.PUBLIC, code -> {
            if (shaped) {
                code.loadThis()
                        .loadThis()
                        .getField(SHAPED, "isMirrored", Descriptor.BOOLEAN)
                        .invokeStatic(MOD_HOOKS, "craftTweakerPattern", Descriptor.method(PATTERN, SHAPED_RECIPE,
                                        Descriptor.BOOLEAN));
            } else {
                code.newObject(SHAPELESS_PATTERN)
                        .dup()
                        .loadThis()
                        .getField(BASE, "ingredientList", NON_NULL_LIST)
                        .invokeConstructor(SHAPELESS_PATTERN, Descriptor.method(Descriptor.VOID, "java/util/List"));
            }
            code.areturn();
        });
    }

}
