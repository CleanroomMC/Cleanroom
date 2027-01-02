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
import com.cleanroommc.cleanroom.boot.transform.CodeEmitter;
import com.cleanroommc.cleanroom.boot.transform.Descriptor;
import com.cleanroommc.cleanroom.boot.transform.InstructionMatch;
import com.cleanroommc.cleanroom.boot.util.Boot;

import java.util.Collections;

/**
 * Ender IO's alloy smelter files every recipe under each order of each item its inputs accept, in a three level tree of
 * hash maps and lists. Ore dictionary inputs multiply that into millions of nodes. {@code TriItemLookup} keeps its
 * methods and answers them from a {@link RecipeInputIndex} instead.
 * <p>
 * Splitting an alloy recipe into its combinations of inputs checks each against every combination kept so far.
 * {@code AlloyRecipeManager} checks through {@link ModHooks#enderIOSeen}, which compares only combinations of the
 * same items.
 */
@Boot
@PatchModule(classes = EnderIOModule.TARGET, config = "enderIO")
public final class EnderIOModule extends CompatibilityTransformer {

    static final String TARGET = "crazypants/enderio/base/recipe/lookup/TriItemLookup";
    static final String ALLOYS = "crazypants/enderio/base/recipe/alloysmelter/AlloyRecipeManager";

    private static final String OWNER = TARGET;
    private static final String INDEX = "com/cleanroommc/cleanroom/compatibility/RecipeInputIndex";
    private static final String ITEM = "net/minecraft/item/Item";
    private static final String LIST = "com/enderio/core/common/util/NNList";
    private static final String ITERATOR = "com/enderio/core/common/util/NNList$NNIterator";
    private static final String COLLECTION = "java/util/Collection";
    private static final String ADD = Descriptor.method(Descriptor.VOID, Descriptor.OBJECT, Descriptor.OBJECT,
            Descriptor.OBJECT, Descriptor.OBJECT);
    private static final String GET = Descriptor.method("java/util/List", Descriptor.OBJECT, Descriptor.OBJECT,
            Descriptor.OBJECT);
    private static final String FIELD = "cleanroom$index";

    public EnderIOModule() {
        super("cleanroom:enderio", TARGET, ALLOYS);
    }

    private static void keys(CodeEmitter code, int slot, int keys) {
        for (int i = 0; i < 3; i++) {
            if (i < keys) {
                code.aload(slot + i);
            } else {
                code.pushNull();
            }
        }
    }

    @Override
    public void transform(ClassTarget target, ClassEditor editor) {
        if (ALLOYS.equals(target.name())) {
            editor.methodsNamed("addDedupedRecipe")
                    .on(InstructionMatch.callNamed(LIST, "contains"))
                    .redirectToStatic(MOD_HOOKS, "enderIOSeen", Descriptor.method(Descriptor.BOOLEAN, "java/util/List",
                                    Descriptor.OBJECT));
            return;
        }
        editor.removeField("root");
        editor.removeMethods(m -> switch (m.name()) {
            case Descriptor.INIT, "addRecipe", "getRecipes" -> true;
            case "iterator" -> Descriptor.returnType(m.descriptor()).equals(Descriptor.type(ITERATOR));
            default -> false;
        });
        editor.addField(FIELD, INDEX, Access.PRIVATE | Access.FINAL);
        editor.addMethod(Descriptor.INIT, Descriptor.VOID_METHOD, Access.PUBLIC,
                code -> code
                        .loadThis()
                        .invokeConstructor(Descriptor.OBJECT, Descriptor.VOID_METHOD)
                        .loadThis()
                        .invokeStatic(MOD_HOOKS, "enderIORecipeIndex", Descriptor.method(INDEX))
                        .putField(OWNER, FIELD, INDEX)
                        .returnVoid());
        for (int count = 1; count <= 3; count++) {
            int keys = count;
            String[] items = Collections.nCopies(keys, ITEM).toArray(String[]::new);
            String add = Descriptor.prependParameter(Descriptor.method(Descriptor.VOID, items), Descriptor.OBJECT);
            editor.addMethod("addRecipe", add, Access.PUBLIC, code -> {
                code.loadThis().getField(OWNER, FIELD, INDEX).aload(1);
                keys(code, 2, keys);
                code.invokeVirtual(INDEX, "add", ADD).returnVoid();
            });
            editor.addMethod("getRecipes", Descriptor.method(LIST, items), Access.PUBLIC, code -> {
                code.newObject(LIST).dup().loadThis().getField(OWNER, FIELD, INDEX);
                keys(code, 1, keys);
                code.invokeVirtual(INDEX, "get", GET)
                        .invokeConstructor(LIST, Descriptor.method(Descriptor.VOID, COLLECTION))
                        .areturn();
            });
        }
        editor.addMethod("iterator", Descriptor.method(ITERATOR), Access.PUBLIC,
                code -> code
                        .newObject(LIST)
                        .dup()
                        .loadThis()
                        .getField(OWNER, FIELD, INDEX)
                        .invokeVirtual(INDEX, "all", Descriptor.method("java/util/List"))
                        .invokeConstructor(LIST, Descriptor.method(Descriptor.VOID, COLLECTION))
                        .invokeVirtual(LIST, "iterator", Descriptor.method(ITERATOR))
                        .areturn());
    }

}
