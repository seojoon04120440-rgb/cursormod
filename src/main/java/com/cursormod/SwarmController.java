package com.cursormod;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.entity.Entity;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.boss.dragon.EnderDragonEntity;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.decoration.EndCrystalEntity;
import net.minecraft.entity.mob.Angerable;
import net.minecraft.entity.mob.Monster;
import net.minecraft.entity.passive.TameableEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.fluid.FluidState;
import net.minecraft.fluid.Fluids;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.particle.BlockStateParticleEffect;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import com.cursormod.net.CraftShowPayload;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.world.World;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * The brain of one player's cursor swarm. Every tick it collects "work points"
 * from all active jobs (fight, mine, craft, collect, drag the sun ...), spreads
 * the cursors across those points, and performs the job effects on a cadence.
 */
public class SwarmController {
    /** Fixed swarm size, about what the video shows on screen. */
    public static final int DEFAULT_CURSORS = 24;
    public static final int MAX_CURSORS = 64;
    private static final String[] TIER_NAMES = {"맨손", "나무", "돌", "철", "다이아몬드", "네더라이트"};
    private static final Formatting[] TIER_COLORS = {
            Formatting.WHITE, Formatting.GOLD, Formatting.GRAY, Formatting.WHITE, Formatting.AQUA, Formatting.DARK_PURPLE};

    private final UUID owner;
    private final List<CursorEntity> cursors = new ArrayList<>();

    public boolean autoGather = true;
    public boolean pickupItems = true;
    public boolean autoCraft = true;
    public boolean autoAttack = true;
    public int cursorCount = DEFAULT_CURSORS;

    private int desired = DEFAULT_CURSORS;
    private int tier = 0;
    private boolean initialized = false;
    private long ticks = 0;

    // jobs
    private final LinkedHashSet<BlockPos> mineQueue = new LinkedHashSet<>();
    private BlockPos breakingPos = null;
    private float breakProgress = 0;
    private int breakerId = 0;
    private final ArrayDeque<BuildStep> buildQueue = new ArrayDeque<>();
    private int timeDragTicks = 0;
    private long timeDragTarget = 0;
    private int craftAnim = 0;
    private BlockPos lavaSpot = null;
    private int lavaAnim = 0;
    private final AutoCrafter.FuelState fuel = new AutoCrafter.FuelState();
    /** cos of the half-angle of the "on screen" cone (about 40 degrees). */
    private static final double VIEW_COS = 0.76;

    /** source != null: a lava block the cursors "cast" into obsidian for this frame block. */
    private record BuildStep(BlockPos pos, BlockState state, BlockPos source) {
        BuildStep(BlockPos pos, BlockState state) { this(pos, state, null); }
    }

    // rescue
    private Vec3d lastSafe = null;
    private int rescueTicks = 0;
    private Vec3d rescueFrom, rescueTo;
    private String rescueMsg = null;
    private boolean catching = false;
    private boolean drowningHelp = false;
    private int burnTicks = 0;
    private boolean autoPortalDone = false;
    private static final int RESCUE_DURATION = 16;

    // the "screen": docked cursors rest on a plane 1 block in front of the eyes (70° FOV, 16:9)
    private static final double DOCK_DIST = 1.0;
    private static final double TAN_V = Math.tan(Math.toRadians(35));
    private static final double TAN_H = TAN_V * 16.0 / 9.0;

    public SwarmController(UUID owner) {
        this.owner = owner;
        boolean[] saved = Settings.get(owner);
        if (saved != null) {
            this.autoGather = saved[0];
            this.pickupItems = saved[1];
            this.autoCraft = saved[2];
            this.autoAttack = saved[3];
        }
    }

    // ------------------------------------------------------------------ main loop

    public void tick(ServerPlayerEntity player) {
        ticks++;
        ServerWorld world = player.getServerWorld();
        if (ticks % 20 == 1) updateStats(player);
        syncCursors(player, world);
        if (cursors.isEmpty()) return;

        Work work = new Work();

        boolean rescuing = tickRescue(player, world, work);
        if (rescuing) {
            // everyone holds on to the player
        } else if (timeDragTicks > 0) {
            tickTimeDrag(player, world, work);
        } else {
            if (!buildQueue.isEmpty()) tickBuild(player, world, work);
            tickCombat(player, world, work);
            if (!mineQueue.isEmpty()) tickMining(player, world, work);
            tickCrafting(player, world, work);
            tickLava(player, world, work);
            tickItems(player, world, work);
            if (autoGather && mineQueue.isEmpty() && ticks % 30 == 0) autoScan(player, world);
            if (autoCraft && ticks % 40 == 17) tryAutoPortal(player, world);
        }

        assign(player, work);
    }

    private void assign(ServerPlayerEntity player, Work work) {
        int n = cursors.size();
        // small jobs only need part of the crowd; the rest stay on the screen
        int workers = work.isEmpty() ? 0
                : (timeDragTicks > 0 || rescueTicks > 0 || catching) ? n
                : Math.min(n, Math.max(6, work.size() * 8));
        for (int i = 0; i < n; i++) {
            CursorEntity c = cursors.get(i);
            c.touch();
            c.setTier(tier);
            c.setOwnerId(player.getId());
            Vec3d dock = dockPoint(player, c);
            if (i >= workers) {
                // go home to the screen: fly back toward the camera, then become a HUD sprite
                c.setClicking(false);
                c.setRole(CursorEntity.IDLE);
                c.setHeld(ItemStack.EMPTY);
                if (c.isDocked()) {
                    c.setPosition(dock);
                } else {
                    c.setTarget(dock);
                    if (c.getPos().squaredDistanceTo(dock) < 0.7 * 0.7) {
                        c.setDocked(true);
                        c.setPosition(dock);
                    }
                }
            } else {
                if (c.isDocked()) {
                    // leap out of the screen into the world
                    c.setPosition(dock);
                    c.setDocked(false);
                }
                int w = i % work.size();
                Vec3d p = work.get(w);
                c.setRole(work.roles.get(w));
                c.setHeld(work.held.get(w));
                double spread = timeDragTicks > 0 ? 1.6 : (rescueTicks > 0 || catching) ? 0.45 : 0.55;
                Vec3d t = p.add(c.jx() * spread, c.jy() * spread * 0.6, c.jz() * spread);
                c.setTarget(t);
                boolean near = c.getPos().squaredDistanceTo(t) < 2.5;
                c.setClicking(near && ((ticks + i) % 6) < 2);
            }
        }
    }

