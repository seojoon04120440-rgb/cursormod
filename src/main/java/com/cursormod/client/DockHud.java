package com.cursormod.client;

import com.cursormod.CursorEntity;
import com.cursormod.CursorMod;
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
        ctx.getMatrices().push();
        ctx.getMatrices().translate(0, 0, 350);
        for (Entity e : mc.world.getEntities()) {
            if (!(e instanceof CursorEntity c) || !c.isDocked() || c.getOwnerId() != me) continue;
            int id = c.getId();
            seen.add(id);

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
            tx += (float) Math.sin(time * 0.07 + id * 1.3) * 3f;
            ty += (float) Math.cos(time * 0.09 + id * 0.7) * 2f;

            float[] p = POS.get(id);
            if (p == null) {
                p = new float[]{tx, ty, 0};
                POS.put(id, p);
            }
            p[0] += (tx - p[0]) * 0.18f;
            p[1] += (ty - p[1]) * 0.18f;
            p[2] = Math.min(p[2] + 1, 12);

            int size = Math.max(2, Math.round(12 * (0.4f + 0.6f * (p[2] / 12f)))); // pop in when it lands
            Identifier tex = Identifier.of(CursorMod.MOD_ID,
                    "textures/entity/cursor_" + Math.max(0, Math.min(5, c.getTier())) + ".png");
            ctx.drawTexture(tex, Math.round(p[0]), Math.round(p[1]), size, size, 0f, 0f, 16, 16, 16, 16);
        }
        ctx.getMatrices().pop();
        POS.keySet().retainAll(seen);
    }
}
