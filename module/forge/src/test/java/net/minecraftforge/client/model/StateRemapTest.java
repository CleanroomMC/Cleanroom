package net.minecraftforge.client.model;

import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BlockModelShapes;
import net.minecraft.client.renderer.block.model.ModelManager;
import net.minecraft.client.renderer.block.model.ModelResourceLocation;
import net.minecraft.client.renderer.block.statemap.BlockStateMapper;
import net.minecraft.client.renderer.block.statemap.StateMap;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.client.resources.SimpleReloadableResourceManager;
import net.minecraft.client.resources.data.MetadataSerializer;
import net.minecraft.init.Blocks;
import net.minecraft.init.Bootstrap;
import net.minecraftforge.fml.common.registry.ForgeTestRunner;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import zone.rong.imaginebreaker.Index;
import zone.rong.imaginebreaker.api.ImagineBreaker;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Sets the game instance
@ForgeTestRunner.Isolated
public class StateRemapTest
{
    private static final ImagineBreaker BREAKER = Index.get();

    @BeforeAll
    static void createGame()
    {
        Bootstrap.register();
        Minecraft game = BREAKER.allocate(Minecraft.class);
        BREAKER.set(game, BREAKER.declaredField(Minecraft.class, "resourceManager"), new SimpleReloadableResourceManager(new MetadataSerializer()));
        BREAKER.set(null, BREAKER.declaredField(Minecraft.class, "instance"), game);
    }

    private static Map<IBlockState, ModelResourceLocation> all(Block block, String location)
    {
        Map<IBlockState, ModelResourceLocation> locations = new HashMap<>();
        block.getBlockState().getValidStates().forEach(state -> locations.put(state, new ModelResourceLocation(location, "normal")));
        return locations;
    }

    private static Map<IBlockState, ModelResourceLocation> copy(ModelLoader loader)
    {
        return new HashMap<>(loader.getStateLocations().asMap());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void mappersAHandlerChangesDuringTheBakeDecideTheStates()
    {
        BlockModelShapes shapes = new BlockModelShapes(new ModelManager(new TextureMap("textures")));
        BlockStateMapper mapper = shapes.getBlockStateMapper();
        String[] answer = {"mod:before"};
        shapes.registerBlockWithStateMapper(Blocks.STONE, block -> all(block, answer[0]));
        ModelLoader loader = new ModelLoader(Minecraft.getMinecraft().getResourceManager(), new TextureMap("textures"), shapes);
        loader.getMissingModel();
        loader.loadBlocks();
        assertEquals(new HashMap<>(mapper.putAllStateModelLocations()), copy(loader));
        assertEquals("mod:before#normal", loader.getStateLocations().get(Blocks.STONE.getDefaultState()).toString());
        assertFalse(copy(loader).containsKey(Blocks.WATER.getDefaultState()));

        // Extra Utilities 2 registers its mappers in the event
        shapes.registerBlockWithStateMapper(Blocks.DIRT, block -> all(block, "mod:late"));
        shapes.registerBlockWithStateMapper(Blocks.LEAVES, new StateMap.Builder().withSuffix("_late").build());
        // a mapper of a mod's own may answer differently the second time
        answer[0] = "mod:after";
        // Fluidlogged API takes its fluids out of the built-in blocks
        Set<Block> builtIn = (Set<Block>) BREAKER.get(mapper, BREAKER.declaredField(BlockStateMapper.class, "setBuiltInBlocks"));
        assertTrue(builtIn.remove(Blocks.WATER));
        shapes.registerBuiltInBlocks(Blocks.COBBLESTONE);

        loader.remapStates();
        assertEquals(new HashMap<>(mapper.putAllStateModelLocations()), copy(loader));
        assertEquals("mod:late#normal", loader.getStateLocations().get(Blocks.DIRT.getDefaultState()).toString());
        assertEquals("mod:after#normal", loader.getStateLocations().get(Blocks.STONE.getDefaultState()).toString());
        assertTrue(copy(loader).containsKey(Blocks.WATER.getDefaultState()));
        assertFalse(copy(loader).containsKey(Blocks.COBBLESTONE.getDefaultState()));
    }
}