    /** The point on the "screen plane" where this cursor rests (matches its HUD position). */
    private static Vec3d dockPoint(ServerPlayerEntity player, CursorEntity c) {
        return screenPoint(player, c.slotX() * TAN_H * DOCK_DIST, c.slotY() * TAN_V * DOCK_DIST, DOCK_DIST);
    }

    private static Vec3d screenPoint(ServerPlayerEntity player, double right, double up) {
        return screenPoint(player, right, up, 3.5);
    }

    /** A point in front of the eyes, shifted right/up in camera space. */
    private static Vec3d screenPoint(ServerPlayerEntity player, double right, double up, double dist) {
        Vec3d look = player.getRotationVec(1.0f);
        Vec3d rightVec = look.crossProduct(new Vec3d(0, 1, 0));
        if (rightVec.lengthSquared() < 1.0E-4) rightVec = new Vec3d(1, 0, 0);
        rightVec = rightVec.normalize();
        Vec3d upVec = rightVec.crossProduct(look).normalize();
        return player.getEyePos().add(look.multiply(dist)).add(rightVec.multiply(right)).add(upVec.multiply(up));
    }

    /** True if the point is inside the player's view cone. */
    private static boolean inView(ServerPlayerEntity player, Vec3d point) {
        Vec3d d = point.subtract(player.getEyePos());
        double len = d.length();
        if (len < 1.0E-3) return true;
        return d.multiply(1 / len).dotProduct(player.getRotationVec(1.0f)) > VIEW_COS;
    }

    /** True if nothing blocks the line from the eyes to this block. */
    private static boolean canSeeBlock(ServerPlayerEntity player, ServerWorld world, BlockPos pos) {
        Vec3d eye = player.getEyePos();
        BlockHitResult hit = world.raycast(new RaycastContext(eye, Vec3d.ofCenter(pos),
                RaycastContext.ShapeType.COLLIDER, RaycastContext.FluidHandling.NONE, player));
        return hit.getType() == HitResult.Type.MISS || hit.getBlockPos().equals(pos);
    }

    public void setPickup(ServerPlayerEntity player, boolean on) {
        pickupItems = on;
        saveSettings();
        player.sendMessage(Text.literal(on ? "🖱 아이템 줍기: 켜짐" : "🖱 아이템 줍기: 꺼짐")
                .formatted(on ? Formatting.GREEN : Formatting.GRAY), true);
    }

    public void setAutoGather(ServerPlayerEntity player, boolean on) {
        autoGather = on;
        if (!on) mineQueue.clear();
        saveSettings();
        player.sendMessage(Text.literal(on ? "🖱 자동 채집: 켜짐" : "🖱 자동 채집: 꺼짐")
                .formatted(on ? Formatting.GREEN : Formatting.GRAY), true);
    }

    private void saveSettings() {
        Settings.put(owner, autoGather, pickupItems, autoCraft, autoAttack);
    }

    public void setAutoAttack(ServerPlayerEntity player, boolean on) {
        autoAttack = on;
        saveSettings();
        player.sendMessage(Text.literal(on ? "🖱 자동 공격: 켜짐" : "🖱 자동 공격: 꺼짐 (내가 때린 대상만 도와요)")
                .formatted(on ? Formatting.GREEN : Formatting.GRAY), true);
    }

    public void setAutoCraft(ServerPlayerEntity player, boolean on) {
        autoCraft = on;
        saveSettings();
        player.sendMessage(Text.literal(on ? "🖱 자동 제작: 켜짐" : "🖱 자동 제작: 꺼짐")
                .formatted(on ? Formatting.GREEN : Formatting.GRAY), true);
    }

    // ------------------------------------------------------------------ swarm size / tier

    private void updateStats(ServerPlayerEntity player) {
        int newTier = computeTier(player);
        int newDesired = MathHelper.clamp(cursorCount, 1, MAX_CURSORS);

        if (initialized) {
            if (newTier > tier) {
                player.sendMessage(Text.literal("커서가 [" + TIER_NAMES[newTier] + "] 등급으로 진화했어요!")
                        .formatted(TIER_COLORS[newTier]), false);
                player.getServerWorld().playSound(null, player.getBlockPos(),
                        SoundEvents.ENTITY_PLAYER_LEVELUP, SoundCategory.PLAYERS, 0.7f, 1.2f);
            }
        }
        tier = newTier;
        desired = newDesired;
        initialized = true;
    }

    static int computeTier(ServerPlayerEntity player) {
        int best = 0;
        var inv = player.getInventory();
        for (int i = 0; i < inv.size(); i++) {
            best = Math.max(best, pickaxeRank(inv.getStack(i).getItem()));
        }
        return best;
    }

    static int pickaxeRank(Item item) {
        if (item == Items.NETHERITE_PICKAXE) return 5;
        if (item == Items.DIAMOND_PICKAXE) return 4;
        if (item == Items.IRON_PICKAXE) return 3;
        if (item == Items.STONE_PICKAXE) return 2;
        if (item == Items.WOODEN_PICKAXE || item == Items.GOLDEN_PICKAXE) return 1;
        return 0;
    }

