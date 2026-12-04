package dev.claimsmap;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class ClaimsMapClient implements ClientModInitializer {
    public static final String MOD_ID = "claimsmap"; // config files, saved fills and the update path depend on it
    public static final String MOD_NAME = "Map Claims";
    public static final Logger LOGGER = LoggerFactory.getLogger("MapClaims");

    private static KeyMapping toggleClaimsKey;
    private static KeyMapping toggleFillKey;
    private static KeyMapping chooseServerKey;

    @Override
    public void onInitializeClient() {
        // Fabric can't express "JourneyMap OR Xaero" in fabric.mod.json, so the requirement is checked here.
        if (!MapIntegrations.any()) {
            throw new IllegalStateException(MOD_NAME + " needs a map mod: install JourneyMap, Xaero's Minimap "
                    + "or Xaero's World Map (any one of them, or several).");
        }
        LOGGER.info("{} starting with: {}", MOD_NAME, MapIntegrations.installed());
        ClaimsConfig.get();

        // Unbound by default; the same toggles are on the fullscreen map's side buttons (JourneyMap and Xaero).
        KeyMapping.Category category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath(MOD_ID, "main"));
        toggleClaimsKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.claimsmap.toggle_claims", InputConstants.Type.KEYSYM, InputConstants.UNKNOWN.getValue(), category));
        toggleFillKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.claimsmap.toggle_fill", InputConstants.Type.KEYSYM, InputConstants.UNKNOWN.getValue(), category));
        chooseServerKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.claimsmap.choose_server", InputConstants.Type.KEYSYM, InputConstants.UNKNOWN.getValue(), category));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            ActiveMap.tick();
            MapIntegrations.tick();
            handleKeys(client);
        });
        // start() is idempotent; the JourneyMap plugin calls it too.
        ClaimFetcher.start();
    }

    private static void handleKeys(Minecraft mc) {
        while (toggleClaimsKey.consumeClick()) {
            boolean show = !ClaimsConfig.get().showClaims;
            setClaimsShown(show);
            Msg.info(show ? "Claims shown" : "Claims hidden");
        }
        while (toggleFillKey.consumeClick()) {
            boolean show = !ClaimsConfig.get().showFills;
            setFillsShown(show);
            Msg.info(show ? "Map fill shown" : "Map fill hidden");
        }
        while (chooseServerKey.consumeClick()) {
            if (ActiveMap.inWorld()) mc.setScreen(new ServerSelectScreen(mc.screen, false));
        }
    }

    /** Show/hide claims on every installed map (side buttons, key binding). */
    public static void setClaimsShown(boolean show) {
        ClaimsConfig cfg = ClaimsConfig.get();
        if (cfg.showClaims == show) return;
        cfg.showClaims = show;
        cfg.save();
        MapIntegrations.onSettingsChanged(false);
    }

    /** Show/hide map fill on every installed map (side buttons, key binding). */
    public static void setFillsShown(boolean show) {
        ClaimsConfig cfg = ClaimsConfig.get();
        if (cfg.showFills == show) return;
        cfg.showFills = show;
        cfg.save();
        MapIntegrations.onSettingsChanged(false);
    }
}
