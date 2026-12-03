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
import net.minecraft.client.render.item.ItemRenderer;
import net.minecraft.client.render.model.json.ModelTransformationMode;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.RotationAxis;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;

/**
 * Draws each cursor as a flat, always-facing-the-camera mouse pointer, coloured by its job
 * (like the video), with the tool / carried block at its tip and a faint motion trail.
 * Full-bright so the swarm stays visible at night. The arrow's tip sits on the entity position.
 */
public class CursorEntityRenderer extends EntityRenderer<CursorEntity> {
    private static final Identifier[] TEXTURES = {
            tex("idle"), tex("mine"), tex("carry"), tex("craft"), tex("attack")};
    private static final Item[] PICKAXES = {Items.WOODEN_PICKAXE, Items.WOODEN_PICKAXE, Items.STONE_PICKAXE,
            Items.IRON_PICKAXE, Items.DIAMOND_PICKAXE, Items.NETHERITE_PICKAXE};
    private static final Item[] SWORDS = {Items.WOODEN_SWORD, Items.WOODEN_SWORD, Items.STONE_SWORD,
            Items.IRON_SWORD, Items.DIAMOND_SWORD, Items.NETHERITE_SWORD};

    private final ItemRenderer itemRenderer;

    static Identifier tex(String name) {
        return Identifier.of(CursorMod.MOD_ID, "textures/entity/cursor_" + name + ".png");
    }

    public static Identifier textureFor(int role) {
        return TEXTURES[MathHelper.clamp(role, 0, TEXTURES.length - 1)];
    }

    public CursorEntityRenderer(EntityRendererFactory.Context ctx) {
        super(ctx);
        this.shadowRadius = 0f;
        this.itemRenderer = ctx.getItemRenderer();
    }

    @Override
    public void render(CursorEntity entity, float yaw, float tickDelta, MatrixStack matrices,
                       VertexConsumerProvider vertexConsumers, int light) {
        if (entity.isDocked()) return; // resting on the owner's screen (drawn by DockHud)
        int full = LightmapTextureManager.MAX_LIGHT_COORDINATE;

        renderTrail(entity, tickDelta, matrices, vertexConsumers);

        matrices.push();
        matrices.multiply(this.dispatcher.getRotation());
        // each cursor leans a little differently, like the messy crowd in the video
        float lean = ((entity.getId() * 37) % 31) - 15;
        matrices.multiply(RotationAxis.POSITIVE_Z.rotationDegrees(lean));
        float s = entity.isClicking() ? 0.24f : 0.3f;
        matrices.scale(s, s, s);

        // the tool or carried block sits just above the arrow's tip
        ItemStack icon = iconFor(entity);
        if (!icon.isEmpty()) {
            matrices.push();
            matrices.translate(0.15f, 0.35f, -0.02f);
            matrices.scale(0.9f, 0.9f, 0.9f);
            itemRenderer.renderItem(icon, ModelTransformationMode.GUI, full, OverlayTexture.DEFAULT_UV,
                    matrices, vertexConsumers, entity.getWorld(), entity.getId());
            matrices.pop();
        }

        MatrixStack.Entry entry = matrices.peek();
        Matrix4f m = entry.getPositionMatrix();
        VertexConsumer vc = vertexConsumers.getBuffer(RenderLayer.getEntityCutoutNoCull(getTexture(entity)));
        // tip (texture top-left) at the origin, arrow extends right/down
        vertex(vc, m, entry, 0f, -1f, 0f, 1f, full);
        vertex(vc, m, entry, 1f, -1f, 1f, 1f, full);
        vertex(vc, m, entry, 1f, 0f, 1f, 0f, full);
        vertex(vc, m, entry, 0f, 0f, 0f, 0f, full);
        matrices.pop();
        super.render(entity, yaw, tickDelta, matrices, vertexConsumers, light);
    }

    private static ItemStack iconFor(CursorEntity entity) {
        int tier = MathHelper.clamp(entity.getTier(), 0, 5);
        return switch (entity.getRole()) {
            case CursorEntity.MINE -> new ItemStack(PICKAXES[tier]);
            case CursorEntity.ATTACK -> new ItemStack(SWORDS[tier]);
            case CursorEntity.CARRY -> entity.getHeld();
            default -> ItemStack.EMPTY;
        };
    }

    /** A thin white line through the last few positions, fading out toward the tail. */
    private static void renderTrail(CursorEntity entity, float tickDelta, MatrixStack matrices, VertexConsumerProvider vcp) {
        if (entity.trail.size() < 2) return;
        Vec3d origin = entity.getLerpedPos(tickDelta);
        VertexConsumer lines = vcp.getBuffer(RenderLayer.getLines());
        MatrixStack.Entry entry = matrices.peek();
        Matrix4f m = entry.getPositionMatrix();

        Vec3d prev = Vec3d.ZERO; // start at the (interpolated) tip itself
        int i = 0, n = entity.trail.size();
        for (Vec3d p : entity.trail) {
            Vec3d cur = p.subtract(origin);
            Vec3d d = cur.subtract(prev);
            if (d.lengthSquared() > 1.0E-6) {
                Vec3d nrm = d.normalize();
                int a0 = (int) (150 * (1f - i / (float) n));
                int a1 = (int) (150 * (1f - (i + 1) / (float) n));
                lines.vertex(m, (float) prev.x, (float) prev.y, (float) prev.z).color(255, 255, 255, a0)
                        .normal(entry, (float) nrm.x, (float) nrm.y, (float) nrm.z);
                lines.vertex(m, (float) cur.x, (float) cur.y, (float) cur.z).color(255, 255, 255, a1)
                        .normal(entry, (float) nrm.x, (float) nrm.y, (float) nrm.z);
            }
            prev = cur;
            i++;
        }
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
        return textureFor(entity.getRole());
    }
}