    private void syncCursors(ServerPlayerEntity player, ServerWorld world) {
        cursors.removeIf(c -> c.isRemoved() || c.getWorld() != world);
        while (cursors.size() < desired) {
            CursorEntity c = new CursorEntity(CursorMod.CURSOR, world);
            c.setTier(tier);
            c.setOwnerId(player.getId());
            c.setPosition(dockPoint(player, c));
            c.setDocked(true);   // new cursors appear on the screen
            c.touch();
            world.spawnEntity(c);
            cursors.add(c);
        }
        while (cursors.size() > desired) {
            cursors.remove(cursors.size() - 1).discard();
        }
    }

    public void removeAll() {
        breakingPos = null;
        cursors.forEach(Entity::discard);
        cursors.clear();
    }

    public String describe() {
        return "커서 " + cursors.size() + "개 · 등급: " + TIER_NAMES[tier] + " · 자동 채집: " + (autoGather ? "켜짐" : "꺼짐")
                + " · 아이템 줍기: " + (pickupItems ? "켜짐" : "꺼짐") + " · 자동 제작: " + (autoCraft ? "켜짐" : "꺼짐")
                + " · 자동 공격: " + (autoAttack ? "켜짐" : "꺼짐");
    }

    // ------------------------------------------------------------------ combat

    private void tickCombat(ServerPlayerEntity player, ServerWorld world, List<Vec3d> work) {
        boolean end = world.getRegistryKey() == World.END;
        double range = end ? 96 : 16;
        Box box = player.getBoundingBox().expand(range);

        // at low health the cursors fight anything nearby, even behind the player
        boolean desperate = player.getHealth() <= 6f;
        Box nearBox = player.getBoundingBox().expand(8);
        List<Entity> targets = new ArrayList<>();
        if (autoAttack || desperate) {
            targets.addAll(world.getEntitiesByClass(LivingEntity.class, desperate && !autoAttack ? nearBox : box, e ->
                    e instanceof Monster && e.isAlive()
                            && !(e instanceof Angerable a && !a.hasAngerTime())
                            && ((desperate && e.squaredDistanceTo(player) < 64) || inView(player, aimPoint(e)))
                            && (e instanceof EnderDragonEntity || player.canSee(e))));
            if (end && autoAttack) targets.addAll(world.getEntitiesByClass(EndCrystalEntity.class, box,
                    e -> e.isAlive() && inView(player, e.getPos())));
        }

        // whatever the player just hit (even an enderman or a cow), the swarm joins in
        LivingEntity assist = assistTarget(player, range);
        if (assist != null) targets.remove(assist);
        if (targets.isEmpty() && assist == null) return;

        targets.sort(Comparator.comparingDouble((Entity e) -> e.squaredDistanceTo(player)));
        if (assist != null) targets.add(0, assist);
        if (targets.size() > 4) targets = targets.subList(0, 4);

        DamageSource src = player.getDamageSources().playerAttack(player);
        float perCursor = 1.0f + tier * 0.75f;

        for (Entity t : targets) {
            Vec3d p = aimPoint(t);
            tag(work, CursorEntity.ATTACK, ItemStack.EMPTY);
            work.add(p);
            if (ticks % 10 != 0) continue;

            double reach = t instanceof EnderDragonEntity ? 7 : 3.5;
            int near = 0;
            for (CursorEntity c : cursors) if (c.getPos().squaredDistanceTo(p) < reach * reach) near++;
            if (near == 0) continue;

            float dmg = Math.min(20f, perCursor * near);
            if (t instanceof EndCrystalEntity crystal) {
                crystal.damage(src, 1f);
            } else if (t instanceof EnderDragonEntity dragon) {
                dragon.damagePart(dragon.head, src, dmg);
            } else if (t instanceof LivingEntity living) {
                living.timeUntilRegen = 0;
                living.damage(src, dmg);
                if (desperate && living.squaredDistanceTo(player) < 16) {
                    // shove attackers away from the player
                    living.takeKnockback(0.8, player.getX() - living.getX(), player.getZ() - living.getZ());
                }
            }
            world.spawnParticles(ParticleTypes.CRIT, p.x, p.y, p.z, 6 + near, 0.4, 0.4, 0.4, 0.2);
            click(world, BlockPos.ofFloored(p));
        }
    }

    private static LivingEntity assistTarget(ServerPlayerEntity player, double range) {
        LivingEntity t = player.getAttacking();
        if (t == null || !t.isAlive() || t == player || t instanceof PlayerEntity) return null;
        if (t instanceof TameableEntity pet && pet.isTamed()) return null;
        if (player.age - player.getLastAttackTime() > 100) return null;
        if (t.squaredDistanceTo(player) > range * range) return null;
        return t;
    }

    private static Vec3d aimPoint(Entity e) {
        if (e instanceof EnderDragonEntity dragon) return dragon.head.getPos();
        return e.getPos().add(0, e.getHeight() * 0.6, 0);
    }

    // ------------------------------------------------------------------ mining

    public void focusBlock(ServerPlayerEntity player, BlockPos origin) {
        ServerWorld world = player.getServerWorld();
        BlockState state = world.getBlockState(origin);
        if (state.isAir() || world.getBlockEntity(origin) != null) return;
        if (!canHarvest(world, origin, state)) {
            player.sendMessage(Text.literal("커서 등급이 부족해서 캘 수 없어요 (" + TIER_NAMES[tier] + ")")
                    .formatted(Formatting.RED), true);
            return;
        }
        if (isVeinBlock(state)) {
            mineQueue.addAll(vein(world, origin, state.getBlock(), state.isIn(BlockTags.LOGS) ? 96 : 48));
        } else {
            mineQueue.add(origin.toImmutable());
        }
    }

    private static boolean isVeinBlock(BlockState s) {
        return s.isIn(BlockTags.LOGS) || isOre(s);
    }

