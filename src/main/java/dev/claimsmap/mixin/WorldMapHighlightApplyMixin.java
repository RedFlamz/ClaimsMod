package dev.claimsmap.mixin;

import dev.claimsmap.xaero.XaeroHighlightContext;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import xaero.map.highlight.DimensionHighlighterHandler;
import xaero.map.pool.buffer.PoolTextureDirectBufferUnit;

import java.nio.ByteBuffer;

/**
 * Xaero's World Map knows whether a chunk has been explored when it applies highlights, but doesn't tell the
 * highlighters. Map fill needs it (fill only shows where the map is unexplored), so it is handed over in a
 * thread-local for the duration of the call.
 * <p>
 * Afterwards, for unexplored chunks, our pixels are made opaque: Xaero keeps the original pixel's alpha, which is
 * 0 for terrain it has never seen, so fill drawn there could otherwise come out invisible.
 */
@Mixin(value = DimensionHighlighterHandler.class, remap = false)
public abstract class WorldMapHighlightApplyMixin {
    /** Hover tooltips: let our highlighter report claims while Xaero looks up the text (see XaeroHighlightContext). */
    @Inject(method = "getBlockHighlightTooltip", at = @At("HEAD"))
    private void claimsmap$tooltipStart(int x, int z, boolean discovered, boolean subtle,
                                        CallbackInfoReturnable<Component> cir) {
        XaeroHighlightContext.get().tooltipQuery = true;
    }

    @Inject(method = "getBlockHighlightTooltip", at = @At("RETURN"))
    private void claimsmap$tooltipEnd(int x, int z, boolean discovered, boolean subtle,
                                      CallbackInfoReturnable<Component> cir) {
        XaeroHighlightContext.get().tooltipQuery = false;
    }

    @Inject(method = "applyChunkHighlightColors", at = @At("HEAD"))
    private void claimsmap$before(int chunkX, int chunkZ, int innerX, int innerZ,
                                  PoolTextureDirectBufferUnit original, PoolTextureDirectBufferUnit highlit,
                                  boolean a, boolean discovered, boolean b,
                                  CallbackInfoReturnable<PoolTextureDirectBufferUnit> cir) {
        XaeroHighlightContext ctx = XaeroHighlightContext.get();
        ctx.discovered = discovered;
        ctx.ourColors = null;
    }

    @Inject(method = "applyChunkHighlightColors", at = @At("RETURN"))
    private void claimsmap$after(int chunkX, int chunkZ, int innerX, int innerZ,
                                 PoolTextureDirectBufferUnit original, PoolTextureDirectBufferUnit highlit,
                                 boolean a, boolean discovered, boolean b,
                                 CallbackInfoReturnable<PoolTextureDirectBufferUnit> cir) {
        XaeroHighlightContext ctx = XaeroHighlightContext.get();
        int[] ours = ctx.ourColors;
        ctx.discovered = true;
        ctx.ourColors = null;
        PoolTextureDirectBufferUnit result = cir.getReturnValue();
        if (discovered || ours == null || result == null) return;
        ByteBuffer buf = result.getDirectBuffer();
        if (buf == null) return;
        // Same pixel addressing as Xaero: 64x64 tile, this chunk at (innerX, innerZ) * 16; alpha in the low byte.
        int base = (innerZ << 4) << 6 | (innerX << 4);
        for (int i = 0; i < 256; i++) {
            if ((ours[i] & 255) == 0) continue;
            int at = (base | (i >> 4) << 6 | (i & 15)) * 4;
            if (at + 4 > buf.capacity()) return;
            buf.putInt(at, buf.getInt(at) | 255);
        }
    }
}
