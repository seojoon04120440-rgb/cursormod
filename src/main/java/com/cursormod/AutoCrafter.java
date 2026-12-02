package com.cursormod;

import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ArmorItem;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.recipe.CraftingRecipe;
import net.minecraft.recipe.Ingredient;
import net.minecraft.recipe.RecipeEntry;
import net.minecraft.recipe.RecipeType;
import net.minecraft.registry.Registries;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.registry.tag.TagKey;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;

import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * What the cursors craft when the player stands near a crafting table:
 * a fixed progression (planks -> sticks -> better tools -> armor -> eyes of ender),
 * using the game's own recipes so ingredient variants just work.
 */
public final class AutoCrafter {
    private AutoCrafter() { }

    private static final Item[] PICKAXES = {Items.DIAMOND_PICKAXE, Items.IRON_PICKAXE, Items.STONE_PICKAXE, Items.WOODEN_PICKAXE};
    private static final Item[] SWORDS = {Items.DIAMOND_SWORD, Items.IRON_SWORD, Items.STONE_SWORD, Items.WOODEN_SWORD};
    private static final Item[] AXES = {Items.DIAMOND_AXE, Items.IRON_AXE, Items.STONE_AXE, Items.WOODEN_AXE};
    private static final Item[][] ARMOR = {
            {Items.DIAMOND_HELMET, Items.IRON_HELMET},
            {Items.DIAMOND_CHESTPLATE, Items.IRON_CHESTPLATE},
            {Items.DIAMOND_LEGGINGS, Items.IRON_LEGGINGS},
            {Items.DIAMOND_BOOTS, Items.IRON_BOOTS}};

    private static final Map<Item, Item> SMELT = Map.ofEntries(
            Map.entry(Items.RAW_IRON, Items.IRON_INGOT),
            Map.entry(Items.RAW_GOLD, Items.GOLD_INGOT),
            Map.entry(Items.RAW_COPPER, Items.COPPER_INGOT),
            Map.entry(Items.IRON_ORE, Items.IRON_INGOT),
            Map.entry(Items.GOLD_ORE, Items.GOLD_INGOT),
            Map.entry(Items.ANCIENT_DEBRIS, Items.NETHERITE_SCRAP),
            Map.entry(Items.BEEF, Items.COOKED_BEEF),
            Map.entry(Items.PORKCHOP, Items.COOKED_PORKCHOP),
            Map.entry(Items.CHICKEN, Items.COOKED_CHICKEN),
            Map.entry(Items.MUTTON, Items.COOKED_MUTTON),
            Map.entry(Items.COD, Items.COOKED_COD),
            Map.entry(Items.SALMON, Items.COOKED_SALMON),
            Map.entry(Items.POTATO, Items.BAKED_POTATO));

    /** Crafts the single most useful next item. Returns its name, or null if nothing was craftable. */
    public static Text craftNext(ServerPlayerEntity p) {
        ItemStack r;

        if (countTag(p, ItemTags.PLANKS) < 12 && countTag(p, ItemTags.LOGS) > 0
                && (r = craft(p, s -> s.isIn(ItemTags.PLANKS))) != null) return r.getName();
        if (count(p, Items.STICK) < 8 && (r = craftItem(p, Items.STICK)) != null) return r.getName();

        if ((r = upgrade(p, PICKAXES)) != null) return r.getName();
        if ((r = upgrade(p, SWORDS)) != null) return r.getName();
        if ((r = upgrade(p, AXES)) != null) return r.getName();

        if (count(p, Items.FURNACE) == 0 && (r = craftItem(p, Items.FURNACE)) != null) return r.getName();
        if (count(p, Items.TORCH) < 16 && (r = craftItem(p, Items.TORCH)) != null) return r.getName();
        if (count(p, Items.BUCKET) + count(p, Items.WATER_BUCKET) + count(p, Items.LAVA_BUCKET) == 0
                && (r = craftItem(p, Items.BUCKET)) != null) return r.getName();
        if (count(p, Items.FLINT_AND_STEEL) == 0 && (r = craftItem(p, Items.FLINT_AND_STEEL)) != null) return r.getName();

        for (Item[] options : ARMOR) {
            if ((r = armorUpgrade(p, options)) != null) return r.getName();
        }

        if (count(p, Items.NETHERITE_SCRAP) >= 4 && (r = craftItem(p, Items.NETHERITE_INGOT)) != null) return r.getName();
        if (count(p, Items.BLAZE_POWDER) < 2 && (r = craftItem(p, Items.BLAZE_POWDER)) != null) return r.getName();
        if (count(p, Items.ENDER_EYE) < 12 && (r = craftItem(p, Items.ENDER_EYE)) != null) return r.getName();
        return null;
    }

    /** Smelts up to 8 items of one stack, paying with coal / charcoal / wood. */
    public static Text smelt(ServerPlayerEntity p, int[] fuelBudget) {
        PlayerInventory inv = p.getInventory();
        for (int i = 0; i < PlayerInventory.MAIN_SIZE; i++) {
            ItemStack s = inv.getStack(i);
            Item out = SMELT.get(s.getItem());
            if (out == null) continue;
            int n = Math.min(8, s.getCount());
            while (fuelBudget[0] < n) {
                if (remove(p, Items.COAL, 1) || remove(p, Items.CHARCOAL, 1)) fuelBudget[0] += 8;
                else if (removeTag(p, ItemTags.LOGS) || removeTag(p, ItemTags.PLANKS)) fuelBudget[0] += 1;
                else break;
            }
            n = Math.min(n, fuelBudget[0]);
            if (n <= 0) return null;
            fuelBudget[0] -= n;
            s.decrement(n);
            ItemStack result = new ItemStack(out, n);
            Text name = result.getName();
            SwarmController.give(p, result);
            return name;
        }
        return null;
    }

