package com.cursormod;

import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.data.DataTracker;
import net.minecraft.entity.data.TrackedData;
import net.minecraft.entity.data.TrackedDataHandlerRegistry;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

/**
 * A floating mouse cursor. It has no AI of its own: the owner's {@link SwarmController}
 * tells it where to fly every tick; the cursor just glides toward that point.
 */
public class CursorEntity extends Entity {
    private static final TrackedData<Integer> TIER =
            DataTracker.registerData(CursorEntity.class, TrackedDataHandlerRegistry.INTEGER);
    private static final TrackedData<Boolean> CLICKING =
            DataTracker.registerData(CursorEntity.class, TrackedDataHandlerRegistry.BOOLEAN);

    private Vec3d target;
    private int lastTouched;
    /** Stable per-cursor offset so a crowd doesn't stack on a single pixel. */
    public final float jx, jy, jz;

    public CursorEntity(EntityType<? extends CursorEntity> type, World world) {
        super(type, world);
        this.noClip = true;
        this.setNoGravity(true);
        this.setInvulnerable(true);
        this.jx = this.random.nextFloat() * 2f - 1f;
        this.jy = this.random.nextFloat() * 2f - 1f;
        this.jz = this.random.nextFloat() * 2f - 1f;
    }

    @Override
    protected void initDataTracker(DataTracker.Builder builder) {
        builder.add(TIER, 0);
        builder.add(CLICKING, false);
    }

    public int getTier() { return this.dataTracker.get(TIER); }

    public void setTier(int tier) {
        if (getTier() != tier) this.dataTracker.set(TIER, tier);
    }

    public boolean isClicking() { return this.dataTracker.get(CLICKING); }

    public void setClicking(boolean clicking) {
        if (isClicking() != clicking) this.dataTracker.set(CLICKING, clicking);
    }

    public void setTarget(Vec3d target) { this.target = target; }

    public Vec3d getTarget() { return target; }

    /** Called by the controller each tick; an untouched cursor removes itself. */
    public void touch() { this.lastTouched = this.age; }

    @Override
    public void tick() {
        super.tick();
        if (this.getWorld().isClient) return;
        if (this.age - this.lastTouched > 40) {
            this.discard();
            return;
        }
        if (target != null) {
            Vec3d pos = this.getPos();
            Vec3d d = target.subtract(pos);
            double len = d.length();
            if (len > 48) {
                this.setPosition(target);
            } else if (len > 1.0E-3) {
                double speed = Math.min(len * 0.35, 1.6);
                this.setPosition(pos.add(d.multiply(speed / len)));
            }
        }
    }

    @Override
    public boolean isAttackable() { return false; }

    @Override
    public boolean isPushable() { return false; }

    @Override
    public boolean shouldSave() { return false; }

    @Override
    protected void readCustomDataFromNbt(NbtCompound nbt) { }

    @Override
    protected void writeCustomDataToNbt(NbtCompound nbt) { }
}
