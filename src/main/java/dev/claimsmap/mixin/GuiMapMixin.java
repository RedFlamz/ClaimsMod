package dev.claimsmap.mixin;

import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.claimsmap.ClaimsMapClient;
import dev.claimsmap.xaero.XaeroClaimOverlay;
import dev.claimsmap.xaero.XaeroHighlightContext;
import dev.claimsmap.xaero.XaeroMapScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import xaero.lib.client.config.ClientConfigManager;
import xaero.map.gui.GuiMap;
import xaero.map.gui.dropdown.rightclick.RightClickOption;

import java.util.ArrayList;

/**
 * Map Claims on Xaero's fullscreen World Map: side buttons, right-click menu entries, and the live claims overlay.
 */
@Mixin(value = GuiMap.class, remap = false)
public abstract class GuiMapMixin {
    @Shadow
    private int rightClickX;
    @Shadow
    private int rightClickZ;
    @Shadow
    private ResourceKey<Level> rightClickDim;
    @Shadow
    private int mouseBlockPosX;
    @Shadow
    private int mouseBlockPosZ;
    @Shadow
    private ResourceKey<Level> mouseBlockDim;
    @Shadow
    private double cameraX;
    @Shadow
    private double cameraZ;
    @Shadow
    private double scale;

    @Unique
    private static boolean claimsmap$warned;

    @Inject(method = "init", at = @At("TAIL"))
    private void claimsmap$addButtons(CallbackInfo ci) {
        XaeroMapScreen.addButtons((GuiMap) (Object) this);
    }

    @Inject(method = "getRightClickOptions", at = @At("RETURN"))
    private void claimsmap$addOptions(CallbackInfoReturnable<ArrayList<RightClickOption>> cir) {
        ArrayList<RightClickOption> options = cir.getReturnValue();
        if (options != null) {
            XaeroMapScreen.addRightClickOptions((GuiMap) (Object) this, options, rightClickX, rightClickZ, rightClickDim);
        }
    }

    /**
     * Xaero draws its overlay layer (hovered chunk, server chunk radius, export selection) into the map just
     * before waypoints and players, with a pose in blocks relative to the floored camera. Claims are added to the
     * same buffer here, every frame - so showing/hiding/refreshing claims is instant.
     */
    @Inject(method = "renderServerChunkRadius", at = @At("HEAD"))
    private void claimsmap$drawClaims(int playerChunkX, int playerChunkZ, int flooredCameraX, int flooredCameraZ,
                                      PoseStack pose, VertexConsumer consumer, ClientConfigManager config,
                                      CallbackInfo ci) {
        try {
            XaeroHighlightContext.get().tooltipQuery = false; // safety: never left on across frames
            XaeroMapScreen.setMouse(mouseBlockPosX, mouseBlockPosZ, mouseBlockDim);
            Minecraft mc = Minecraft.getInstance();
            ResourceKey<Level> dim = mouseBlockDim != null ? mouseBlockDim : mc.level != null ? mc.level.dimension() : null;
            Window w = mc.getWindow();
            XaeroClaimOverlay.draw(pose.last().pose(), consumer, dim, flooredCameraX, flooredCameraZ,
                    cameraX, cameraZ, scale, w.getWidth() / 2.0, w.getHeight() / 2.0);
        } catch (Throwable t) {
            if (!claimsmap$warned) {
                claimsmap$warned = true;
                ClaimsMapClient.LOGGER.warn("Couldn't draw claims on Xaero's World Map: {}", t.toString());
            }
        }
    }
}
