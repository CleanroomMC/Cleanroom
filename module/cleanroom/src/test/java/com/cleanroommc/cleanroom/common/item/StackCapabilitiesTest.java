/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.common.item;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import net.minecraft.init.Bootstrap;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagString;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.common.capabilities.ICapabilityProvider;
import net.minecraftforge.common.capabilities.ICapabilitySerializable;
import net.minecraftforge.event.AttachCapabilitiesEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;

import java.util.concurrent.CountDownLatch;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;

public class StackCapabilitiesTest {

    private static final ResourceLocation COUNTER = new ResourceLocation("test", "counter");

    private final Item plain = new Item();
    private final Listener listener = new Listener();

    @BeforeAll
    static void bootstrap() {
        Bootstrap.register();
    }

    private static boolean has(ItemStack stack) {
        // The providers here answer for any capability
        return stack.hasCapability(null, null);
    }

    private static NBTTagCompound tag(String key, String value) {
        NBTTagCompound tag = new NBTTagCompound();
        tag.setString(key, value);
        return tag;
    }

    private static NBTTagCompound written(ItemStack stack) {
        return stack.writeToNBT(new NBTTagCompound()).getCompoundTag("ForgeCaps");
    }

    @BeforeEach
    void listen() {
        MinecraftForge.EVENT_BUS.register(listener);
    }

    @AfterEach
    void stopListening() {
        MinecraftForge.EVENT_BUS.unregister(listener);
    }

    @Test
    void aTagInitCapabilitiesWritesIsThereFromTheStart() {
        for (Item item : new Item[] { new Charged(), new Inherits() }) {
            ItemStack stack = new ItemStack(item);
            assertThat(stack.getTagCompound()).isEqualTo(tag("charge", "full"));
            assertThat(ItemStack.areItemStackTagsEqual(stack, new ItemStack(item))).isTrue();

            stack.getTagCompound().setString("charge", "empty");
            ItemStack copy = stack.copy();
            assertThat(copy.getTagCompound()).isEqualTo(tag("charge", "empty"));
            assertThat(has(copy)).isTrue();
            assertThat(copy.getTagCompound()).isEqualTo(tag("charge", "empty"));
        }
    }

    @Test
    void otherItemsBuildOnTheFirstRead() {
        listener.watch(plain, _ -> { });
        ItemStack stack = new ItemStack(plain, 3, 0, tag("test:counter", "kept"));
        ItemStack copy = stack.copy();
        assertThat(written(copy)).isEqualTo(tag("test:counter", "kept"));
        assertThat(listener.built).isZero();

        assertThat(has(copy)).isTrue();
        assertThat(has(copy)).isTrue();
        assertThat(listener.built).isOne();
        assertThat(has(stack)).isTrue();
        assertThat(listener.built).isEqualTo(2);
    }

    @Test
    void dataNoProviderClaimsOutlivesTheBuild() {
        ItemStack bare = new ItemStack(plain, 1, 0, tag("gone:mod", "data"));
        assertThat(has(bare)).isFalse();
        assertThat(written(bare)).isEqualTo(tag("gone:mod", "data"));
        assertThat(written(bare.copy())).isEqualTo(tag("gone:mod", "data"));

        listener.watch(plain, _ -> { });
        NBTTagCompound given = tag("gone:mod", "data");
        given.setString("test:counter", "old");
        ItemStack provided = new ItemStack(plain, 1, 0, given);
        assertThat(has(provided)).isTrue();
        assertThat(listener.last.value).isEqualTo("old");
        listener.last.value = "new";
        NBTTagCompound expected = tag("gone:mod", "data");
        expected.setString("test:counter", "new");
        assertThat(written(provided)).isEqualTo(expected);

        ItemStack copy = provided.copy();
        assertThat(has(copy)).isTrue();
        assertThat(listener.last.value).isEqualTo("new");
        assertThat(written(copy)).isEqualTo(expected);
        // The written tag is a copy, so a caller can't reach the stack's data through it
        written(copy).setString("gone:mod", "changed");
        assertThat(written(copy)).isEqualTo(expected);

        assertThat(written(new ItemStack(new Charged(), 1, 0, tag("gone:mod",
                                "data"))).getString("gone:mod")).isEqualTo("data");
    }

    @Test
    @Timeout(20)
    void aSecondThreadWaitsForTheBuild() throws InterruptedException {
        CountDownLatch building = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        listener.watch(plain, _ -> {
            building.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        });
        ItemStack stack = new ItemStack(plain);
        boolean[] found = new boolean[2];
        Thread first = Thread.ofPlatform().start(() -> found[0] = has(stack));
        building.await();
        Thread second = Thread.ofPlatform().start(() -> found[1] = has(stack));
        while (second.getState() != Thread.State.BLOCKED && second.isAlive()) {
            Thread.onSpinWait();
        }
        release.countDown();
        first.join();
        second.join();
        assertThat(found).containsOnly(true);
        assertThat(listener.built).isOne();
    }

    @Test
    void aListenerThatAsksTheStackFindsNothingYet() {
        boolean[] inside = { true };
        listener.watch(plain, stack -> inside[0] = has(stack));
        ItemStack stack = new ItemStack(plain);
        assertThat(has(stack)).isTrue();
        assertThat(inside[0]).isFalse();
        assertThat(listener.built).isOne();
    }

    private static class Charged extends Item {

        @Override
        public ICapabilityProvider initCapabilities(ItemStack stack, @Nullable NBTTagCompound nbt) {
            if (!stack.hasTagCompound()) {
                stack.setTagCompound(tag("charge", "full"));
            }
            return new Text();
        }

    }

    private static final class Inherits extends Charged { }

    private static final class Text implements ICapabilitySerializable<NBTTagString> {

        private String value = "";

        @Override
        public boolean hasCapability(Capability<?> capability, @Nullable EnumFacing facing) {
            return true;
        }

        @Override
        public <T> @Nullable T getCapability(Capability<T> capability, @Nullable EnumFacing facing) {
            return null;
        }

        @Override
        public NBTTagString serializeNBT() {
            return new NBTTagString(value);
        }

        @Override
        public void deserializeNBT(NBTTagString nbt) {
            value = nbt.getString();
        }

    }

    public static final class Listener {

        private @Nullable Item watched;
        private Consumer<ItemStack> during = _ -> { };
        private int built;
        private Text last = new Text();

        @SubscribeEvent
        public void attach(AttachCapabilitiesEvent<ItemStack> event) {
            if (event.getObject().getItem() == watched) {
                built++;
                during.accept(event.getObject());
                last = new Text();
                event.addCapability(COUNTER, last);
            }
        }

        void watch(Item item, Consumer<ItemStack> during) {
            watched = item;
            this.during = during;
        }

    }

}
