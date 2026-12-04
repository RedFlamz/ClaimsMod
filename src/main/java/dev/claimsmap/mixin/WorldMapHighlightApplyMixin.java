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

@Mixin(value = DimensionHighlighterHandler.class, remap = false)
public abstract class WorldMapHighlightApplyMixin {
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
        int base = (innerZ << 4) << 6 | (innerX << 4);
        for (int i = 0; i < 256; i++) {
            if ((ours[i] & 255) == 0) continue;
            int at = (base | (i >> 4) << 6 | (i & 15)) * 4;
            if (at + 4 > buf.capacity()) return;
            buf.putInt(at, buf.getInt(at) | 255);
        }
    }
}
