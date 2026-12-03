package com.cursormod.client;

import com.cursormod.CursorMod;
import com.cursormod.net.CraftShowPayload;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.RenderTickCounter;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * The little crafting-table / furnace window from the video: it pops up right of the
 * crosshair, cursor sprites drop each ingredient into its slot, then drag the result
 * down to the hotbar. Purely visual - the server has already done the crafting.
 */
public final class CraftHud {
    private CraftHud() { }

    private static final int DURATION = 30;          // ticks per popup
    private static final ArrayDeque<CraftShowPayload> QUEUE = new ArrayDeque<>();
    private static CraftShowPayload current;
    private static int age;

    // vanilla-ish GUI colours
    private static final int PANEL = 0xFFC6C6C6, LIGHT = 0xFFFFFFFF, DARK = 0xFF555555, EDGE = 0xFF000000;
    private static final int SLOT = 0xFF8B8B8B, SLOT_DARK = 0xFF373737;

    // popup kinds (must match AutoCrafter)
    public static final int CRAFTING = 0, FURNACE = 1, BLAST_FURNACE = 2, SMOKER = 3,
            SMITHING = 4, ENCHANTING = 5, ANVIL = 6, BREWING = 7;

    private static int[] size(CraftShowPayload p) {
        return switch (p.kind()) {
            case FURNACE, BLAST_FURNACE, SMOKER -> new int[]{116, 72};
            case SMITHING, ENCHANTING, ANVIL -> {
                int n = Math.max(1, p.slots().size());
                yield new int[]{8 + n * 18 + (n - 1) * 8 + 10 + 22 + 10 + 26 + 8, 58};
            }
            case BREWING -> new int[]{116, 76};
            default -> new int[]{122, 68};
        };
    }

    /** Center of the popup while one is showing, else null (DockHud gathers cursors around it). */
    public static float[] activeCenter(int screenW, int screenH) {
        if (current == null) return null;
        int[] wh = size(current);
        int w = wh[0], h = wh[1];
        int x = screenW / 2 + 24;
        int y = screenH / 2 - h / 2 - 10;
        return new float[]{x + w / 2f, y + h / 2f, w, h};
    }

    public static void enqueue(CraftShowPayload p) {
        if (QUEUE.size() < 4) QUEUE.add(p);
    }

    public static void tick() {
        if (current != null && ++age >= DURATION) current = null;
        if (current == null && !QUEUE.isEmpty()) {
            current = QUEUE.poll();
            age = 0;
        }
    }

