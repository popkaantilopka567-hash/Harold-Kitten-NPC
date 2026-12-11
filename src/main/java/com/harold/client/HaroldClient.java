package com.harold.client;

import com.harold.HaroldMod;
import com.harold.net.CallPayload;
import com.harold.net.SubtitlePayload;
import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.KeyMapping;
import org.lwjgl.glfw.GLFW;

public class HaroldClient implements ClientModInitializer {
    private static KeyMapping callKey;
    private static boolean disclaimerShown;
    private static KeyMapping skillsKey;

    @Override
    public void onInitializeClient() {
        EntityRendererRegistry.register(HaroldMod.HAROLD, HaroldRenderer::new);

        ClientPlayNetworking.registerGlobalReceiver(SubtitlePayload.TYPE,
                (payload, context) -> context.client().execute(() -> SubtitleHud.push(payload)));

        ClientPlayNetworking.registerGlobalReceiver(com.harold.net.SkillSyncPayload.TYPE,
                (payload, context) -> context.client().execute(() -> SkillScreen.onSync(payload)));

        HudRenderCallback.EVENT.register((graphics, delta) -> SubtitleHud.render(graphics));

        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> client.execute(SubtitleHud::clear));

        callKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.harold.call", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_H, "key.categories.harold"));
        skillsKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.harold.skills", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_K, "key.categories.harold"));
        // дисклеймер один раз при запуске игры — перед главным меню
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (!disclaimerShown && client.screen instanceof net.minecraft.client.gui.screens.TitleScreen title) {
                disclaimerShown = true;
                client.setScreen(new DisclaimerScreen(title));
            }
        });
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (skillsKey.consumeClick()) {
                if (client.player != null && ClientPlayNetworking.canSend(com.harold.net.SkillActionPayload.TYPE)) {
                    ClientPlayNetworking.send(new com.harold.net.SkillActionPayload("open"));
                }
            }
            while (callKey.consumeClick()) {
                if (client.player != null && ClientPlayNetworking.canSend(CallPayload.TYPE)) {
                    ClientPlayNetworking.send(CallPayload.INSTANCE);
                }
            }
        });
    }
}
