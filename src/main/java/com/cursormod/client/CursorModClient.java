package com.cursormod.client;

import com.cursormod.CursorMod;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;

public class CursorModClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        EntityRendererRegistry.register(CursorMod.CURSOR, CursorEntityRenderer::new);
    }
}
