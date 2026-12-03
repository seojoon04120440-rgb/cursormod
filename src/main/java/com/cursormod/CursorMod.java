package com.cursormod;

import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import com.cursormod.net.CraftShowPayload;
import com.cursormod.net.TogglePayload;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.SpawnGroup;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Identifier;
import net.minecraft.util.TypedActionResult;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public class CursorMod implements ModInitializer {
    public static final String MOD_ID = "cursormod";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    public static final EntityType<CursorEntity> CURSOR = Registry.register(
            Registries.ENTITY_TYPE,
            Identifier.of(MOD_ID, "cursor"),
            EntityType.Builder.<CursorEntity>create(CursorEntity::new, SpawnGroup.MISC)
                    .dimensions(0.25f, 0.25f)
                    .maxTrackingRange(10)
                    .trackingTickInterval(1)
                    .makeFireImmune()
                    .disableSaving()
                    .disableSummon()
                    .build("cursor"));

    private static final Map<UUID, SwarmController> SWARMS = new HashMap<>();

    public static SwarmController swarm(ServerPlayerEntity player) {
        return SWARMS.computeIfAbsent(player.getUuid(), SwarmController::new);
    }

    @Override
    public void onInitialize() {
        PayloadTypeRegistry.playS2C().register(CraftShowPayload.ID, CraftShowPayload.CODEC);
        PayloadTypeRegistry.playC2S().register(TogglePayload.ID, TogglePayload.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(TogglePayload.ID, (payload, context) -> {
            ServerPlayerEntity p = context.player();
            context.server().execute(() -> {
                SwarmController s = swarm(p);
                if (payload.option() == TogglePayload.PICKUP) s.setPickup(p, !s.pickupItems);
                else if (payload.option() == TogglePayload.AUTO_GATHER) s.setAutoGather(p, !s.autoGather);
                else if (payload.option() == TogglePayload.AUTO_CRAFT) s.setAutoCraft(p, !s.autoCraft);
                else if (payload.option() == TogglePayload.AUTO_ATTACK) s.setAutoAttack(p, !s.autoAttack);
            });
        });

        ServerTickEvents.END_SERVER_TICK.register(CursorMod::tickServer);
        ServerLifecycleEvents.SERVER_STARTED.register(Settings::load);
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            SWARMS.values().forEach(SwarmController::removeAll);
            SWARMS.clear();
            Settings.unload();
        });

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            SwarmController s = SWARMS.remove(handler.getPlayer().getUuid());
            if (s != null) s.removeAll();
        });

        // Start mining a block -> the swarm rushes in (whole tree / ore vein).
        AttackBlockCallback.EVENT.register((player, world, hand, pos, direction) -> {
            if (!world.isClient && player instanceof ServerPlayerEntity sp && !sp.isCreative() && !sp.isSpectator()) {
                swarm(sp).focusBlock(sp, pos);
            }
            return ActionResult.PASS;
        });

        UseItemCallback.EVENT.register((player, world, hand) -> {
            ItemStack stack = player.getStackInHand(hand);
            if (world.isClient || !(player instanceof ServerPlayerEntity sp)) {
                return TypedActionResult.pass(stack);
            }
            // Clock: the cursors grab the sun / moon and drag it across the sky.
            if (stack.isOf(Items.CLOCK)) {
                if (swarm(sp).startTimeDrag(sp)) return TypedActionResult.success(stack);
            }
            // Sneak + flint and steel in the air: the cursors build and light a nether portal.
            if (stack.isOf(Items.FLINT_AND_STEEL) && sp.isSneaking()) {
                if (swarm(sp).startPortal(sp)) return TypedActionResult.success(stack);
            }
            return TypedActionResult.pass(stack);
        });

        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
                dispatcher.register(CommandManager.literal("cursors")
                        .executes(ctx -> {
                            ServerPlayerEntity p = ctx.getSource().getPlayerOrThrow();
                            ctx.getSource().sendFeedback(() -> Text.literal(swarm(p).describe()), false);
                            return 1;
                        })
                        .then(CommandManager.literal("auto")
                                .then(CommandManager.argument("enabled", BoolArgumentType.bool())
                                        .executes(ctx -> {
                                            ServerPlayerEntity p = ctx.getSource().getPlayerOrThrow();
                                            swarm(p).setAutoGather(p, BoolArgumentType.getBool(ctx, "enabled"));
                                            return 1;
                                        })))
                        .then(CommandManager.literal("attack")
                                .then(CommandManager.argument("enabled", BoolArgumentType.bool())
                                        .executes(ctx -> {
                                            ServerPlayerEntity p = ctx.getSource().getPlayerOrThrow();
                                            swarm(p).setAutoAttack(p, BoolArgumentType.getBool(ctx, "enabled"));
                                            return 1;
                                        })))
                        .then(CommandManager.literal("craft")
                                .then(CommandManager.argument("enabled", BoolArgumentType.bool())
                                        .executes(ctx -> {
                                            ServerPlayerEntity p = ctx.getSource().getPlayerOrThrow();
                                            swarm(p).setAutoCraft(p, BoolArgumentType.getBool(ctx, "enabled"));
                                            return 1;
                                        })))
                        .then(CommandManager.literal("pickup")
                                .then(CommandManager.argument("enabled", BoolArgumentType.bool())
                                        .executes(ctx -> {
                                            ServerPlayerEntity p = ctx.getSource().getPlayerOrThrow();
                                            swarm(p).setPickup(p, BoolArgumentType.getBool(ctx, "enabled"));
                                            return 1;
                                        })))
                        .then(CommandManager.literal("bonus")
                                .requires(src -> src.hasPermissionLevel(2))
                                .then(CommandManager.argument("amount", IntegerArgumentType.integer(0, 200))
                                        .executes(ctx -> {
                                            ServerPlayerEntity p = ctx.getSource().getPlayerOrThrow();
                                            int n = IntegerArgumentType.getInteger(ctx, "amount");
                                            swarm(p).bonusCursors = n;
                                            ctx.getSource().sendFeedback(() -> Text.literal("보너스 커서: " + n), false);
                                            return 1;
                                        })))));
    }

    private static void tickServer(MinecraftServer server) {
        for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
            if (player.isDead() || player.isSpectator()) continue;
            swarm(player).tick(player);
        }
    }
}
