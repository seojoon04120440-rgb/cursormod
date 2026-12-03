package com.cursormod;

import net.minecraft.server.MinecraftServer;
import net.minecraft.util.WorldSavePath;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Per-player toggles (auto gather, item pickup, auto craft, auto attack), saved in the world folder as cursormod_settings.txt. */
public final class Settings {
    private Settings() { }

    private static final Map<UUID, boolean[]> DATA = new HashMap<>();
    private static Path file;

    public static void load(MinecraftServer server) {
        DATA.clear();
        file = server.getSavePath(WorldSavePath.ROOT).resolve("cursormod_settings.txt");
        if (!Files.exists(file)) return;
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                String[] parts = line.trim().split(" ");
                if (parts.length < 3) continue;
                try {
                    boolean craft = parts.length < 4 || Boolean.parseBoolean(parts[3]);
                    boolean attack = parts.length < 5 || Boolean.parseBoolean(parts[4]);
                    DATA.put(UUID.fromString(parts[0]),
                            new boolean[]{Boolean.parseBoolean(parts[1]), Boolean.parseBoolean(parts[2]), craft, attack});
                } catch (IllegalArgumentException ignored) {
                }
            }
        } catch (IOException e) {
            CursorMod.LOGGER.warn("Could not read {}", file, e);
        }
    }

    public static void unload() {
        DATA.clear();
        file = null;
    }

    public static boolean[] get(UUID id) {
        return DATA.get(id);
    }

    public static void put(UUID id, boolean autoGather, boolean pickup, boolean craft, boolean attack) {
        DATA.put(id, new boolean[]{autoGather, pickup, craft, attack});
        if (file == null) return;
        List<String> lines = new ArrayList<>();
        DATA.forEach((k, v) -> lines.add(k + " " + v[0] + " " + v[1] + " " + v[2] + " " + v[3]));
        try {
            Files.write(file, lines, StandardCharsets.UTF_8);
        } catch (IOException e) {
            CursorMod.LOGGER.warn("Could not write {}", file, e);
        }
    }
}
