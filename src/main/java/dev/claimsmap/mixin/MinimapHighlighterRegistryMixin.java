package dev.claimsmap.mixin;

import dev.claimsmap.xaero.XaeroMinimapHooks;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import xaero.common.minimap.highlight.AbstractHighlighter;
import xaero.common.minimap.highlight.HighlighterRegistry;

import java.util.List;

/** Same as {@link WorldMapHighlighterRegistryMixin}, for Xaero's Minimap (see {@link XaeroMinimapHooks#onRegistryEnd}). */
@Mixin(value = HighlighterRegistry.class, remap = false)
public abstract class MinimapHighlighterRegistryMixin {
    @Shadow
    private List<AbstractHighlighter> highlighters;

    @Inject(method = "end", at = @At("HEAD"))
    private void claimsmap$addClaims(CallbackInfo ci) {
        XaeroMinimapHooks.onRegistryEnd(highlighters);
    }
}
