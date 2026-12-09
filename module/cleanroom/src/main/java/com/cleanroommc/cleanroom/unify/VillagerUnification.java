/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.unify;

import com.cleanroommc.cleanroom.compatibility.unify.ModUnification;

import org.jspecify.annotations.Nullable;

import net.minecraft.entity.passive.EntityVillager;
import net.minecraft.item.ItemStack;
import net.minecraft.village.MerchantRecipe;
import net.minecraft.village.MerchantRecipeList;
import net.minecraft.world.World;
import net.minecraftforge.fml.common.registry.ForgeRegistries;
import net.minecraftforge.fml.common.registry.VillagerRegistry;

import java.util.List;
import java.util.function.BiPredicate;
import java.util.function.UnaryOperator;

/**
 * Unifies villager trades of vanilla and of the mods whose handlers live in {@link ModUnification}. Trade templates start again from
 * their originals on every change, and a stack another mod put into one becomes its original. Offers a villager already rolled are unified whenever a player opens them, so a
 * villager saved with an old main element trades the new one, but one saved while unification was on keeps what it
 * was given once unification is off.
 * <p>
 * A stack with a tag stays as it is, because the tag can hold anything, such as enchantments or a custom name, that
 * the main element would drop.
 */
public final class VillagerUnification {

    private static final OriginalSnapshot ORIGINALS = new OriginalSnapshot();

    private VillagerUnification() { }

    /**
     * {@code EntityVillager.getRecipes}, on the server before Forge copies the offers for its event.
     */
    public static void offers(World world, @Nullable MerchantRecipeList offers) {
        if (world.isRemote || offers == null) {
            return;
        }
        Unification unification = Unification.live();
        if (unification.rules().integration("villager") && !unification.unified().isEmpty()) {
            offers(offers, unification);
        }
    }

    /**
     * Keeps each offer's uses, maximum uses and experience, because only its stacks change.
     */
    static void offers(MerchantRecipeList offers, Unification unification) {
        for (MerchantRecipe offer : offers) {
            offer.setItemToBuy(trade(unification, offer.getItemToBuy()));
            offer.setSecondItemToBuy(trade(unification, offer.getSecondItemToBuy()));
            offer.setItemToSell(trade(unification, offer.getItemToSell()));
        }
    }

    /**
     * @param unification null to put the originals back
     */
    static void templates(@Nullable Unification unification) {
        templates(ForgeRegistries.VILLAGER_PROFESSIONS, unification);
    }

    static void templates(Iterable<VillagerRegistry.VillagerProfession> professions,
            @Nullable Unification unification) {
        if (unification == null && ORIGINALS.isEmpty()) {
            return;
        }
        Trades trades = new Trades(unification);
        for (VillagerRegistry.VillagerProfession profession : professions) {
            for (VillagerRegistry.VillagerCareer career : profession.getCareers()) {
                for (List<EntityVillager.ITradeList> level : career.getTradeLevels()) {
                    // Code that reaches into a career can leave a level null
                    if (level != null) {
                        level.forEach(trades::unify);
                    }
                }
            }
        }
        ORIGINALS.settle();
    }

    private static @Nullable ItemStack trade(Unification unification, @Nullable ItemStack stack) {
        return stack == null ? null : unification.main(stack);
    }

    /**
     * One pass over the trades with one unification.
     */
    public static final class Trades {

        private final @Nullable Unification unification;
        private final BiPredicate<EntityVillager.ITradeList, Trades> modTrades = ModUnification.tradeHandler();

        Trades(@Nullable Unification unification) {
            this.unification = unification;
        }

        /**
         * The main element in place of {@code original}, or {@code original} without unification.
         */
        public @Nullable ItemStack main(@Nullable ItemStack original) {
            return unification == null ? original : trade(unification, original);
        }

        /**
         * Sets a field to what {@code main} makes of its original.
         */
        @SuppressWarnings("unchecked")
        public <T> void swap(Object holder, String field, UnaryOperator<@Nullable T> main) {
            T current = (T) MachineRecipes.get(holder, field);
            T next = ORIGINALS.swap(current, main);
            if (next != current) {
                MachineRecipes.set(holder, field, next);
            }
        }

        void unify(EntityVillager.ITradeList trade) {
            switch (trade) {
                case EntityVillager.ItemAndEmeraldToItem swap -> {
                    swap.buyingItemStack = ORIGINALS.swap(swap.buyingItemStack, this::main);
                    swap.sellingItemstack = ORIGINALS.swap(swap.sellingItemstack, this::main);
                }
                case EntityVillager.ListItemForEmeralds sale ->
                        sale.itemToBuy = ORIGINALS.swap(sale.itemToBuy, this::main);
                default -> modTrades.test(trade, this);
            }
        }

    }

}
