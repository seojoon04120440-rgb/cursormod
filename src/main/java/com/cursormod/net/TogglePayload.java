package com.cursormod.net;

import com.cursormod.CursorMod;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.codec.PacketCodecs;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

/** Client -> server: a toggle key was pressed. option 0 = item pickup, 1 = auto gather, 2 = auto craft, 3 = auto attack. */
public record TogglePayload(int option) implements CustomPayload {
    public static final int PICKUP = 0;
    public static final int AUTO_GATHER = 1;
    public static final int AUTO_CRAFT = 2;
    public static final int AUTO_ATTACK = 3;

    public static final CustomPayload.Id<TogglePayload> ID =
            new CustomPayload.Id<>(Identifier.of(CursorMod.MOD_ID, "toggle"));
    public static final PacketCodec<RegistryByteBuf, TogglePayload> CODEC =
            PacketCodec.tuple(PacketCodecs.VAR_INT, TogglePayload::option, TogglePayload::new);

    @Override
    public Id<? extends CustomPayload> getId() {
        return ID;
    }
}
