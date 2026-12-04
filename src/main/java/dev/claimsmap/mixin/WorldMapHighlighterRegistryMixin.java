package dev.claimsmap.mixin;

import dev.claimsmap.xaero.WorldMapClaimHighlighter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import xaero.map.highlight.AbstractHighlighter;
import xaero.map.highlight.HighlighterRegistry;

import java.util.List;

@Mixin(value = HighlighterRegistry.class, remap = false)
public abstract class WorldMapHighlighterRegistryMixin {
    @Shadow
    private List<AbstractHighlighter> highlighters;

    @Inject(method = "end", at = @At("HEAD"))
    private void claimsmap$addClaims(CallbackInfo ci) {
        for (AbstractHighlighter h : highlighters) if (h instanceof WorldMapClaimHighlighter) return;
        highlighters.add(new WorldMapClaimHighlighter());
    }
}