    // ------------------------------------------------------------------ progression helpers

    private static ItemStack upgrade(ServerPlayerEntity p, Item[] ladder) {
        int have = -1;
        for (int i = 0; i < ladder.length; i++) {
            if (count(p, ladder[i]) > 0) { have = i; break; }
        }
        int limit = have == -1 ? ladder.length : have; // only strictly better items
        for (int i = 0; i < limit; i++) {
            ItemStack r = craftItem(p, ladder[i]);
            if (r != null) return r;
        }
        return null;
    }

    private static ItemStack armorUpgrade(ServerPlayerEntity p, Item[] options) {
        for (int i = 0; i < options.length; i++) {
            Item item = options[i];
            if (!(item instanceof ArmorItem armor)) continue;
            EquipmentSlot slot = armor.getSlotType();
            int current = armorRank(p.getEquippedStack(slot).getItem());
            if (armorRank(item) <= current) return null;
            if (count(p, item) > 0) return null; // already crafted, not yet worn
            ItemStack r = craftItem(p, item);
            if (r != null) {
                // put it on right away
                int idx = findSlot(p, item);
                if (idx >= 0) {
                    ItemStack crafted = p.getInventory().removeStack(idx);
                    ItemStack old = p.getEquippedStack(slot);
                    p.equipStack(slot, crafted);
                    if (!old.isEmpty()) SwarmController.give(p, old);
                }
                return r;
            }
        }
        return null;
    }

    private static int armorRank(Item item) {
        String id = Registries.ITEM.getId(item).getPath();
        if (id.startsWith("netherite_")) return 5;
        if (id.startsWith("diamond_")) return 4;
        if (id.startsWith("iron_")) return 3;
        if (id.startsWith("chainmail_") || id.startsWith("golden_")) return 2;
        if (id.startsWith("leather_") || id.startsWith("turtle_")) return 1;
        return 0;
    }

    // ------------------------------------------------------------------ crafting core

    private static ItemStack craftItem(ServerPlayerEntity p, Item item) {
        return craft(p, s -> s.isOf(item));
    }

    /** Finds a crafting recipe whose result matches and whose ingredients the inventory holds; crafts it once. */
    private static ItemStack craft(ServerPlayerEntity p, Predicate<ItemStack> wanted) {
        var server = p.getServer();
        if (server == null) return null;
        List<RecipeEntry<CraftingRecipe>> recipes = server.getRecipeManager().listAllOfType(RecipeType.CRAFTING);
        for (RecipeEntry<CraftingRecipe> entry : recipes) {
            CraftingRecipe recipe = entry.value();
            ItemStack result = recipe.getResult(p.getRegistryManager());
            if (result.isEmpty() || !wanted.test(result)) continue;
            List<Ingredient> ings = recipe.getIngredients();
            if (ings.isEmpty()) continue;
            if (consume(p.getInventory(), ings, false)) {
                consume(p.getInventory(), ings, true);
                ItemStack out = result.copy();
                ItemStack report = out.copy();
                SwarmController.give(p, out);
                return report;
            }
        }
        return null;
    }

    private static boolean consume(PlayerInventory inv, List<Ingredient> ings, boolean apply) {
        int[] used = new int[PlayerInventory.MAIN_SIZE];
        for (Ingredient ing : ings) {
            if (ing.isEmpty()) continue;
            boolean found = false;
            for (int i = 0; i < PlayerInventory.MAIN_SIZE; i++) {
                ItemStack s = inv.getStack(i);
                if (!s.isEmpty() && s.getCount() - used[i] > 0 && ing.test(s)) {
                    used[i]++;
                    found = true;
                    break;
                }
            }
            if (!found) return false;
        }
        if (apply) {
            for (int i = 0; i < used.length; i++) {
                if (used[i] > 0) inv.getStack(i).decrement(used[i]);
            }
        }
        return true;
    }

    // ------------------------------------------------------------------ inventory helpers

    public static int count(ServerPlayerEntity p, Item item) {
        PlayerInventory inv = p.getInventory();
        int n = 0;
        for (int i = 0; i < inv.size(); i++) {
            ItemStack s = inv.getStack(i);
            if (s.isOf(item)) n += s.getCount();
        }
        return n;
    }

    private static int countTag(ServerPlayerEntity p, TagKey<Item> tag) {
        PlayerInventory inv = p.getInventory();
        int n = 0;
        for (int i = 0; i < PlayerInventory.MAIN_SIZE; i++) {
            ItemStack s = inv.getStack(i);
            if (s.isIn(tag)) n += s.getCount();
        }
        return n;
    }

    private static int findSlot(ServerPlayerEntity p, Item item) {
        PlayerInventory inv = p.getInventory();
        for (int i = 0; i < PlayerInventory.MAIN_SIZE; i++) {
            if (inv.getStack(i).isOf(item)) return i;
        }
        return -1;
    }

    public static boolean remove(ServerPlayerEntity p, Item item, int amount) {
        if (count(p, item) < amount) return false;
        PlayerInventory inv = p.getInventory();
        for (int i = 0; i < inv.size() && amount > 0; i++) {
            ItemStack s = inv.getStack(i);
            if (s.isOf(item)) {
                int take = Math.min(amount, s.getCount());
                s.decrement(take);
                amount -= take;
            }
        }
        return true;
    }

    private static boolean removeTag(ServerPlayerEntity p, TagKey<Item> tag) {
        PlayerInventory inv = p.getInventory();
        for (int i = 0; i < PlayerInventory.MAIN_SIZE; i++) {
            ItemStack s = inv.getStack(i);
            if (s.isIn(tag)) { s.decrement(1); return true; }
        }
        return false;
    }
}
