/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.label.legacy;

import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.cleanroom.util.Namespaced;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class OreNamesMappingTest {

    @ParameterizedTest
    @CsvSource({
                    "ingotIron, ingots/iron", "dustTinyIron, dusts/tiny/iron", "dyeLightBlue, dyes/light_blue",
                    "glass, glass", "boxIron, boxes/iron", "berryRed, berries/red"
            })
    void anOreNameBecomesAPluralFolderAndAPath(String name, String path) {
        assertThat(OreNames.label(name)).isEqualTo(new Identifier("cleanroom", path));
    }

    @Test
    void anAliasSharesTheLabelOfItsName() {
        assertThat(OreNames.alias("blockcopper")).isTrue();
        assertThat(OreNames.alias("blockCopper")).isFalse();
        assertThat(OreNames.label("blockcopper")).isEqualTo(OreNames.label("blockCopper"));
    }

    @Test
    void accentsFoldAwayAndOtherScriptsStayDistinct() {
        Namespaced accented = OreNames.label("ingotCaf\u00e9");
        Namespaced plain = OreNames.label("ingotCafe");
        assertThat(accented).isEqualTo(plain);

        Namespaced nonAsciiA = OreNames.label("\u6728\u6750");
        Namespaced nonAsciiB = OreNames.label("\u77f3\u6750");
        assertThat(nonAsciiA).isNotEqualTo(nonAsciiB);
        assertThat(nonAsciiA.namespace()).isEqualTo(OreNames.NAMESPACE);
        assertThat(nonAsciiA.path()).startsWith("u-");
    }

}
