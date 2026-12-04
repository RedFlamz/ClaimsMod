package dev.claimsmap.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.claimsmap.ClaimsMapClient;
import dev.claimsmap.xaero.XaeroClaimOverlay;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import xaero.common.graphics.renderer.multitexture.MultiTextureRenderTypeRendererProvider;
import xaero.common.minimap.render.MinimapRendererHelper;
import xaero.common.mods.SupportXaeroWorldmap;
import xaero.hud.minimap.module.MinimapSession;

/**
 * With Xaero's World Map installed, Xaero's Minimap draws the World Map's imagery (not its own tiles), so claims -
 * drawn live on the World Map rather than baked into that imagery - need to be drawn here too. They go into the
 * overlay buffer Xaero uses for slime chunks, just before the map tiles are queued.
 * Applied only when both Xaero mods are installed.
 */
@Mixin(value = SupportXaeroWorldmap.class, remap = false)
public abstract class MinimapWorldMapRenderMixin {
    @Unique
    private static boolean claimsmap$warned;

    @Inject(method = "drawMinimap", at = @At(value = "INVOKE",
            target = "Lxaero/common/mods/SupportXaeroWorldmap;renderChunks(Lcom/mojang/blaze3d/vertex/PoseStack;IIIIIIIILxaero/map/MapProcessor;ZZIIIIIILjava/lang/Long;Lxaero/common/graphics/renderer/multitexture/MultiTextureRenderTypeRenderer;Lxaero/common/graphics/renderer/multitexture/MultiTextureRenderTypeRenderer;Lxaero/common/minimap/render/MinimapRendererHelper;Lcom/mojang/blaze3d/vertex/VertexConsumer;)V"))
    private void claimsmap$drawClaims(MinimapSession session, PoseStack pose, MinimapRendererHelper helper,
                                      int playerX, int playerZ, int minTileX, int minTileZ, int maxTileX, int maxTileZ,
                                      boolean flag, double zoom, double other, VertexConsumer overlay,
                                      MultiTextureRenderTypeRendererProvider provider, CallbackInfo ci) {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc.level == null) return;
            XaeroClaimOverlay.drawMinimap(pose.last().pose(), overlay, mc.level.dimension(), playerX, playerZ,
                    minTileX * 64, minTileZ * 64, (maxTileX + 1) * 64, (maxTileZ + 1) * 64, zoom);
        } catch (Throwable t) {
            if (!claimsmap$warned) {
                claimsmap$warned = true;
                ClaimsMapClient.LOGGER.warn("Couldn't draw claims on Xaero's Minimap: {}", t.toString());
            }
        }
    }
}
