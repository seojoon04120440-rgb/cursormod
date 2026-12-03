package com.cursormod.client;

import com.cursormod.CursorEntity;
import com.cursormod.CursorMod;
import net.minecraft.client.render.LightmapTextureManager;
import net.minecraft.client.render.OverlayTexture;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.entity.EntityRenderer;
import net.minecraft.client.render.entity.EntityRendererFactory;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.RotationAxis;
import org.joml.Matrix4f;

/**
 * Draws each cursor as a flat, always-facing-the-camera mouse pointer,
 * full-bright so the swarm stays visible at night (and up near the sun).
 * The arrow's tip sits exactly on the entity position.
 */
public class CursorEntityRenderer extends EntityRenderer<CursorEntity> {
    private static final Identifier[] TEXTURES = new Identifier[6];
    static {
        for (int i = 0; i < TEXTURES.length; i++) {
            TEXTURES[i] = Identifier.of(CursorMod.MOD_ID, "textures/entity/cursor_" + i + ".png");
        }
    }

    public CursorEntityRenderer(EntityRendererFactory.Context ctx) {
        super(ctx);
        this.shadowRadius = 0f;
    }

    @Override
    public void render(CursorEntity entity, float yaw, float tickDelta, MatrixStack matrices,
                       VertexConsumerProvider vertexConsumers, int light) {
        if (entity.isDocked()) return; // resting on the owner's screen (drawn by DockHud)
        matrices.push();
        matrices.multiply(this.dispatcher.getRotation());
        // each cursor leans a little differently, like the messy crowd in the video
        float lean = ((entity.getId() * 37) % 31) - 15;
        matrices.multiply(RotationAxis.POSITIVE_Z.rotationDegrees(lean));
        float s = entity.isClicking() ? 0.24f : 0.3f;
        matrices.scale(s, s, s);

        MatrixStack.Entry entry = matrices.peek();
        Matrix4f m = entry.getPositionMatrix();
        VertexConsumer vc = vertexConsumers.getBuffer(RenderLayer.getEntityCutoutNoCull(getTexture(entity)));
        int full = LightmapTextureManager.MAX_LIGHT_COORDINATE;
        // tip (texture top-left) at the origin, arrow extends right/down
        vertex(vc, m, entry, 0f, -1f, 0f, 1f, full);
        vertex(vc, m, entry, 1f, -1f, 1f, 1f, full);
        vertex(vc, m, entry, 1f, 0f, 1f, 0f, full);
        vertex(vc, m, entry, 0f, 0f, 0f, 0f, full);
        matrices.pop();
        super.render(entity, yaw, tickDelta, matrices, vertexConsumers, light);
    }

    private static void vertex(VertexConsumer vc, Matrix4f m, MatrixStack.Entry entry,
                               float x, float y, float u, float v, int light) {
        vc.vertex(m, x, y, 0f)
                .color(255, 255, 255, 255)
                .texture(u, v)
                .overlay(OverlayTexture.DEFAULT_UV)
                .light(light)
                .normal(entry, 0f, 1f, 0f);
    }

    @Override
    public Identifier getTexture(CursorEntity entity) {
        int t = Math.max(0, Math.min(TEXTURES.length - 1, entity.getTier()));
        return TEXTURES[t];
    }
}
