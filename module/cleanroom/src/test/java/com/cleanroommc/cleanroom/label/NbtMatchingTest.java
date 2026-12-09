/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.label;

import com.cleanroommc.cleanroom.strata.StrataFixture;
import com.cleanroommc.cleanroom.strata.merge.Deposit;
import com.cleanroommc.cleanroom.strata.source.Stratum;
import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.cleanroom.util.Namespaced;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.init.Bootstrap;
import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.JsonToNBT;
import net.minecraft.nbt.NBTException;
import net.minecraft.nbt.NBTTagCompound;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class NbtMatchingTest {

    private static final Stratum CODE = Stratum.code("test", false);

    @BeforeAll
    static void bootstrap() {
        Bootstrap.register();
    }

    private static NBTTagCompound tag(String snbt) {
        try {
            return JsonToNBT.getTagFromJson(snbt);
        } catch (NBTException e) {
            throw new AssertionError("Bad SNBT: " + snbt, e);
        }
    }

    private static ItemStack tagged(ItemStack stack, String snbt) {
        ItemStack copy = stack.copy();
        copy.setTagCompound(tag(snbt));
        return copy;
    }

    @Test
    void containsExactExcludingAndUntaggedMatchExpectedTags() {
        NbtTest contains = NbtTest.contains(tag("{a:1,b:{x:2}}"));
        assertThat(contains.test(tag("{a:1,b:{x:2,y:3},c:4}"))).isTrue();
        assertThat(contains.test(tag("{a:1,b:{x:3}}"))).isFalse();
        assertThat(contains.test(null)).isFalse();

        NbtTest exact = NbtTest.exact(tag("{a:1}"));
        assertThat(exact.test(tag("{a:1}"))).isTrue();
        assertThat(exact.test(tag("{a:1,b:2}"))).isFalse();
        assertThat(exact.test(null)).isFalse();

        NbtTest untagged = NbtTest.untagged();
        assertThat(untagged.test(null)).isTrue();
        assertThat(untagged.test(new NBTTagCompound())).isTrue();
        assertThat(untagged.test(tag("{a:1}"))).isFalse();

        NbtTest excluding = NbtTest.excluding(tag("{bad:1}"));
        assertThat(excluding.test(null)).isTrue();
        assertThat(excluding.test(tag("{good:1}"))).isTrue();
        assertThat(excluding.test(tag("{bad:1,good:1}"))).isFalse();

        NbtTest combined = NbtTest.contains(tag("{a:1}")).without(tag("{bad:1}"));
        assertThat(combined.test(tag("{a:1}"))).isTrue();
        assertThat(combined.test(tag("{a:1,bad:1}"))).isFalse();
        assertThat(combined.test(tag("{other:1}"))).isFalse();
    }

    @Test
    void numericEqualityIsExactWithoutLongToDoublePrecisionLoss() {
        NbtTest small = NbtTest.contains(tag("{v:1}"));
        assertThat(small.test(tag("{v:1b}"))).isTrue();
        assertThat(small.test(tag("{v:1s}"))).isTrue();
        assertThat(small.test(tag("{v:1L}"))).isTrue();
        assertThat(small.test(tag("{v:1.0d}"))).isTrue();
        assertThat(small.test(tag("{v:1.0f}"))).isTrue();

        NbtTest tenth = NbtTest.contains(tag("{v:0.1d}"));
        assertThat(tenth.test(tag("{v:0.1f}"))).isTrue();

        // 2^53 + 1 and 2^53 share the same IEEE-754 double, so exact BigDecimal comparison must distinguish them
        long exactA = 9007199254740992L;
        long exactB = 9007199254740993L;
        NbtTest big = NbtTest.contains(tag("{v:" + exactA + "L}"));
        assertThat(big.test(tag("{v:" + exactA + "L}"))).isTrue();
        assertThat(big.test(tag("{v:" + exactB + "L}"))).isFalse();
    }

    @Test
    void everyMetaBoundsSearchBeforeTestSuffix() {
        assertThat(ItemSupport.everyMeta("minecraft:wool:3")).isEqualTo("minecraft:wool");
        assertThat(ItemSupport.everyMeta("minecraft:wool")).isNull();
        // A colon inside an NBT suffix must not fool everyMeta into treating a bare item as having a meta segment
        assertThat(ItemSupport.everyMeta("minecraft:book{k:1}")).isNull();
        assertThat(ItemSupport.everyMeta("minecraft:book={k:1}")).isNull();
        assertThat(ItemSupport.isTested("minecraft:book=untagged")).isTrue();
        assertThat(ItemSupport.isTested("minecraft:book!{bad:1}")).isTrue();
        assertThat(ItemSupport.isTested("minecraft:book:0")).isFalse();
    }

    @Test
    void itemLayoutIndexesExactContainsAndFallbackDispatches() {
        List<Deposit<LabelEntry<ItemStack>>> entries = new ArrayList<>();
        Namespaced exactId = new Identifier("test", "exact_book");
        Namespaced untaggedId = new Identifier("test", "untagged_book");
        entries.add(new Deposit<>(exactId, CODE, LabelEntry.builder(Labels.ITEM)
                        .add(new ItemStack(Items.ENCHANTED_BOOK), NbtTest.exact(tag("{tier:2,kind:\"fire\"}")))
                        .build()));
        entries.add(new Deposit<>(untaggedId, CODE, LabelEntry.builder(Labels.ITEM)
                        .add(new ItemStack(Items.BOOK), NbtTest.untagged())
                        .build()));
        Namespaced namedId = new Identifier("test", "named_sword");
        Namespaced plainId = new Identifier("test", "plain_ingot");
        entries.add(new Deposit<>(namedId, CODE, LabelEntry.builder(Labels.ITEM)
                        .add(new ItemStack(Items.IRON_SWORD, 1, Labels.WILDCARD),
                                NbtTest.contains(tag("{display:{Name:\"Excalibur\"}}")))
                        .build()));
        entries.add(new Deposit<>(plainId, CODE,
                LabelEntry.builder(Labels.ITEM).add(new ItemStack(Items.IRON_INGOT)).build()));
        for (int i = 0; i < 64; i++) {
            entries.add(new Deposit<>(new Identifier("test", "ench_" + i), CODE, LabelEntry.builder(Labels.ITEM)
                            .add(new ItemStack(Items.ENCHANTED_BOOK),
                                    NbtTest.contains(tag("{StoredEnchantment:" + i + ",lvl:1}")))
                            .build()));
        }
        for (String number : List.of("1", "1.0d", "1.5f")) {
            entries.add(new Deposit<>(new Identifier("test", "stick_" + number), CODE,
                    LabelEntry.builder(Labels.ITEM)
                            .add(new ItemStack(Items.STICK), NbtTest.contains(tag("{a:" + number + "}")))
                            .build()));
        }
        LabelIndex<ItemStack> index = StrataFixture.bake(Labels.ITEM.vein(), entries);
        for (String number : List.of("1b", "1", "1.0f", "1.0d")) {
            assertThat(index.of(tagged(new ItemStack(Items.STICK), "{a:" + number + "}"))).containsExactlyInAnyOrder(
                    Labels.ITEM.label("test:stick_1"), Labels.ITEM.label("test:stick_1.0d"));
        }
        assertThat(index.of(tagged(new ItemStack(Items.STICK), "{a:1.5d}"))).containsExactly(
                Labels.ITEM.label("test:stick_1.5f"));

        Label<ItemStack> exact = Labels.ITEM.label(exactId);
        Label<ItemStack> untagged = Labels.ITEM.label(untaggedId);
        Label<ItemStack> ench42 = Labels.ITEM.label("test:ench_42");
        ItemStack book42 = tagged(new ItemStack(Items.ENCHANTED_BOOK), "{StoredEnchantment:42,lvl:1}");
        ItemStack exactBook = tagged(new ItemStack(Items.ENCHANTED_BOOK), "{kind:\"fire\",tier:2}");

        assertThat(index.has(ench42, book42)).isTrue();
        assertThat(index.has(exact, book42)).isFalse();
        assertThat(index.has(exact, exactBook)).isTrue();
        assertThat(index.of(book42)).containsExactly(ench42);
        assertThat(index.has(untagged, new ItemStack(Items.BOOK))).isTrue();
        assertThat(index.has(untagged, tagged(new ItemStack(Items.BOOK), "{note:1}"))).isFalse();
        assertThat(index.tested(untagged).asMap()).hasSize(1);
        assertThat(index.plain(untagged)).isEmpty();
        assertThat(index.hasSpecialNbtTest(ench42)).isFalse();
        assertThat(index.hasSpecialNbtTest(Labels.ITEM.label(namedId))).isTrue();
        assertThat(index.names().get(plainId)).containsExactly("minecraft:iron_ingot:0");
    }

}
