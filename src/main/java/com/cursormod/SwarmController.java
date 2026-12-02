package com.cursormod;

import net.minecraft.advancement.AdvancementEntry;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.entity.Entity;
import net.minecraft.entity.ItemEntity;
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
    public static final int MAX_CURSORS = 120;
    private static final String[] TIER_NAMES = {"맨손", "나무", "돌", "철", "다이아몬드", "네더라이트"};
    private static final Formatting[] TIER_COLORS = {
            Formatting.WHITE, Formatting.GOLD, Formatting.GRAY, Formatting.WHITE, Formatting.AQUA, Formatting.DARK_PURPLE};

    private final UUID owner;
    private final List<CursorEntity> cursors = new ArrayList<>();

    public boolean autoGather = true;
    public boolean pickupItems = true;
    public boolean autoCraft = true;
    public int bonusCursors = 0;

    private int desired = 3;
    private int tier = 0;
    private boolean initialized = false;
    private long ticks = 0;

    // jobs
    private final LinkedHashSet<BlockPos> mineQueue = new LinkedHashSet<>();
    private BlockPos breakingPos = null;
    private float breakProgress = 0;
    private int breakerId = 0;
    /** How far in front of the eyes the "screen plane" sits (shrinks when a wall is close). */
    private double viewDist = 3.5;
    private final ArrayDeque<BuildStep> buildQueue = new ArrayDeque<>();
    private int timeDragTicks = 0;
    private long timeDragTarget = 0;
    private int craftAnim = 0;
    private BlockPos lavaSpot = null;
    private int lavaAnim = 0;
    private final AutoCrafter.FuelState fuel = new AutoCrafter.FuelState();
    /** cos of the half-angle of the "on screen" cone (about 40 degrees). */
    private static final double VIEW_COS = 0.76;

    private record BuildStep(BlockPos pos, BlockState state) { }

    public SwarmController(UUID owner) {
        this.owner = owner;
        boolean[] saved = Settings.get(owner);
        if (saved != null) {
            this.autoGather = saved[0];
            this.pickupItems = saved[1];
            this.autoCraft = saved[2];
        }
    }

    // ------------------------------------------------------------------ main loop

    public void tick(ServerPlayerEntity player) {
        ticks++;
        ServerWorld world = player.getServerWorld();
        if (ticks % 20 == 1) updateStats(player);
        syncCursors(player, world);
        if (cursors.isEmpty()) return;

        List<Vec3d> work = new ArrayList<>();
        viewDist = computeViewDist(player, world);

        if (timeDragTicks > 0) {
            tickTimeDrag(player, world, work);
        } else {
            if (!buildQueue.isEmpty()) tickBuild(player, world, work);
            tickCombat(player, world, work);
            if (!mineQueue.isEmpty()) tickMining(player, world, work);
            tickCrafting(player, world, work);
            tickLava(player, world, work);
            tickItems(player, world, work);
            if (autoGather && mineQueue.isEmpty() && ticks % 30 == 0) autoScan(player, world);
        }

        assign(player, work);
    }

    private void assign(ServerPlayerEntity player, List<Vec3d> work) {
        int n = cursors.size();
        for (int i = 0; i < n; i++) {
            CursorEntity c = cursors.get(i);
            c.touch();
            c.setTier(tier);
            if (work.isEmpty()) {
                // idle: hover inside the player's view, like pointers resting on the screen
                // spread on a ring around the edge of the view so the crosshair stays clear
                double theta = Math.atan2(c.jy, c.jx) + ticks * 0.004 + Math.sin(ticks * 0.03 + i) * 0.05;
                double ring = 0.62 + 0.38 * Math.abs(c.jz);
                double k = viewDist / 3.5;
                c.setTarget(screenPoint(player, Math.cos(theta) * ring * 2.0 * k,
                        Math.sin(theta) * ring * 1.1 * k + Math.sin(ticks * 0.07 + i) * 0.04, viewDist));
                c.setClicking(false);
            } else {
                Vec3d p = work.get(i % work.size());
                double spread = timeDragTicks > 0 ? 1.6 : 0.55;
                Vec3d t = p.add(c.jx * spread, c.jy * spread * 0.6, c.jz * spread);
                c.setTarget(t);
                boolean near = c.getPos().squaredDistanceTo(t) < 2.5;
                c.setClicking(near && ((ticks + i) % 6) < 2);
            }
        }
    }

    private static Vec3d screenPoint(ServerPlayerEntity player, double right, double up) {
        return screenPoint(player, right, up, 3.5);
    }

    /** Distance to the first wall straight ahead, so idle cursors never hide inside blocks. */
    private static double computeViewDist(ServerPlayerEntity player, ServerWorld world) {
        Vec3d eye = player.getEyePos();
        Vec3d end = eye.add(player.getRotationVec(1.0f).multiply(3.5));
        BlockHitResult hit = world.raycast(new RaycastContext(eye, end,
                RaycastContext.ShapeType.COLLIDER, RaycastContext.FluidHandling.NONE, player));
        if (hit.getType() == HitResult.Type.MISS) return 3.5;
        return MathHelper.clamp(hit.getPos().distanceTo(eye) - 0.4, 1.2, 3.5);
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
        Settings.put(owner, autoGather, pickupItems, autoCraft);
        player.sendMessage(Text.literal(on ? "🖱 아이템 줍기: 켜짐" : "🖱 아이템 줍기: 꺼짐")
                .formatted(on ? Formatting.GREEN : Formatting.GRAY), true);
    }

    public void setAutoGather(ServerPlayerEntity player, boolean on) {
        autoGather = on;
        if (!on) mineQueue.clear();
        Settings.put(owner, autoGather, pickupItems, autoCraft);
        player.sendMessage(Text.literal(on ? "🖱 자동 채집: 켜짐" : "🖱 자동 채집: 꺼짐")
                .formatted(on ? Formatting.GREEN : Formatting.GRAY), true);
    }

    public void setAutoCraft(ServerPlayerEntity player, boolean on) {
        autoCraft = on;
        Settings.put(owner, autoGather, pickupItems, autoCraft);
        player.sendMessage(Text.literal(on ? "🖱 자동 제작: 켜짐" : "🖱 자동 제작: 꺼짐")
                .formatted(on ? Formatting.GREEN : Formatting.GRAY), true);
    }

    // ------------------------------------------------------------------ swarm size / tier

    private void updateStats(ServerPlayerEntity player) {
        int newTier = computeTier(player);
        int adv = countAdvancements(player);
        int newDesired = Math.min(MAX_CURSORS, 3 + adv * 2 + bonusCursors);

        if (initialized) {
            if (newDesired > desired) {
                player.sendMessage(Text.literal("🖱 커서 +" + (newDesired - desired) + "  (총 " + newDesired + "개)")
                        .formatted(Formatting.YELLOW), true);
                player.getServerWorld().playSound(null, player.getBlockPos(),
                        SoundEvents.ENTITY_EXPERIENCE_ORB_PICKUP, SoundCategory.PLAYERS, 0.6f, 1.4f);
            }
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

    private static int countAdvancements(ServerPlayerEntity player) {
        var server = player.getServer();
        if (server == null) return 0;
        int done = 0;
        for (AdvancementEntry entry : server.getAdvancementLoader().getAdvancements()) {
            if (entry.value().display().isEmpty()) continue; // skip recipe unlocks
            if (player.getAdvancementTracker().getProgress(entry).isDone()) done++;
        }
        return done;
    }

    private void syncCursors(ServerPlayerEntity player, ServerWorld world) {
        cursors.removeIf(c -> c.isRemoved() || c.getWorld() != world);
        while (cursors.size() < desired) {
            CursorEntity c = new CursorEntity(CursorMod.CURSOR, world);
            c.setPosition(screenPoint(player, (world.random.nextDouble() - 0.5) * 3, (world.random.nextDouble() - 0.5) * 1.6));
            c.setTier(tier);
            c.touch();
            world.spawnEntity(c);
            if (initialized) {
                Vec3d at = c.getPos();
                world.spawnParticles(ParticleTypes.END_ROD, at.x, at.y, at.z, 4, 0.05, 0.05, 0.05, 0.03);
            }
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
                + " · 아이템 줍기: " + (pickupItems ? "켜짐" : "꺼짐") + " · 자동 제작: " + (autoCraft ? "켜짐" : "꺼짐");
    }

    // ------------------------------------------------------------------ combat

    private void tickCombat(ServerPlayerEntity player, ServerWorld world, List<Vec3d> work) {
        boolean end = world.getRegistryKey() == World.END;
        double range = end ? 96 : 16;
        Box box = player.getBoundingBox().expand(range);

        List<Entity> targets = new ArrayList<>();
        targets.addAll(world.getEntitiesByClass(LivingEntity.class, box, e ->
                e instanceof Monster && e.isAlive()
                        && !(e instanceof Angerable a && !a.hasAngerTime())
                        && inView(player, aimPoint(e))
                        && (e instanceof EnderDragonEntity || player.canSee(e))));
        if (end) targets.addAll(world.getEntitiesByClass(EndCrystalEntity.class, box,
                e -> e.isAlive() && inView(player, e.getPos())));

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
        if (craftAnim > 0) {
            craftAnim--;
            // a few cursors hover where the crafting popup appears (right of the crosshair)
            double k = viewDist / 3.5;
            work.add(screenPoint(player, 0.9 * k, 0.2 * k, viewDist));
            work.add(screenPoint(player, 1.3 * k, -0.1 * k, viewDist));
        }
        if (!autoCraft || ticks % 30 != 5 || craftAnim > 0) return;

        AutoCrafter.Result made = AutoCrafter.craftNext(player);
        if (made == null) made = AutoCrafter.smelt(player, fuel);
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
            work.add(Vec3d.ofCenter(lavaSpot).add(0, 0.6, 0));
        }
        if (ticks % 10 != 3) return;
        if (AutoCrafter.count(player, Items.WATER_BUCKET) == 0) return;

        BlockPos c = player.getBlockPos();
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        for (BlockPos p : BlockPos.iterate(c.add(-5, -3, -5), c.add(5, 2, 5))) {
            FluidState f = world.getFluidState(p);
            if (f.isOf(Fluids.LAVA) && f.isStill() && inView(player, Vec3d.ofCenter(p))) {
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
            work.add(Vec3d.ofCenter(s.pos()));
            if (++shown >= 2) break;
        }
        if (ticks % 3 != 0) return;
        BuildStep step = buildQueue.poll();
        if (step == null) return;
        if (!world.canPlayerModifyAt(player, step.pos())) return;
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
