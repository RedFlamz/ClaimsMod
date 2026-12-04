package dev.claimsmap;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

/** Client-side chat messages (safe to call from any thread). */
public final class Msg {
    private Msg() {
    }

    public static void info(String text) {
        send(text, ChatFormatting.GRAY);
    }

    public static void ok(String text) {
        send(text, ChatFormatting.GREEN);
    }

    public static void error(String text) {
        send(text, ChatFormatting.RED);
    }

    private static void send(String text, ChatFormatting color) {
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> mc.gui.getChat().addClientSystemMessage(
                Component.literal("[" + ClaimsMapClient.MOD_NAME + "] ").withStyle(ChatFormatting.GOLD)
                        .append(Component.literal(text).withStyle(color))));
    }
}