    private static boolean isOre(BlockState s) {
        return s.isIn(BlockTags.COAL_ORES) || s.isIn(BlockTags.IRON_ORES) || s.isIn(BlockTags.COPPER_ORES)
                || s.isIn(BlockTags.GOLD_ORES) || s.isIn(BlockTags.REDSTONE_ORES) || s.isIn(BlockTags.LAPIS_ORES)
                || s.isIn(BlockTags.DIAMOND_ORES) || s.isIn(BlockTags.EMERALD_ORES)
                || s.isOf(Blocks.NETHER_QUARTZ_ORE) || s.isOf(Blocks.ANCIENT_DEBRIS);
    }

    private static List<BlockPos> vein(ServerWorld world, BlockPos origin, Block block, int limit) {
        List<BlockPos> out = new ArrayList<>();
        Set<BlockPos> seen = new HashSet<>();
        ArrayDeque<BlockPos> open = new ArrayDeque<>();
        open.add(origin.toImmutable());
        seen.add(origin.toImmutable());
        while (!open.isEmpty() && out.size() < limit) {
            BlockPos p = open.poll();
            out.add(p);
            for (int dx = -1; dx <= 1; dx++)
                for (int dy = -1; dy <= 1; dy++)
                    for (int dz = -1; dz <= 1; dz++) {
                        BlockPos n = p.add(dx, dy, dz);
                        if (seen.add(n) && world.getBlockState(n).isOf(block)) open.add(n);
                    }
        }
        return out;
    }

    private ItemStack tool() {
        return switch (tier) {
            case 1 -> new ItemStack(Items.WOODEN_PICKAXE);
            case 2 -> new ItemStack(Items.STONE_PICKAXE);
            case 3 -> new ItemStack(Items.IRON_PICKAXE);
            case 4 -> new ItemStack(Items.DIAMOND_PICKAXE);
            case 5 -> new ItemStack(Items.NETHERITE_PICKAXE);
            default -> ItemStack.EMPTY;
        };
    }

    private boolean canHarvest(ServerWorld world, BlockPos pos, BlockState state) {
        float hardness = state.getHardness(world, pos);
        if (hardness < 0) return false;                 // bedrock etc.
        if (hardness >= 50 && tier < 4) return false;   // obsidian needs diamond
        return !state.isToolRequired() || tool().isSuitableFor(state);
    }

    private void tickMining(ServerPlayerEntity player, ServerWorld world, List<Vec3d> work) {
        // cursors gather on the next few blocks of the queue
        tag(work, CursorEntity.MINE, ItemStack.EMPTY);
        int shown = 0;
        for (BlockPos p : mineQueue) {
            work.add(Vec3d.ofCenter(p));
            if (++shown >= 3) break;
        }

        BlockPos pos = mineQueue.iterator().next();
        if (pos.getSquaredDistance(player.getPos()) > 48 * 48) {
            mineQueue.clear();
            clearCrack(world);
            return;
        }
        BlockState state = world.getBlockState(pos);
        if (state.isAir() || world.getBlockEntity(pos) != null
                || !canHarvest(world, pos, state) || !world.canPlayerModifyAt(player, pos)) {
            mineQueue.remove(pos);
            clearCrack(world);
            return;
        }
        if (!pos.equals(breakingPos)) {
            clearCrack(world);
            breakingPos = pos;
            breakProgress = 0;
            breakerId = cursors.get(0).getId();
        }

        // the more cursors are clicking on it, and the better their tier, the faster it cracks
        Vec3d center = Vec3d.ofCenter(pos);
        int near = 0;
        for (CursorEntity c : cursors) if (c.getPos().squaredDistanceTo(center) < 2.5 * 2.5) near++;
        if (near == 0) return;
        float hardness = Math.max(0.3f, state.getHardness(world, pos));
        breakProgress += (1f + tier * 0.6f) * (0.6f + near * 0.25f) / (hardness * 4f);
        world.setBlockBreakingInfo(breakerId, pos, Math.min(9, (int) (breakProgress * 10)));
        if (ticks % 3 == 0) {
            world.spawnParticles(new BlockStateParticleEffect(ParticleTypes.BLOCK, state),
                    center.x, center.y, center.z, 4, 0.3, 0.3, 0.3, 0.05);
            click(world, pos);
        }
        if (breakProgress < 1f) return;

        mineQueue.remove(pos);
        clearCrack(world);
        ItemStack tool = tool();
        List<ItemStack> drops = Block.getDroppedStacks(state, world, pos, null, player, tool);
        state.onStacksDropped(world, pos, tool, true);
        world.breakBlock(pos, false, player);
        for (ItemStack d : drops) give(player, d);
    }

    private void clearCrack(ServerWorld world) {
        if (breakingPos != null) world.setBlockBreakingInfo(breakerId, breakingPos, -1);
        breakingPos = null;
        breakProgress = 0;
    }

    private void autoScan(ServerPlayerEntity player, ServerWorld world) {
        BlockPos center = player.getBlockPos();
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        for (BlockPos p : BlockPos.iterate(center.add(-5, -3, -5), center.add(5, 4, 5))) {
            BlockState s = world.getBlockState(p);
            boolean log = s.isIn(BlockTags.LOGS);
            boolean ore = !log && isOre(s);
            if (!log && !ore) continue;
            if (ore && !exposed(world, p)) continue;
            if (!inView(player, Vec3d.ofCenter(p))) continue;
            if (!canHarvest(world, p, s)) continue;
            if (!canSeeBlock(player, world, p)) continue;
            double d = p.getSquaredDistance(player.getPos());
            if (d < bestDist) { bestDist = d; best = p.toImmutable(); }
        }
        if (best != null) {
            BlockState s = world.getBlockState(best);
            mineQueue.addAll(vein(world, best, s.getBlock(), s.isIn(BlockTags.LOGS) ? 96 : 48));
        }
    }