    public static void render(DrawContext ctx, RenderTickCounter counter) {
        CraftShowPayload p = current;
        if (p == null) return;
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.options.hudHidden || mc.currentScreen != null) return;
        float t = age + counter.getTickDelta(false);
        switch (p.kind()) {
            case FURNACE, BLAST_FURNACE, SMOKER -> renderFurnace(ctx, mc, p, t);
            case SMITHING -> renderRow(ctx, mc, p, t, "container.upgrade", Items.SMITHING_TABLE);
            case ENCHANTING -> renderRow(ctx, mc, p, t, "container.enchant", Items.ENCHANTING_TABLE);
            case ANVIL -> renderRow(ctx, mc, p, t, "container.repair", Items.ANVIL);
            case BREWING -> renderBrewing(ctx, mc, p, t);
            default -> renderCrafting(ctx, mc, p, t);
        }
    }

    // ------------------------------------------------------------------ crafting table

    private static void renderCrafting(DrawContext ctx, MinecraftClient mc, CraftShowPayload p, float t) {
        int w = 122, h = 68;
        int x = ctx.getScaledWindowWidth() / 2 + 24;
        int y = ctx.getScaledWindowHeight() / 2 - h / 2 - 10;
        float pop = popScale(t);

        ctx.getMatrices().push();
        ctx.getMatrices().translate(x + w / 2f, y + h / 2f, 0);
        ctx.getMatrices().scale(pop, pop, 1);
        ctx.getMatrices().translate(-(x + w / 2f), -(y + h / 2f), 0);

        panel(ctx, x, y, w, h);
        ctx.drawText(mc.textRenderer, Text.translatable("container.crafting"), x + 7, y + 5, 0x404040, false);

        int gx = x + 7, gy = y + 16;
        int[] sx = new int[9], sy = new int[9];
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < 9; i++) {
            sx[i] = gx + (i % 3) * 18;
            sy[i] = gy + (i / 3) * 18;
            slot(ctx, sx[i], sy[i]);
            if (i < p.slots().size() && !p.slots().get(i).isEmpty()) order.add(i);
        }
        int ax = x + 66, ay = gy + 19;
        float fillEnd = 3 + order.size() * per(order.size());
        arrow(ctx, ax, ay, t >= fillEnd ? 1f : 0f);
        int rx = x + 96, ry = gy + 14;
        bigSlot(ctx, rx, ry);

        // ingredients appear one by one as the cursor drops them in
        for (int k = 0; k < order.size(); k++) {
            int i = order.get(k);
            if (t >= appear(k, order.size())) item(ctx, mc.textRenderer, p.slots().get(i), sx[i] + 1, sy[i] + 1);
        }

        float resultAt = fillEnd + 3, dragAt = resultAt + 6;
        // cursor path: from bottom-right -> each slot -> result slot -> hotbar
        List<float[]> path = new ArrayList<>();
        path.add(new float[]{0, x + w + 30, y + h + 20});
        for (int k = 0; k < order.size(); k++) {
            int i = order.get(k);
            path.add(new float[]{appear(k, order.size()), sx[i] + 9, sy[i] + 9});
        }
        path.add(new float[]{resultAt, rx + 13, ry + 13});
        path.add(new float[]{dragAt, rx + 13, ry + 13});
        int hotbarX = ctx.getScaledWindowWidth() / 2, hotbarY = ctx.getScaledWindowHeight() - 12;
        path.add(new float[]{DURATION, hotbarX, hotbarY});

        ctx.getMatrices().pop();

        float[] cur = along(path, t);
        if (t >= resultAt && t < dragAt) {
            itemScaled(ctx, mc.textRenderer, p.result(), x, y, w, h, pop, rx + 5, ry + 5);
        } else if (t >= dragAt) {
            item(ctx, mc.textRenderer, p.result(), (int) cur[0] - 4, (int) cur[1] - 4);
        }
        cursors(ctx, p.tier(), path, t);
    }

    // ------------------------------------------------------------------ furnace

    private static void renderFurnace(DrawContext ctx, MinecraftClient mc, CraftShowPayload p, float t) {
        int w = 116, h = 72;
        int x = ctx.getScaledWindowWidth() / 2 + 24;
        int y = ctx.getScaledWindowHeight() / 2 - h / 2 - 10;
        float pop = popScale(t);

        ctx.getMatrices().push();
        ctx.getMatrices().translate(x + w / 2f, y + h / 2f, 0);
        ctx.getMatrices().scale(pop, pop, 1);
        ctx.getMatrices().translate(-(x + w / 2f), -(y + h / 2f), 0);

        panel(ctx, x, y, w, h);
        String title = p.kind() == BLAST_FURNACE ? "container.blast_furnace"
                : p.kind() == SMOKER ? "container.smoker" : "container.furnace";
        ctx.drawText(mc.textRenderer, Text.translatable(title), x + 7, y + 5, 0x404040, false);

        int inX = x + 22, inY = y + 16, fuelX = x + 22, fuelY = y + 50, outX = x + 80, outY = y + 30;
        slot(ctx, inX, inY);
        slot(ctx, fuelX, fuelY);
        bigSlot(ctx, outX - 4, outY - 4);

        ItemStack input = p.slots().size() > 0 ? p.slots().get(0) : ItemStack.EMPTY;
        ItemStack fuel = p.slots().size() > 1 ? p.slots().get(1) : ItemStack.EMPTY;
        float inAt = 4, fuelAt = 8, burnFrom = 10, burnTo = 20, resultAt = 20, dragAt = 24;

        if (t >= inAt && (t < burnTo)) item(ctx, mc.textRenderer, input, inX + 1, inY + 1);
        if (t >= fuelAt) item(ctx, mc.textRenderer, fuel, fuelX + 1, fuelY + 1);
        // flame between input and fuel
        if (t >= burnFrom) flame(ctx, inX + 3, y + 35, t);
        float progress = clamp((t - burnFrom) / (burnTo - burnFrom));
        arrow(ctx, x + 48, outY + 1, progress);

        ctx.getMatrices().pop();

        List<float[]> path = new ArrayList<>();
        path.add(new float[]{0, x + w + 30, y + h + 20});
        path.add(new float[]{inAt, inX + 9, inY + 9});
        path.add(new float[]{fuelAt, fuelX + 9, fuelY + 9});
        path.add(new float[]{resultAt, outX + 9, outY + 9});
        path.add(new float[]{dragAt, outX + 9, outY + 9});
        path.add(new float[]{DURATION, ctx.getScaledWindowWidth() / 2f, ctx.getScaledWindowHeight() - 12});
        float[] cur = along(path, t);

        if (t >= resultAt && t < dragAt) item(ctx, mc.textRenderer, p.result(), outX + 1, outY + 1);
        else if (t >= dragAt) item(ctx, mc.textRenderer, p.result(), (int) cur[0] - 4, (int) cur[1] - 4);
        cursors(ctx, p.tier(), path, t);
    }

    // ------------------------------------------------------------------ smithing / enchanting / anvil

    /** Inputs in a row ("A + B + C") -> arrow -> result, with the block's icon in the corner. */
    private static void renderRow(DrawContext ctx, MinecraftClient mc, CraftShowPayload p, float t,
                                  String titleKey, Item icon) {
        int[] wh = size(p);
        int w = wh[0], h = wh[1];
        int x = ctx.getScaledWindowWidth() / 2 + 24;
        int y = ctx.getScaledWindowHeight() / 2 - h / 2 - 10;
        float pop = popScale(t);
        int n = p.slots().size();

        ctx.getMatrices().push();
        ctx.getMatrices().translate(x + w / 2f, y + h / 2f, 0);
        ctx.getMatrices().scale(pop, pop, 1);
        ctx.getMatrices().translate(-(x + w / 2f), -(y + h / 2f), 0);

        panel(ctx, x, y, w, h);
        ctx.drawText(mc.textRenderer, Text.translatable(titleKey), x + 7, y + 5, 0x404040, false);
        ctx.drawItem(new ItemStack(icon), x + w - 21, y + 3);

        int sy = y + 26;
        int[] sx = new int[n];
        for (int i = 0; i < n; i++) {
            sx[i] = x + 8 + i * 26;
            slot(ctx, sx[i], sy);
            if (i > 0) ctx.drawText(mc.textRenderer, "+", sx[i] - 6, sy + 5, 0x404040, false);
        }
        float per = 3f;
        float fillEnd = 3 + n * per;
        int ax = x + 8 + n * 18 + (n - 1) * 8 + 10;
        arrow(ctx, ax, sy + 1, clamp((t - fillEnd) / 6f));
        int rx = ax + 22 + 10, ry = sy - 4;
        bigSlot(ctx, rx, ry);
        for (int i = 0; i < n; i++) {
            if (t >= 3 + (i + 1) * per && t < fillEnd + 6) item(ctx, mc.textRenderer, p.slots().get(i), sx[i] + 1, sy + 1);
        }
        if (p.kind() == ENCHANTING && t >= fillEnd && t < fillEnd + 6) {
            // a few purple glyph sparks while the table works
            for (int k = 0; k < 6; k++) {
                int gx = sx[0] + 2 + (int) ((k * 37 + t * 9) % 40);
                int gy = sy - 6 + (int) ((k * 13 + t * 5) % 30);
                ctx.fill(gx, gy, gx + 2, gy + 2, 0xFFB57BFF);
            }
        }
        ctx.getMatrices().pop();

        float resultAt = fillEnd + 6, dragAt = resultAt + 6;
        List<float[]> path = new ArrayList<>();
        path.add(new float[]{0, x + w + 30, y + h + 20});
        for (int i = 0; i < n; i++) path.add(new float[]{3 + (i + 1) * per, sx[i] + 9, sy + 9});
        path.add(new float[]{resultAt, rx + 13, ry + 13});
        path.add(new float[]{dragAt, rx + 13, ry + 13});
        path.add(new float[]{DURATION, ctx.getScaledWindowWidth() / 2f, ctx.getScaledWindowHeight() - 12});
        float[] cur = along(path, t);
        if (t >= resultAt && t < dragAt) itemScaled(ctx, mc.textRenderer, p.result(), x, y, w, h, pop, rx + 5, ry + 5);
        else if (t >= dragAt) item(ctx, mc.textRenderer, p.result(), (int) cur[0] - 4, (int) cur[1] - 4);
        cursors(ctx, p.tier(), path, t);
    }

    // ------------------------------------------------------------------ brewing stand

    /** slots: [0] ingredient, [1] blaze powder, [2..] water bottles. */
    private static void renderBrewing(DrawContext ctx, MinecraftClient mc, CraftShowPayload p, float t) {
        int[] wh = size(p);
        int w = wh[0], h = wh[1];
        int x = ctx.getScaledWindowWidth() / 2 + 24;
        int y = ctx.getScaledWindowHeight() / 2 - h / 2 - 10;
        float pop = popScale(t);

        ctx.getMatrices().push();
        ctx.getMatrices().translate(x + w / 2f, y + h / 2f, 0);
        ctx.getMatrices().scale(pop, pop, 1);
        ctx.getMatrices().translate(-(x + w / 2f), -(y + h / 2f), 0);

        panel(ctx, x, y, w, h);
        ctx.drawText(mc.textRenderer, Text.translatable("container.brewing"), x + 7, y + 5, 0x404040, false);

        int ingX = x + 49, ingY = y + 16, fuelX = x + 10, fuelY = y + 16;
        int[][] bottle = {{x + 26, y + 50}, {x + 49, y + 54}, {x + 72, y + 50}};
        slot(ctx, ingX, ingY);
        slot(ctx, fuelX, fuelY);
        for (int[] b : bottle) slot(ctx, b[0], b[1]);

        ItemStack ing = p.slots().size() > 0 ? p.slots().get(0) : ItemStack.EMPTY;
        ItemStack fuel = p.slots().size() > 1 ? p.slots().get(1) : ItemStack.EMPTY;
        int bottles = Math.max(0, Math.min(3, p.slots().size() - 2));
        float ingAt = 4, fuelAt = 7, brewFrom = 10 + bottles * 2, brewTo = brewFrom + 9;

        if (t >= ingAt && t < brewTo) item(ctx, mc.textRenderer, ing, ingX + 1, ingY + 1);
        if (t >= fuelAt) item(ctx, mc.textRenderer, fuel, fuelX + 1, fuelY + 1);
        // bubbles column + progress bar
        float prog = clamp((t - brewFrom) / (brewTo - brewFrom));
        ctx.fill(x + 94, y + 16, x + 100, y + 46, 0xFF8B8B8B);
        ctx.fill(x + 94, y + 16, x + 100, y + 16 + Math.round(30 * prog), 0xFFFFFFFF);
        if (prog > 0 && prog < 1) {
            for (int k = 0; k < 3; k++) {
                int by = y + 44 - (int) ((t * 3 + k * 9) % 26);
                ctx.fill(ingX + 5 + k * 3, by, ingX + 7 + k * 3, by + 2, 0xFFE8E8FF);
            }
        }
        ItemStack done = p.result().copyWithCount(1);
        for (int i = 0; i < bottles; i++) {
            ItemStack b = p.slots().get(2 + i);
            if (t >= brewTo) item(ctx, mc.textRenderer, done, bottle[i][0] + 1, bottle[i][1] + 1);
            else if (t >= 9 + i * 2) item(ctx, mc.textRenderer, b, bottle[i][0] + 1, bottle[i][1] + 1);
        }
        ctx.getMatrices().pop();

        float dragAt = Math.min(DURATION - 3, brewTo + 2);
        List<float[]> path = new ArrayList<>();
        path.add(new float[]{0, x + w + 30, y + h + 20});
        path.add(new float[]{ingAt, ingX + 9, ingY + 9});
        path.add(new float[]{fuelAt, fuelX + 9, fuelY + 9});
        for (int i = 0; i < bottles; i++) path.add(new float[]{9 + i * 2, bottle[i][0] + 9, bottle[i][1] + 9});
        path.add(new float[]{dragAt, bottle[1][0] + 9, bottle[1][1] + 9});
        path.add(new float[]{DURATION, ctx.getScaledWindowWidth() / 2f, ctx.getScaledWindowHeight() - 12});
        float[] cur = along(path, t);
        if (t >= dragAt) item(ctx, mc.textRenderer, p.result(), (int) cur[0] - 4, (int) cur[1] - 4);
        cursors(ctx, p.tier(), path, t);
    }

    // ------------------------------------------------------------------ timing helpers

    private static float per(int n) {
        return n <= 0 ? 0 : Math.min(2.5f, 12f / n);
    }

    private static float appear(int k, int n) {
        return 3 + (k + 1) * per(n);
    }

    private static float popScale(float t) {
        if (t < 3) return 0.6f + 0.4f * (t / 3f);
        if (t > DURATION - 3) return Math.max(0.6f, 1f - 0.4f * ((t - (DURATION - 3)) / 3f));
        return 1f;
    }

    private static float clamp(float v) {
        return Math.max(0f, Math.min(1f, v));
    }

    /** Position along a list of {time, x, y} waypoints with smooth easing. */
    private static float[] along(List<float[]> path, float t) {
        float[] prev = path.get(0);
        for (int i = 1; i < path.size(); i++) {
            float[] next = path.get(i);
            if (t <= next[0]) {
                float span = Math.max(0.001f, next[0] - prev[0]);
                float f = clamp((t - prev[0]) / span);
                f = f * f * (3 - 2 * f);
                return new float[]{prev[1] + (next[1] - prev[1]) * f, prev[2] + (next[2] - prev[2]) * f};
            }
            prev = next;
        }
        return new float[]{prev[1], prev[2]};
    }

    // ------------------------------------------------------------------ drawing helpers

    private static Identifier cursorTexture(int tier) {
        // purple = cursors working inside a GUI, as in the video
        return CursorEntityRenderer.textureFor(com.cursormod.CursorEntity.CRAFT);
    }

    /** The lead cursor plus two followers, so it looks like a small crowd is working. */
    private static void cursors(DrawContext ctx, int tier, List<float[]> path, float t) {
        Identifier tex = cursorTexture(tier);
        float[][] offsets = {{0, 0, 0}, {2.0f, 7, 5}, {3.5f, -6, 8}};
        ctx.getMatrices().push();
        ctx.getMatrices().translate(0, 0, 400);
        for (float[] o : offsets) {
            float[] pos = along(path, Math.max(0, t - o[0]));
            int px = Math.round(pos[0] + o[1]), py = Math.round(pos[1] + o[2]);
            ctx.drawTexture(tex, px, py, 14, 14, 0f, 0f, 16, 16, 16, 16);
        }
        ctx.getMatrices().pop();
    }

    private static void panel(DrawContext ctx, int x, int y, int w, int h) {
        ctx.fill(x - 1, y - 1, x + w + 1, y + h + 1, EDGE);
        ctx.fill(x, y, x + w, y + h, PANEL);
        ctx.fill(x, y, x + w - 1, y + 1, LIGHT);
        ctx.fill(x, y, x + 1, y + h - 1, LIGHT);
        ctx.fill(x + 1, y + h - 1, x + w, y + h, DARK);
        ctx.fill(x + w - 1, y + 1, x + w, y + h, DARK);
    }

    private static void slot(DrawContext ctx, int x, int y) {
        ctx.fill(x, y, x + 18, y + 18, SLOT);
        ctx.fill(x, y, x + 17, y + 1, SLOT_DARK);
        ctx.fill(x, y, x + 1, y + 17, SLOT_DARK);
        ctx.fill(x + 1, y + 17, x + 18, y + 18, LIGHT);
        ctx.fill(x + 17, y + 1, x + 18, y + 18, LIGHT);
    }

    private static void bigSlot(DrawContext ctx, int x, int y) {
        ctx.fill(x, y, x + 26, y + 26, SLOT);
        ctx.fill(x, y, x + 25, y + 1, SLOT_DARK);
        ctx.fill(x, y, x + 1, y + 25, SLOT_DARK);
        ctx.fill(x + 1, y + 25, x + 26, y + 26, LIGHT);
        ctx.fill(x + 25, y + 1, x + 26, y + 26, LIGHT);
    }

    /** Grey arrow; the white part grows with progress (0..1). */
    private static void arrow(DrawContext ctx, int x, int y, float progress) {
        int len = 22;
        int filled = Math.round(len * clamp(progress));
        for (int i = 0; i < len; i++) {
            int col = i < filled ? 0xFFFFFFFF : 0xFF8B8B8B;
            int half = i < 15 ? 2 : (len - i);          // shaft, then the arrow head
            if (i >= 15) half = Math.max(0, 7 - (i - 15));
            ctx.fill(x + i, y + 8 - half, x + i + 1, y + 8 + half + 1, col);
        }
    }

    private static void flame(DrawContext ctx, int x, int y, float t) {
        int flicker = ((int) (t * 2)) % 2;
        ctx.fill(x + 3, y + 2 + flicker, x + 11, y + 12, 0xFFE05A10);
        ctx.fill(x + 5, y + 4 + flicker, x + 9, y + 12, 0xFFFFC020);
        ctx.fill(x + 6, y + flicker, x + 8, y + 4 + flicker, 0xFFE05A10);
    }

    private static void item(DrawContext ctx, TextRenderer tr, ItemStack stack, int x, int y) {
        if (stack.isEmpty()) return;
        ctx.drawItem(stack, x, y);
        ctx.drawItemInSlot(tr, stack, x, y);
    }

    /** Draws an item inside the popped (scaled) panel coordinate space. */
    private static void itemScaled(DrawContext ctx, TextRenderer tr, ItemStack stack,
                                   int x, int y, int w, int h, float pop, int ix, int iy) {
        ctx.getMatrices().push();
        ctx.getMatrices().translate(x + w / 2f, y + h / 2f, 0);
        ctx.getMatrices().scale(pop, pop, 1);
        ctx.getMatrices().translate(-(x + w / 2f), -(y + h / 2f), 0);
        item(ctx, tr, stack, ix, iy);
        ctx.getMatrices().pop();
    }
}
