package com.cursormod.client;

import com.cursormod.CursorEntity;
import com.cursormod.CursorMod;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.RenderTickCounter;
import net.minecraft.entity.Entity;
import net.minecraft.util.Identifier;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Draws the player's own resting ("docked") cursors as flat pointers on the screen, the way
 * they sit on the monitor in the video. When there is work they disappear from here and
 * leap out into the 3D world; when they come back they land on the screen again.
 */
public final class DockHud {
    private DockHud() { }

    /** Kept small, see-through and at the screen edges so they don't get in the way. */
    private static final int SIZE = 16;
    private static final float ALPHA = 0.7f;
    private static final int MAX_DRAWN = 40;

    /** entity id -> {x, y, age-in-frames} */
    private static final Map<Integer, float[]> POS = new HashMap<>();

    public static void render(DrawContext ctx, RenderTickCounter counter) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.world == null || mc.player == null) {
            POS.clear();
            return;
        }
        int sw = ctx.getScaledWindowWidth(), sh = ctx.getScaledWindowHeight();
        float time = (mc.player.age + counter.getTickDelta(false));
        float[] popup = mc.currentScreen == null ? CraftHud.activeCenter(sw, sh) : null;
        int me = mc.player.getId();

        Set<Integer> seen = new HashSet<>();
        int drawn = 0, extra = 0;
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        ctx.getMatrices().push();
        ctx.getMatrices().translate(0, 0, 350);
        for (Entity e : mc.world.getEntities()) {
            if (!(e instanceof CursorEntity c) || !c.isDocked() || c.getOwnerId() != me) continue;
            int id = c.getId();
            seen.add(id);
            if (drawn >= MAX_DRAWN && popup == null) {
                extra++;
                continue;
            }
            drawn++;

            float tx, ty;
            if (popup != null) {
                // gather around the crafting / furnace window while it works
                tx = popup[0] + c.slotX() * (popup[2] * 0.75f + 10);
                ty = popup[1] - c.slotY() * (popup[3] * 0.9f + 10);
            } else {
                tx = sw / 2f + c.slotX() * sw / 2f;
                ty = sh / 2f - c.slotY() * sh / 2f;
            }
            // gentle idle wobble so the crowd feels alive
            tx += (float) Math.sin(time * 0.05 + id * 1.3) * 1.5f;
            ty += (float) Math.cos(time * 0.06 + id * 0.7) * 1f;

            float[] p = POS.get(id);
            if (p == null) {
                p = new float[]{tx, ty, 0};
                POS.put(id, p);
            }
            p[0] += (tx - p[0]) * 0.18f;
            p[1] += (ty - p[1]) * 0.18f;
            p[2] = Math.min(p[2] + 1, 12);

            int size = Math.max(2, Math.round(SIZE * (0.4f + 0.6f * (p[2] / 12f)))); // pop in when it lands
            // a bit more visible while helping with a popup, faint while just resting
            RenderSystem.setShaderColor(1f, 1f, 1f, popup != null ? 0.9f : ALPHA);
            // yellow while resting, purple while helping in a crafting window
            Identifier tex = CursorEntityRenderer.textureFor(popup != null ? CursorEntity.CRAFT : CursorEntity.IDLE);
            ctx.drawTexture(tex, Math.round(p[0]), Math.round(p[1]), size, size, 0f, 0f, 16, 16, 16, 16);
        }
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f);
        if (extra > 0) {
            ctx.drawText(mc.textRenderer, "+" + extra, sw - 22, 6, 0x88FFFFFF, true);
        }
        ctx.getMatrices().pop();
        RenderSystem.disableBlend();
        POS.keySet().retainAll(seen);
    }
}
