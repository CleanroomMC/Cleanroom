package zone.rong.mixinbooter;

import com.cleanroommc.cleanroom.util.ExposeToUserdev;

import com.google.common.eventbus.EventBus;
import net.minecraftforge.fml.common.DummyModContainer;
import net.minecraftforge.fml.common.LoadController;
import net.minecraftforge.fml.common.MetadataCollection;
import net.minecraftforge.fml.common.ModMetadata;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

@ExposeToUserdev
public class MixinBooterModContainer extends DummyModContainer {

    public MixinBooterModContainer() {
        super(loadMetadata());
    }

    @Override
    public boolean registerBus(EventBus bus, LoadController controller) {
        bus.register(this);
        return true;
    }

    private static ModMetadata loadMetadata() {
        Map<String, Object> fallbackData = new HashMap<>();
        fallbackData.put("name", Tags.MOD_NAME);
        fallbackData.put("version", Tags.VERSION);

        InputStream inputStream = MixinBooterModContainer.class.getClassLoader().getResourceAsStream("mixinbooter.info");
        try {
            return MetadataCollection.from(inputStream, "mixinbooter.info").getMetadataForId(Tags.MOD_ID, fallbackData);
        } finally {
            if (inputStream != null) {
                try {
                    inputStream.close();
                } catch (IOException ignored) { }
            }
        }
    }

}
