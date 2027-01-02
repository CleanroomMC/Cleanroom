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

import com.cleanroommc.cleanroom.marshal.Marshals;
import com.cleanroommc.cleanroom.strata.source.StratumProvider;
import com.cleanroommc.cleanroom.strata.sync.SyncSchema;
import com.cleanroommc.cleanroom.util.Identifier;

import org.junit.jupiter.api.Test;

import net.minecraftforge.fml.relauncher.Side;

import java.util.List;

import static com.cleanroommc.cleanroom.strata.StrataFixture.VALUE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

class StrataRegistryTest {

    private static final StratumProvider NOTHING = () -> List::of;
    private static final Basin OTHER = new Basin("other", "other", Side.SERVER, NOTHING);

    private static Vein.Builder<String, String, String> category(String name) {
        return Vein.server(name, VALUE).merge(_ -> "").empty("");
    }

    private static Vein.Builder<String, String, String> clientCategory(String name) {
        return Vein.client(name, VALUE).merge(_ -> "").empty("");
    }

    private static Vein<?, String> synced(String name) {
        return category(name).sync(SyncSchema.version(1, Marshals.TEXT).whole()).build();
    }

    private static StrataRegistry frozen(Vein<?, ?>... veins) {
        StrataRegistry registry = new StrataRegistry().open();
        registry.register("test", veins);
        registry.freeze();
        return registry;
    }

    @Test
    void theFreezeRefusesBrokenGraphs() {
        Vein<?, String> client = clientCategory("client").build();
        assertThatIllegalStateException()
                .isThrownBy(() -> frozen(category("worldgen").build(), category("worldgen/biome").build()))
                .withMessageContaining("overlap");
        assertThatIllegalStateException()
                .isThrownBy(() -> frozen(category("a").after(category("gone").build()).build()))
                .withMessageContaining("not registered");
        assertThatIllegalStateException()
                .isThrownBy(() -> frozen(category("a").basin(OTHER).build()))
                .withMessageContaining("basin 'other'");
        assertThatIllegalStateException()
                .isThrownBy(() -> frozen(client, category("a").before(client).build()))
                .withMessageContaining("other side");
        assertThatIllegalStateException()
                .isThrownBy(() -> frozen(category("a").afterIfPresent("data/b").build(),
                        category("b").afterIfPresent("data/a").build()))
                .withMessageContaining("data/a -> data/b -> data/a");

        StrataRegistry stray = new StrataRegistry().open();
        stray.register("owner", category("a").build());
        stray.contribute("stray", category("a").build(), _ -> { });
        assertThatIllegalStateException()
                .isThrownBy(stray::freeze)
                .withMessageContaining("'stray'")
                .withMessageContaining("'owner'");
    }

    @Test
    void jsonCategoriesPrepareAfterWhatConditionsRead() {
        Vein<?, String> base = category("base").build();
        Vein<?, String> kind = category("kind").after(base).build();
        Vein<?, String> recipes = category("recipes").build();
        Vein<?, String> client = clientCategory("client").build();
        Vein<?, String> functions = Vein.server("functions", Decoder.text(".mcfunction", lines -> lines))
                .merge(_ -> "")
                .empty("")
                .build();
        StrataRegistry registry = new StrataRegistry().open();
        registry.register("test", recipes, functions, client, kind, base);
        registry.conditions().register(Identifier.parse("test:kind"), (_, _) -> true, kind);
        registry.freeze();

        assertThat(registry.dependencies(recipes)).containsExactly(kind);
        // What the condition's own category reads would close a cycle
        assertThat(registry.dependencies(base)).isEmpty();
        assertThat(registry.dependencies(functions)).isEmpty();
        assertThat(registry.dependencies(client)).isEmpty();
    }

    @Test
    void syncOrderDependsOnTheCategoriesAlone() {
        Vein<?, String> recipes = synced("recipes");
        Vein<?, String> zinc = category("zinc")
                .before(recipes)
                .sync(SyncSchema.version(1, Marshals.TEXT).whole())
                .build();
        List<Vein<?, ?>> veins = List.of(recipes, synced("b"), zinc, synced("a"), category("plain").build());
        for (List<Vein<?, ?>> order : List.of(veins, veins.reversed())) {
            List<String> keys = List.copyOf(frozen(order.toArray(Vein<?, ?>[]::new)).synced().keySet());
            assertThat(keys).isEqualTo(List.copyOf(frozen(veins.toArray(Vein<?, ?>[]::new)).synced().keySet()));
            assertThat(keys).containsExactlyInAnyOrder("data/a", "data/b", "data/recipes", "data/zinc");
            assertThat(keys.indexOf("data/zinc")).isLessThan(keys.indexOf("data/recipes"));
        }
    }

}
