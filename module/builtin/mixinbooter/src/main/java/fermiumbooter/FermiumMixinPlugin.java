package fermiumbooter;

import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import zone.rong.mixinbooter.fb.FBMod;

@Deprecated
public class FermiumMixinPlugin implements IMixinConfigPlugin {

    public static boolean shouldApply(String mixinClassName) {
        return FBMod.shouldApply(mixinClassName);
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        return shouldApply(mixinClassName);
    }

}
