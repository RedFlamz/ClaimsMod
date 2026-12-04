package dev.claimsmap.xaero;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.InputWithModifiers;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * 20x20 icon button for Xaero's fullscreen map side bar. For toggles the icon is dimmed while the layer is off.
 * Plain Minecraft widget (no Xaero types).
 */
final class MapLayerButton extends AbstractButton {
    private static final int ICON_TEXTURE_SIZE = 48;

    private final Identifier icon;
    private final BooleanSupplier on; // null = not a toggle
    private final Runnable action;
    private final Supplier<Component> tooltip;

    MapLayerButton(int x, int y, Identifier icon, BooleanSupplier on, Runnable action, Supplier<Component> tooltip) {
        super(x, y, 20, 20, Component.empty());
        this.icon = icon;
        this.on = on;
        this.action = action;
        this.tooltip = tooltip;
        updateTooltip();
    }

    void updateTooltip() {
        setTooltip(Tooltip.create(tooltip.get()));
    }

    @Override
    public void onPress(InputWithModifiers input) {
        action.run();
        updateTooltip();
    }

    @Override
    protected void extractContents(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        extractDefaultSprite(g);
        boolean lit = on == null || on.getAsBoolean();
        int color = lit ? 0xFFFFFFFF : 0x70FFFFFF;
        g.blit(RenderPipelines.GUI_TEXTURED, icon, getX() + 2, getY() + 2, 0f, 0f, 16, 16,
                ICON_TEXTURE_SIZE, ICON_TEXTURE_SIZE, ICON_TEXTURE_SIZE, ICON_TEXTURE_SIZE, color);
    }

    @Override
    protected void updateWidgetNarration(NarrationElementOutput output) {
        defaultButtonNarrationText(output);
    }
}
