package net.minecraftforge.common.crafting;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.util.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

public class CraftingHelperFactoriesTest {

    @Test
    void skipsBadEntriesAndKeepsTheirSiblings() {
        Map<ResourceLocation, Object> registered = new LinkedHashMap<>();
        registered.put(new ResourceLocation("mymod", "taken"), new Object());
        CraftingHelper.FactoryLoader<Object> loader = new CraftingHelper.FactoryLoader<>("things", Object.class, (key, factory) -> {
            if (registered.putIfAbsent(key, factory) != null) {
                throw new IllegalStateException("Duplicate factory: " + key);
            }
        });
        JsonObject json = JsonParser.parseString(
            "{\"things\": {\"first\": \"java.util.ArrayList\", \"taken\": \"java.util.ArrayList\", \"absent\": \"absent.Factory\", " +
                "\"exploding\": \"" + Exploding.class.getName() + "\", \"number\": 1, \"last\": \"java.util.ArrayList\"}}"
        ).getAsJsonObject();

        CraftingHelper.loadFactories(json, new JsonContext("mymod"), loader);

        assertThat(registered).containsOnlyKeys(
            new ResourceLocation("mymod", "taken"), new ResourceLocation("mymod", "first"), new ResourceLocation("mymod", "last")
        );
        assertThat(registered.get(new ResourceLocation("mymod", "taken"))).isNotInstanceOf(ArrayList.class);
    }

    public static final class Exploding {

        private static final boolean LOADED = explode();

        private static boolean explode() {
            throw new IllegalStateException("static initializer");
        }

        public boolean loaded() {
            return LOADED;
        }

    }

}