    private static boolean exposed(ServerWorld world, BlockPos p) {
        for (Direction d : Direction.values()) {
            BlockPos n = p.offset(d);
            if (!world.getBlockState(n).isOpaqueFullCube(world, n)) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ crafting & smelting

    private void tickCrafting(ServerPlayerEntity player, ServerWorld world, List<Vec3d> work) {
        // the docked HUD cursors animate the crafting popup themselves
        if (craftAnim > 0) craftAnim--;
        if (!autoCraft || ticks % 30 != 5 || craftAnim > 0) return;

        // crafting table -> furnaces -> anvil -> enchanting table -> brewing stand
        AutoCrafter.Result made = AutoCrafter.craftNext(player);
        if (made == null) made = AutoCrafter.smelt(player, fuel);
        if (made == null) made = AutoCrafter.repair(player);
        if (made == null) made = AutoCrafter.enchant(player);
        if (made == null) made = AutoCrafter.brew(player);
        if (made == null) return;

        craftAnim = 26;
        ServerPlayNetworking.send(player, new CraftShowPayload(made.kind(), tier, made.slots(), made.result()));
        click(world, player.getBlockPos());
    }

    private static BlockPos findNearby(ServerWorld world, BlockPos c, int r, Block block) {
        for (BlockPos p : BlockPos.iterate(c.add(-r, -r, -r), c.add(r, r, r))) {
            if (world.getBlockState(p).isOf(block)) return p.toImmutable();
        }
        return null;
    }

    // ------------------------------------------------------------------ lava -> obsidian

    private void tickLava(ServerPlayerEntity player, ServerWorld world, List<Vec3d> work) {
        if (lavaAnim > 0 && lavaSpot != null) {
            lavaAnim--;
            tag(work, CursorEntity.CARRY, new ItemStack(Items.WATER_BUCKET));
            work.add(Vec3d.ofCenter(lavaSpot).add(0, 0.6, 0));
        }
        if (ticks % 10 != 3) return;
        if (AutoCrafter.count(player, Items.WATER_BUCKET) == 0) return;

        BlockPos c = player.getBlockPos();
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        for (BlockPos p : BlockPos.iterate(c.add(-2, -2, -2), c.add(2, 1, 2))) {
            FluidState f = world.getFluidState(p);
            if (f.isOf(Fluids.LAVA) && f.isStill()) {
                double d = p.getSquaredDistance(player.getPos());
                if (d < bestDist) { bestDist = d; best = p.toImmutable(); }
            }
        }
        if (best == null || !world.canPlayerModifyAt(player, best)) return;
        world.setBlockState(best, Blocks.OBSIDIAN.getDefaultState());
        world.playSound(null, best, SoundEvents.BLOCK_LAVA_EXTINGUISH, SoundCategory.BLOCKS, 0.6f, 1.0f);
        world.spawnParticles(ParticleTypes.LARGE_SMOKE, best.getX() + 0.5, best.getY() + 1, best.getZ() + 0.5, 6, 0.3, 0.2, 0.3, 0.01);
        lavaSpot = best;
        lavaAnim = 10;
    }

    // ------------------------------------------------------------------ item collection

    private void tickItems(ServerPlayerEntity player, ServerWorld world, List<Vec3d> work) {
        if (!pickupItems) return;
        List<ItemEntity> items = world.getEntitiesByClass(ItemEntity.class, player.getBoundingBox().expand(10),
                e -> e.isAlive() && !e.cannotPickup() && e.getItemAge() > 10 && e.squaredDistanceTo(player) > 1.5
                        && !thrownBy(e, player) && inView(player, e.getPos()));
        if (items.isEmpty()) return;
        items.sort(Comparator.comparingDouble((ItemEntity e) -> e.squaredDistanceTo(player)));

        Vec3d dest = player.getPos().add(0, 0.7, 0);
        for (int i = 0; i < Math.min(3, items.size()); i++) {
            ItemEntity item = items.get(i);
            Vec3d at = item.getPos().add(0, 0.25, 0);
            tag(work, CursorEntity.CARRY, item.getStack());
            work.add(at);
            // once a cursor has "grabbed" the item, it is carried toward the player
            boolean grabbed = false;
            for (CursorEntity c : cursors) {
                if (c.getPos().squaredDistanceTo(at) < 1.2 * 1.2) { grabbed = true; break; }
            }
            if (!grabbed) continue;
            Vec3d to = dest.subtract(item.getPos());
            double d = to.length();
            if (d < 1.0E-3) continue;
            item.setVelocity(to.multiply(Math.min(0.55, 0.12 + d * 0.06) / d).add(0, 0.04, 0));
            item.velocityModified = true;
        }
    }

    /** Items the player dropped themselves are left alone. */
    private static boolean thrownBy(ItemEntity item, ServerPlayerEntity player) {
        Entity owner = item.getOwner();
        return owner != null && owner.getUuid().equals(player.getUuid());
    }

    // ------------------------------------------------------------------ sun / moon dragging

    public boolean startTimeDrag(ServerPlayerEntity player) {
        ServerWorld world = player.getServerWorld();
        if (world.getDimension().hasFixedTime() || timeDragTicks > 0 || cursors.isEmpty()) return false;
        long t = world.getTimeOfDay();
        long day = Math.floorMod(t, 24000L);
        timeDragTarget = day < 12000 ? t - day + 13000 : t - day + 24000 + 1000;
        timeDragTicks = 70;
        player.sendMessage(Text.literal(day < 12000 ? "커서들이 해를 끌어내리고 있어요..." : "커서들이 달을 끌어내리고 있어요...")
                .formatted(Formatting.YELLOW), true);
        return true;
    }

    private void tickTimeDrag(ServerPlayerEntity player, ServerWorld world, List<Vec3d> work) {
        float angle = world.getSkyAngle(1.0f) * MathHelper.TAU;
        Vec3d sun = new Vec3d(-MathHelper.sin(angle), MathHelper.cos(angle), 0);
        long now = world.getTimeOfDay();
        boolean grabbingSun = Math.floorMod(now, 24000L) < 12500;
        Vec3d dir = grabbingSun ? sun : sun.multiply(-1);
        tag(work, CursorEntity.CARRY, ItemStack.EMPTY);
        work.add(player.getEyePos().add(dir.multiply(22)));

        if (timeDragTicks <= 55) { // first ~0.75s the cursors fly up, then they pull
            long remaining = timeDragTarget - now;
            long step = Math.max(1, remaining / Math.max(1, timeDragTicks));
            world.setTimeOfDay(now + Math.min(step, remaining));
            if (ticks % 4 == 0) click(world, player.getBlockPos().up(2));
        }
        if (--timeDragTicks <= 0) world.setTimeOfDay(timeDragTarget);
    }

    // ------------------------------------------------------------------ nether portal building

    public boolean startPortal(ServerPlayerEntity player) {
        ServerWorld world = player.getServerWorld();
        if (world.getRegistryKey() != World.OVERWORLD && world.getRegistryKey() != World.NETHER) return false;
        if (!buildQueue.isEmpty()) return false;
        boolean creative = player.isCreative();
        if (!creative && AutoCrafter.count(player, Items.OBSIDIAN) < 10) {
            player.sendMessage(Text.literal("포탈을 지으려면 흑요석 10개가 필요해요").formatted(Formatting.RED), true);
            return false;
        }

        Direction facing = player.getHorizontalFacing();
        Direction right = facing.rotateYClockwise();
        BlockPos base = player.getBlockPos().offset(facing, 3);

        List<BuildStep> clear = new ArrayList<>();
        List<BuildStep> frame = new ArrayList<>();
        for (int h = 0; h <= 4; h++) {
            for (int w = 0; w <= 3; w++) {
                BlockPos p = base.offset(right, w - 1).up(h);
                boolean side = w == 0 || w == 3;
                boolean cap = h == 0 || h == 4;
                if (side && cap) continue; // corners are not needed
                if (side || cap) {
                    frame.add(new BuildStep(p, Blocks.OBSIDIAN.getDefaultState()));
                } else {
                    BlockState s = world.getBlockState(p);
                    float hard = s.getHardness(world, p);
                    if (!s.isAir() && (hard < 0 || hard >= 50)) {
                        player.sendMessage(Text.literal("앞에 너무 단단한 블록이 있어요").formatted(Formatting.RED), true);
                        return false;
                    }
                    clear.add(new BuildStep(p, Blocks.AIR.getDefaultState()));
                }
            }
        }
        if (!creative) AutoCrafter.remove(player, Items.OBSIDIAN, 10);
        buildQueue.addAll(clear);
        buildQueue.addAll(frame);
        buildQueue.add(new BuildStep(base.up(1), Blocks.FIRE.getDefaultState()));
        player.sendMessage(Text.literal("커서들이 네더 포탈을 짓고 있어요!").formatted(Formatting.LIGHT_PURPLE), true);
        return true;
    }

    private void tickBuild(ServerPlayerEntity player, ServerWorld world, List<Vec3d> work) {
        int shown = 0;
        for (BuildStep s : buildQueue) {
            if (s.source() != null) {
                // half the crew pours water on the lava, the other half carries the obsidian over
                tag(work, CursorEntity.CARRY, new ItemStack(Items.WATER_BUCKET));
                work.add(Vec3d.ofCenter(s.source()).add(0, 0.6, 0));
            }
            if (s.state().isAir()) tag(work, CursorEntity.MINE, ItemStack.EMPTY);
            else if (s.state().isOf(Blocks.FIRE)) tag(work, CursorEntity.CARRY, new ItemStack(Items.FLINT_AND_STEEL));
            else tag(work, CursorEntity.CARRY, new ItemStack(s.state().getBlock().asItem()));
            work.add(Vec3d.ofCenter(s.pos()));
            if (++shown >= 2) break;
        }
        BuildStep head = buildQueue.peek();
        if (ticks % (head != null && head.source() != null ? 5 : 3) != 0) return;
        BuildStep step = buildQueue.poll();
        if (step == null) return;
        if (!world.canPlayerModifyAt(player, step.pos())) return;
        if (step.source() != null) {
            // water from the bucket hits the lava -> obsidian, which the cursors carry to the frame
            BlockPos src = step.source();
            if (world.getFluidState(src).isOf(Fluids.LAVA)) {
                world.setBlockState(src, Blocks.OBSIDIAN.getDefaultState());
            }
            world.playSound(null, src, SoundEvents.BLOCK_LAVA_EXTINGUISH, SoundCategory.BLOCKS, 0.7f, 1.0f);
            world.spawnParticles(ParticleTypes.LARGE_SMOKE, src.getX() + 0.5, src.getY() + 1, src.getZ() + 0.5,
                    8, 0.3, 0.2, 0.3, 0.01);
        }
        if (step.state().isOf(Blocks.FIRE)) {
            world.setBlockState(step.pos(), Blocks.FIRE.getDefaultState()); // fire inside a frame lights the portal
            world.playSound(null, step.pos(), SoundEvents.ITEM_FLINTANDSTEEL_USE, SoundCategory.BLOCKS, 1f, 1f);
        } else {
            world.setBlockState(step.pos(), step.state());
            if (!step.state().isAir()) {
                world.playSound(null, step.pos(), SoundEvents.BLOCK_STONE_PLACE, SoundCategory.BLOCKS, 0.8f, 0.9f);
            }
        }
        click(world, step.pos());
    }

    // ------------------------------------------------------------------ auto portal from a lava pool

    private void tryAutoPortal(ServerPlayerEntity player, ServerWorld world) {
        if (autoPortalDone || !buildQueue.isEmpty() || world.getRegistryKey() != World.OVERWORLD) return;
        if (AutoCrafter.count(player, Items.WATER_BUCKET) == 0 || AutoCrafter.count(player, Items.FLINT_AND_STEEL) == 0) return;
        if (!player.isOnGround() || player.isInLava()) return;

        BlockPos c = player.getBlockPos();
        List<BlockPos> lava = new ArrayList<>();
        for (BlockPos p : BlockPos.iterate(c.add(-7, -3, -7), c.add(7, 2, 7))) {
            FluidState f = world.getFluidState(p);
            if (f.isOf(Fluids.LAVA) && f.isStill()) lava.add(p.toImmutable());
            if (world.getBlockState(p).isOf(Blocks.NETHER_PORTAL)) return; // already have one here
        }
        if (lava.size() < 10) return;
        lava.sort(Comparator.comparingDouble((BlockPos p) -> p.getSquaredDistance(player.getPos())));

        Direction facing = player.getHorizontalFacing();
        Direction[] dirs = {facing, facing.rotateYClockwise(), facing.rotateYCounterclockwise(), facing.getOpposite()};
        for (Direction dir : dirs) {
            for (int dist = 2; dist <= 4; dist++) {
                List<BuildStep> plan = planPortal(world, player, c.offset(dir, dist), dir.rotateYClockwise(), lava);
                if (plan == null) continue;
                buildQueue.addAll(plan);
                autoPortalDone = true;
                player.sendMessage(Text.literal("🖱 커서들이 용암에 물을 부어 네더 포탈을 만들고 있어요!")
                        .formatted(Formatting.LIGHT_PURPLE), true);
                return;
            }
        }
    }

    /** A 4x5 portal frame (no corners) standing at base, cast from the given lava blocks; null if the spot is bad. */
    private static List<BuildStep> planPortal(ServerWorld world, ServerPlayerEntity player, BlockPos base,
                                              Direction right, List<BlockPos> lava) {
        List<BuildStep> clear = new ArrayList<>();
        List<BuildStep> frame = new ArrayList<>();
        int li = 0;
        for (int h = 0; h <= 4; h++) {
            for (int w = 0; w <= 3; w++) {
                BlockPos p = base.offset(right, w - 1).up(h);
                BlockState s = world.getBlockState(p);
                if (!world.getFluidState(p).isEmpty()) return null;
                float hard = s.getHardness(world, p);
                if (!s.isAir() && (hard < 0 || hard >= 50 || world.getBlockEntity(p) != null)) return null;
                if (player.getBoundingBox().intersects(new Box(p))) return null;
                boolean side = w == 0 || w == 3;
                boolean cap = h == 0 || h == 4;
                if (side && cap) continue;
                if (side || cap) {
                    if (h == 0) {
                        BlockPos below = p.down();
                        if (!world.getBlockState(below).isSolidBlock(world, below)) return null;
                    }
                    if (li >= lava.size()) return null;
                    frame.add(new BuildStep(p, Blocks.OBSIDIAN.getDefaultState(), lava.get(li++)));
                } else if (!s.isAir()) {
                    clear.add(new BuildStep(p, Blocks.AIR.getDefaultState()));
                }
            }
        }
        List<BuildStep> plan = new ArrayList<>(clear);
        plan.addAll(frame);
        plan.add(new BuildStep(base.up(1), Blocks.FIRE.getDefaultState()));
        return plan;
    }

    // ------------------------------------------------------------------ rescue

    /** Returns true while the swarm is busy saving the player (all other jobs pause). */
    private boolean tickRescue(ServerPlayerEntity player, ServerWorld world, List<Vec3d> work) {
        if (player.isCreative()) return false;
        Vec3d pos = player.getPos();

        // carrying the player to safety
        if (rescueTicks > 0) {
            float t = 1f - (rescueTicks - 1) / (float) RESCUE_DURATION;
            float e = t * t * (3 - 2 * t);
            Vec3d p = rescueFrom.lerp(rescueTo, e).add(0, Math.sin(Math.PI * t) * 2.5, 0);
            player.requestTeleport(p.x, p.y, p.z);
            player.setVelocity(Vec3d.ZERO);
            player.velocityModified = true;
            player.fallDistance = 0;
            player.extinguish();
            holdPoints(player, p, work);
            if (--rescueTicks == 0) {
                player.requestTeleport(rescueTo.x, rescueTo.y, rescueTo.z);
                player.extinguish();
                if (rescueMsg != null) player.sendMessage(Text.literal(rescueMsg).formatted(Formatting.GOLD), true);
                world.playSound(null, player.getBlockPos(), SoundEvents.ENTITY_PLAYER_LEVELUP, SoundCategory.PLAYERS, 0.4f, 1.8f);
            }
            return true;
        }

        // remember the last solid, safe ground
        if (ticks % 10 == 0 && player.isOnGround() && !player.isInLava() && !player.isOnFire()
                && isSafeSpot(world, player.getBlockPos())) {
            lastSafe = new Vec3d(player.getBlockX() + 0.5, player.getBlockY(), player.getBlockZ() + 0.5);
        }

        // 1) fell into lava -> lift out and carry to the nearest safe ground
        if (player.isInLava()) {
            BlockPos safe = findSafeSpot(world, player.getBlockPos(), 8);
            Vec3d to = safe != null ? new Vec3d(safe.getX() + 0.5, safe.getY(), safe.getZ() + 0.5) : lastSafe;
            if (to != null) {
                startRescue(player, to, "🖱 커서들이 용암에서 당신을 건져냈어요!");
                holdPoints(player, pos, work);
                return true;
            }
            // nowhere to go: at least push upward
            player.setVelocity(player.getVelocity().x, 0.5, player.getVelocity().z);
            player.velocityModified = true;
            holdPoints(player, pos, work);
            return true;
        }

        // 2) falling into the void -> back to the last safe ground
        if (pos.y < world.getBottomY() + 1 && player.getVelocity().y < 0 && lastSafe != null) {
            startRescue(player, lastSafe, "🖱 커서들이 공허에서 당신을 끌어올렸어요!");
            holdPoints(player, pos, work);
            return true;
        }

        // 3) a deadly fall -> grab the player just before the ground and set them down gently
        boolean flying = player.isFallFlying() || player.getAbilities().flying;
        if (!catching && !flying && !player.isOnGround() && player.fallDistance > 4f
                && player.getVelocity().y < -0.4 && !player.isTouchingWater()
                && groundDistance(world, player) <= 5) {
            catching = true;
            player.sendMessage(Text.literal("🖱 커서들이 떨어지는 당신을 받아냈어요!").formatted(Formatting.GOLD), true);
        }
        if (catching) {
            if (player.isOnGround() || player.isTouchingWater() || flying) {
                catching = false;
            } else {
                Vec3d v = player.getVelocity();
                player.setVelocity(v.x * 0.6, Math.max(v.y, -0.18), v.z * 0.6);
                player.velocityModified = true;
                player.fallDistance = 0;
                holdPoints(player, pos, work);
                return true;
            }
        }

        // 4) running out of air -> pull up to the surface
        if (player.isSubmergedInWater() && player.getAir() < 90) {
            if (!drowningHelp) {
                drowningHelp = true;
                player.sendMessage(Text.literal("🖱 커서들이 당신을 물 위로 끌어올려요!").formatted(Formatting.AQUA), true);
            }
            player.setVelocity(player.getVelocity().x * 0.5, 0.38, player.getVelocity().z * 0.5);
            player.velocityModified = true;
            holdPoints(player, pos, work);
            return true;
        }
        if (!player.isSubmergedInWater()) drowningHelp = false;

        // 5) on fire (not in lava) -> after a moment the cursors pat the flames out
        if (player.isOnFire()) {
            if (++burnTicks > 20) {
                player.extinguish();
                burnTicks = 0;
                world.spawnParticles(ParticleTypes.CLOUD, pos.x, pos.y + 1, pos.z, 10, 0.3, 0.5, 0.3, 0.02);
                player.sendMessage(Text.literal("🖱 커서들이 불을 꺼줬어요!").formatted(Formatting.GOLD), true);
            } else {
                holdPoints(player, pos, work);
            }
        } else {
            burnTicks = 0;
        }
        return false;
    }

    private void startRescue(ServerPlayerEntity player, Vec3d to, String msg) {
        rescueFrom = player.getPos();
        rescueTo = to;
        rescueTicks = RESCUE_DURATION;
        rescueMsg = msg;
        catching = false;
        player.addStatusEffect(new StatusEffectInstance(StatusEffects.FIRE_RESISTANCE, 100, 0, false, false));
        player.extinguish();
        player.fallDistance = 0;
    }

    /** Work points around the player's body: arms, shoulders and above the head. */
    private static void holdPoints(ServerPlayerEntity player, Vec3d at, List<Vec3d> work) {
        tag(work, CursorEntity.CARRY, ItemStack.EMPTY);
        double h = player.getHeight();
        work.add(at.add(0.45, h * 0.6, 0));
        work.add(at.add(-0.45, h * 0.6, 0));
        work.add(at.add(0, h * 0.6, 0.45));
        work.add(at.add(0, h * 0.6, -0.45));
        work.add(at.add(0, h + 0.4, 0));
    }

    private static double groundDistance(ServerWorld world, ServerPlayerEntity player) {
        Vec3d from = player.getPos();
        BlockHitResult hit = world.raycast(new RaycastContext(from, from.add(0, -6, 0),
                RaycastContext.ShapeType.COLLIDER, RaycastContext.FluidHandling.ANY, player));
        return hit.getType() == HitResult.Type.MISS ? 99 : from.y - hit.getPos().y;
    }

    /** Solid ground below, two free blocks to stand in, no lava or fire close by. */
    private static boolean isSafeSpot(ServerWorld world, BlockPos feet) {
        BlockPos below = feet.down();
        BlockState ground = world.getBlockState(below);
        if (!ground.isSolidBlock(world, below) || ground.isOf(Blocks.MAGMA_BLOCK)) return false;
        for (BlockPos p : new BlockPos[]{feet, feet.up()}) {
            BlockState s = world.getBlockState(p);
            if (!s.getCollisionShape(world, p).isEmpty() || !world.getFluidState(p).isEmpty()) return false;
            if (s.isIn(BlockTags.FIRE)) return false;
        }
        for (BlockPos p : BlockPos.iterate(feet.add(-1, -1, -1), feet.add(1, 1, 1))) {
            if (world.getFluidState(p).isOf(Fluids.LAVA) || world.getBlockState(p).isIn(BlockTags.FIRE)) return false;
        }
        return true;
    }

    private static BlockPos findSafeSpot(ServerWorld world, BlockPos center, int radius) {
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        for (BlockPos p : BlockPos.iterate(center.add(-radius, -3, -radius), center.add(radius, 6, radius))) {
            double d = p.getSquaredDistance(center);
            if (d >= bestDist) continue;
            if (isSafeSpot(world, p)) {
                bestDist = d;
                best = p.toImmutable();
            }
        }
        return best;
    }

    // ------------------------------------------------------------------ work points

    /** Work points plus, for each, the role (colour) and the item the cursors there hold. */
    static final class Work extends ArrayList<Vec3d> {
        final List<Integer> roles = new ArrayList<>();
        final List<ItemStack> held = new ArrayList<>();
        int role = CursorEntity.IDLE;
        ItemStack item = ItemStack.EMPTY;

        @Override
        public boolean add(Vec3d v) {
            roles.add(role);
            held.add(item);
            return super.add(v);
        }
    }

    private static void tag(List<Vec3d> work, int role, ItemStack item) {
        if (work instanceof Work w) {
            w.role = role;
            w.item = item;
        }
    }

    // ------------------------------------------------------------------ helpers

    static void give(ServerPlayerEntity player, ItemStack stack) {
        if (stack.isEmpty()) return;
        player.getInventory().insertStack(stack);
        if (!stack.isEmpty()) player.dropItem(stack, false);
    }

    private static void click(ServerWorld world, BlockPos pos) {
        world.playSound(null, pos, SoundEvents.UI_BUTTON_CLICK.value(), SoundCategory.PLAYERS, 0.15f, 1.6f);
    }
}
