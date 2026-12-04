package dev.claimsmap;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.List;

/** "Which server is this world?" picker. Shown on first join of a world and from the map/settings. */
public class ServerSelectScreen extends Screen {
    private static final int W = 200;

    private final Screen parent;
    private final boolean firstJoin;

    public ServerSelectScreen(Screen parent, boolean firstJoin) {
        super(Component.literal("Which server is this?"));
        this.parent = parent;
        this.firstJoin = firstJoin;
    }

    @Override
    protected void init() {
        List<ClaimsConfig.MapProfile> maps = ClaimsConfig.get().maps;
        int x = width / 2 - W / 2;
        int rows = maps.size() + 2;
        int y = Math.max(52, height / 2 - rows * 12);
        for (ClaimsConfig.MapProfile p : maps) {
            boolean active = ActiveMap.current() != null && ActiveMap.current().name.equalsIgnoreCase(p.name);
            Button b = Button.builder(Component.literal((active ? "> " : "") + p.name + (active ? " <" : "")), btn -> choose(p))
                    .bounds(x, y, W, 20)
                    .tooltip(Tooltip.create(Component.literal(p.url)))
                    .build();
            addRenderableWidget(b);
            y += 24;
        }
        y += 4;
        int half = (W - 4) / 2;
        addRenderableWidget(Button.builder(Component.literal("None (no map)"), btn -> choose(null))
                .bounds(x, y, half, 20)
                .tooltip(Tooltip.create(Component.literal("This world has no web map: don't show claims or fills here")))
                .build());
        addRenderableWidget(Button.builder(Component.literal(firstJoin ? "Ask me later" : "Cancel"), btn -> {
                    if (firstJoin) ActiveMap.askLater();
                    onClose();
                })
                .bounds(x + half + 4, y, half, 20)
                .build());
    }

    private void choose(ClaimsConfig.MapProfile p) {
        ActiveMap.assign(p);
        Msg.ok(p == null ? "This world has no map - claims hidden here." : "This world is " + p.name + ". Remembered for next time.");
        onClose();
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        super.extractRenderState(g, mouseX, mouseY, partialTick);
        int y = Math.max(52, height / 2 - (ClaimsConfig.get().maps.size() + 2) * 12);
        g.centeredText(font, title, width / 2, y - 36, 0xFFFFFFFF);
        g.centeredText(font, "Pick the map for the world you're in now. Your choice is remembered.",
                width / 2, y - 22, 0xFFA0A0A0);
        g.centeredText(font, "Current: " + ActiveMap.displayName(), width / 2, y - 12, 0xFFA0A0A0);
    }

    @Override
    public void onClose() {
        minecraft.setScreen(parent);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
