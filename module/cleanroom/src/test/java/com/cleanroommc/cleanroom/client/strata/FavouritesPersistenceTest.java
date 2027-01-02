/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.client.strata;

import com.cleanroommc.cleanroom.client.strata.ModCatalog.Favourites;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class FavouritesPersistenceTest {

    @TempDir Path dir;

    private Path file;

    @BeforeEach
    void setUp() {
        this.file = this.dir.resolve("config/favourites.txt");
    }

    @Test
    void anUninstalledModStaysAFavourite() throws IOException {
        Files.createDirectories(this.file.getParent());
        Files.write(this.file, List.of("jei", "notinstalled", "ic2"));

        Favourites favourites = this.load();
        assertThat(favourites.has("notinstalled")).isTrue();
        favourites.toggle("ic2");
        favourites.toggle("forestry");
        favourites.save();

        assertThat(Files.readAllLines(this.file)).containsExactly("jei", "notinstalled", "forestry");
        assertThat(this.load().has("notinstalled")).isTrue();
    }

    private Favourites load() {
        Favourites favourites = new Favourites(() -> this.file);
        favourites.load();
        return favourites;
    }

}
