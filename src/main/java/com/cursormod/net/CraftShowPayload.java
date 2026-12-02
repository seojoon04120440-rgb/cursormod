package com.cursormod.net;

import com.cursormod.CursorMod;
import net.minecraft.item.ItemStack;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

import java.util.ArrayList;
import java.util.List;

/**
 * Server -> client: "the cursors just crafted / smelted this, show the little GUI".
 * kind 0 = crafting grid (9 slots), kind 1 = furnace (slot 0 input, slot 1 fuel).
 */
public record CraftShowPayload(int kind, int tier, List<ItemStack> slots, ItemStack result) implements CustomPayload {
    public static final CustomPayload.Id<CraftShowPayload> ID =
            new CustomPayload.Id<>(Identifier.of(CursorMod.MOD_ID, "craft_show"));
    public static final PacketCodec<RegistryByteBuf, CraftShowPayload> CODEC =
            PacketCodec.of(CraftShowPayload::write, CraftShowPayload::read);

    private void write(RegistryByteBuf buf) {
        buf.writeVarInt(kind);
        buf.writeVarInt(tier);
        buf.writeVarInt(slots.size());
        for (ItemStack s : slots) ItemStack.OPTIONAL_PACKET_CODEC.encode(buf, s);
        ItemStack.OPTIONAL_PACKET_CODEC.encode(buf, result);
    }

    private static CraftShowPayload read(RegistryByteBuf buf) {
        int kind = buf.readVarInt();
        int tier = buf.readVarInt();
        int n = Math.min(buf.readVarInt(), 9);
        List<ItemStack> slots = new ArrayList<>(n);
        for (int i = 0; i < n; i++) slots.add(ItemStack.OPTIONAL_PACKET_CODEC.decode(buf));
        ItemStack result = ItemStack.OPTIONAL_PACKET_CODEC.decode(buf);
        return new CraftShowPayload(kind, tier, slots, result);
    }

    @Override
    public Id<? extends CustomPayload> getId() {
        return ID;
    }
}
