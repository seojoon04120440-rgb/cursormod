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
    /** Docked = resting "on the screen": drawn as a HUD sprite by the owner, invisible in the world. */
    private static final TrackedData<Boolean> DOCKED =
            DataTracker.registerData(CursorEntity.class, TrackedDataHandlerRegistry.BOOLEAN);
    private static final TrackedData<Integer> OWNER_ID =
            DataTracker.registerData(CursorEntity.class, TrackedDataHandlerRegistry.INTEGER);

    private Vec3d target;
    private int lastTouched;

    public CursorEntity(EntityType<? extends CursorEntity> type, World world) {
        super(type, world);
        this.noClip = true;
        this.setNoGravity(true);
        this.setInvulnerable(true);
    }

    @Override
    protected void initDataTracker(DataTracker.Builder builder) {
        builder.add(TIER, 0);
        builder.add(CLICKING, false);
        builder.add(DOCKED, false);
        builder.add(OWNER_ID, -1);
    }

    public int getTier() { return this.dataTracker.get(TIER); }

    public void setTier(int tier) {
        if (getTier() != tier) this.dataTracker.set(TIER, tier);
    }

    public boolean isClicking() { return this.dataTracker.get(CLICKING); }

    public void setClicking(boolean clicking) {
        if (isClicking() != clicking) this.dataTracker.set(CLICKING, clicking);
    }

    public boolean isDocked() { return this.dataTracker.get(DOCKED); }

    public void setDocked(boolean docked) {
        if (isDocked() != docked) this.dataTracker.set(DOCKED, docked);
    }

    public int getOwnerId() { return this.dataTracker.get(OWNER_ID); }

    public void setOwnerId(int id) {
        if (getOwnerId() != id) this.dataTracker.set(OWNER_ID, id);
    }

    // Stable per-cursor numbers derived from the UUID, so the server and the client agree on them.
    private static float unit(long bits, int shift) {
        return ((bits >>> shift) & 0xFFFF) / 65535f;
    }

    /** Spread offsets in -1..1 so a crowd doesn't stack on a single pixel. */
    public float jx() { return unit(getUuid().getMostSignificantBits(), 0) * 2f - 1f; }
    public float jy() { return unit(getUuid().getMostSignificantBits(), 16) * 2f - 1f; }
    public float jz() { return unit(getUuid().getMostSignificantBits(), 32) * 2f - 1f; }

    /**
     * Where this cursor rests on the screen, in normalized screen coords (-1..1, +y = up).
     * Only the outer band of the screen is used, away from the crosshair and the hotbar.
     */
    public float slotX() { return slot()[0]; }

    public float slotY() { return slot()[1]; }

    private float[] slot() {
        long bits = getUuid().getLeastSignificantBits();
        double th = unit(bits, 0) * Math.PI * 2;
        double r = 0.78 + 0.17 * unit(bits, 16);
        float x = (float) (Math.cos(th) * r);
        float y = (float) (Math.sin(th) * r * 0.82);
        if (y < -0.45f && Math.abs(x) < 0.55f) {
            // that's where the hotbar is: slide out to the side
            x = Math.copySign(0.55f + 0.35f * unit(bits, 32), x == 0 ? 1 : x);
        }
        return new float[]{x, y};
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
        if (target != null && !isDocked()) {
            Vec3d pos = this.getPos();
            Vec3d d = target.subtract(pos);
            double len = d.length();
            if (len > 48) {
                this.setPosition(target);
            } else if (len > 1.0E-3) {
                double speed = Math.min(len * 0.4, 2.5);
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
