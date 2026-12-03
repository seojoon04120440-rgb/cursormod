package com.cursormod.client;

import com.cursormod.CursorMod;
import com.cursormod.net.CraftShowPayload;
import com.cursormod.net.TogglePayload;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import org.lwjgl.glfw.GLFW;

public class CursorModClient implements ClientModInitializer {
    private static KeyBinding togglePickup;
    private static KeyBinding toggleAuto;
    private static KeyBinding toggleCraft;
    private static KeyBinding toggleAttack;

    @Override
    public void onInitializeClient() {
        EntityRendererRegistry.register(CursorMod.CURSOR, CursorEntityRenderer::new);

        togglePickup = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.cursormod.pickup", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_K, "category.cursormod"));
        toggleAuto = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.cursormod.auto", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_J, "category.cursormod"));
        toggleCraft = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.cursormod.craft", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_L, "category.cursormod"));
        toggleAttack = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.cursormod.attack", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_H, "category.cursormod"));

        ClientPlayNetworking.registerGlobalReceiver(CraftShowPayload.ID,
                (payload, context) -> context.client().execute(() -> CraftHud.enqueue(payload)));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            CraftHud.tick();
            if (client.player == null) return;
            while (togglePickup.wasPressed()) ClientPlayNetworking.send(new TogglePayload(TogglePayload.PICKUP));
            while (toggleAuto.wasPressed()) ClientPlayNetworking.send(new TogglePayload(TogglePayload.AUTO_GATHER));
            while (toggleCraft.wasPressed()) ClientPlayNetworking.send(new TogglePayload(TogglePayload.AUTO_CRAFT));
            while (toggleAttack.wasPressed()) ClientPlayNetworking.send(new TogglePayload(TogglePayload.AUTO_ATTACK));
        });

        HudRenderCallback.EVENT.register(DockHud::render);
        HudRenderCallback.EVENT.register(CraftHud::render);
    }
}
