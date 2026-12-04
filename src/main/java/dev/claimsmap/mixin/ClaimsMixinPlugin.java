package dev.claimsmap.mixin;

import net.fabricmc.loader.api.FabricLoader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/**
 * Applies each Xaero mixin only when the mod it targets is installed, so Map Claims runs with JourneyMap alone,
 * either Xaero mod alone, or any combination.
 */
public class ClaimsMixinPlugin implements IMixinConfigPlugin {
    private static boolean loaded(String id) {
        return FabricLoader.getInstance().isModLoaded(id);
    }

    private static boolean minimap() {
        return loaded("xaerominimap") || loaded("xaerobetterpvp");
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        String name = mixinClassName.substring(mixinClassName.lastIndexOf('.') + 1);
        return switch (name) {
            case "WorldMapHighlighterRegistryMixin", "WorldMapHighlightApplyMixin", "GuiMapMixin" -> loaded("xaeroworldmap");
            case "MinimapHighlighterRegistryMixin" -> minimap();
            case "WorldMapHighlighterAccessor", "MinimapWorldMapRenderMixin" -> minimap() && loaded("xaeroworldmap");
            default -> true;
        };
    }

    @Override
    public void onLoad(String mixinPackage) {
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }
}
