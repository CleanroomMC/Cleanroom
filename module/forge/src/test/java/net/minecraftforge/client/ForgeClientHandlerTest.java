package net.minecraftforge.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.GuiScreenResourcePacks;
import net.minecraftforge.client.event.GuiOpenEvent;
import net.minecraftforge.fml.common.registry.ForgeTestRunner;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import zone.rong.imaginebreaker.Index;
import zone.rong.imaginebreaker.api.ImagineBreaker;

import static org.junit.jupiter.api.Assertions.assertSame;

// Sets the game instance
@ForgeTestRunner.Isolated
public class ForgeClientHandlerTest
{
    private static final ImagineBreaker BREAKER = Index.get();

    private static GuiScreen current;

    @BeforeAll
    static void createGame()
    {
        Minecraft game = BREAKER.allocate(Minecraft.class);
        current = new GuiScreen() {};
        game.currentScreen = current;
        BREAKER.set(null, BREAKER.declaredField(Minecraft.class, "instance"), game);
    }

    private static GuiScreen open(GuiScreen gui)
    {
        GuiOpenEvent event = new GuiOpenEvent(gui);
        ForgeClientHandler.onGuiOpen(event);
        return event.getGui();
    }

    @Test
    public void aModsResourcePackScreenIsLeftAlone()
    {
        GuiScreen modded = new ModResourcePacks();
        assertSame(modded, open(modded));

        // the event of another screen in between changes nothing
        open(new GuiScreenResourcePacks(null));
        assertSame(modded, open(modded));
    }

    private static class ModResourcePacks extends GuiScreenResourcePacks
    {
        ModResourcePacks()
        {
            super(null);
        }
    }
}
