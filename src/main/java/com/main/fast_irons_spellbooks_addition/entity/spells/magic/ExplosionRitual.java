package com.main.fast_irons_spellbooks_addition.entity.spells.magic;

import com.main.fast_irons_spellbooks_addition.registry.FastEntityRegistry;
import io.redspace.ironsspellbooks.api.registry.SpellRegistry;
import io.redspace.ironsspellbooks.api.util.Utils;
import io.redspace.ironsspellbooks.config.ServerConfigs;
import io.redspace.ironsspellbooks.damage.DamageSources;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.level.ExplosionEvent;
import org.jetbrains.annotations.Nullable;

/**
 * 爆裂魔法的吟唱法阵：整段表现由 bbmodel 的 12 秒动画驱动，伤害在光束落地那一帧结算。
 *
 * <p>时间轴（与 {@code effect/explosion_ritual.json} 里烘焙好的关键帧一一对应）：</p>
 * <ul>
 *   <li>0~10s 蓄力：天空三重法阵反向旋转、中心结晶心脏脉动、地面法阵逐段浮现</li>
 *   <li>10s 收束：所有环向内塌缩 —— 与 200 tick 的吟唱时长对齐</li>
 *   <li>10.1s 落束：光矛从阵心砸到地面，2 tick 后结算伤害</li>
 *   <li>10.1~12s 余波：火球上涌、贴地冲击波、余烬四散</li>
 * </ul>
 *
 * <h2>为什么会「停」在 10s</h2>
 * <p>ISS 的 LONG 吟唱要玩家松手才真正结束，松手时刻通常比 200 tick 略晚几个 tick。
 * 客户端把蓄力段的动画时间夹在 {@link #CHARGE_TIME}，多按的那一小段就停在「即将炸开」的那一帧；
 * 服务端 {@link #detonate(float)} 一到，画面从 10s 接着放爆炸段，不会出现动画先炸、吟唱还在读条的情况。</p>
 */
public class ExplosionRitual extends Entity {

    /** 蓄力段结束、落束开始的时间点（秒） */
    public static final float CHARGE_TIME = 10.0F;
    /** 落束之后余波的长度（秒） */
    public static final float AFTERMATH_TIME = 2.0F;
    /** detonate 到真正结算之间留的 tick，让光矛先落到地面 */
    private static final int IMPACT_DELAY = 2;
    /** 蓄力最长时间：玩家一直不松手时的保险，避免实体常驻 */
    private static final int MAX_CHARGE_TICKS = 1200;

    /** 模型半径（格）：决定整体缩放，与爆炸半径同步 */
    private static final EntityDataAccessor<Float> DATA_RADIUS =
            SynchedEntityData.defineId(ExplosionRitual.class, EntityDataSerializers.FLOAT);
    /** 引爆指令发出的 tick；-1 表示还在蓄力 */
    private static final EntityDataAccessor<Integer> DATA_DETONATE_TICK =
            SynchedEntityData.defineId(ExplosionRitual.class, EntityDataSerializers.INT);

    @Nullable
    private LivingEntity caster;
    private float damage;
    /** 服务端：已经发出引爆指令 */
    private boolean detonating;
    /** 服务端：伤害已经结算 */
    private boolean exploded;

    public ExplosionRitual(EntityType<? extends ExplosionRitual> type, Level level) {
        super(type, level);
        this.noPhysics = true;
        this.setNoGravity(true);
    }

    public ExplosionRitual(Level level, Vec3 pos, LivingEntity caster, float radius) {
        this(FastEntityRegistry.EXPLOSION_RITUAL.get(), level);
        this.setPos(pos.x, pos.y, pos.z);
        this.caster = caster;
        this.setRadius(radius);
    }

    @Override
    protected void defineSynchedData() {
        this.entityData.define(DATA_RADIUS, 8.0F);
        this.entityData.define(DATA_DETONATE_TICK, -1);
    }

    public float getRadius() {
        return this.entityData.get(DATA_RADIUS);
    }

    public void setRadius(float radius) {
        this.entityData.set(DATA_RADIUS, radius);
    }

    @Nullable
    public LivingEntity getCaster() {
        return this.caster;
    }

    /** 模型整体缩放：bbmodel 里爆炸段本体约 4 格宽，按半径放大到与爆炸范围相称 */
    public float getRenderScale() {
        return this.getRadius() * 0.25F;
    }

    // ------------------------------------------------------------ 服务端

    /**
     * 吟唱结束：发出引爆指令。伤害不在这里结算，等光矛落地那 2 tick。
     * 重复调用无效。
     */
    public void detonate(float damage) {
        if (this.level().isClientSide || this.detonating) {
            return;
        }
        this.detonating = true;
        this.damage = damage;
        this.entityData.set(DATA_DETONATE_TICK, this.tickCount);
    }

    /** 吟唱被打断 / 施法者死亡：静默撤掉，不炸 */
    public void dismiss() {
        if (!this.detonating) {
            this.discard();
        }
    }

    @Override
    public void tick() {
        super.tick();
        if (this.level().isClientSide) {
            return;
        }

        if (this.caster != null && !this.caster.isAlive()) {
            this.discard();
            return;
        }

        int detonateTick = this.entityData.get(DATA_DETONATE_TICK);
        if (detonateTick < 0) {
            if (this.tickCount > MAX_CHARGE_TICKS) {
                this.discard();
            }
            return;
        }

        if (!this.exploded && this.tickCount >= detonateTick + IMPACT_DELAY) {
            this.exploded = true;
            this.explode();
        }
        if (this.tickCount > detonateTick + IMPACT_DELAY + (int) (AFTERMATH_TIME * 20.0F) + 2) {
            this.discard();
        }
    }

    /**
     * 结算：距离衰减 + 视线判定 + 可选的地形破坏，数值与原来的 {@code ExplosionProjectile#onHit} 一致，
     * 只是把「命中点」换成了法阵所在的位置。
     */
    private void explode() {
        Level level = this.level();
        Vec3 center = this.position();
        float radius = this.getRadius();
        double radiusSqr = (double) radius * radius;

        Vec3 losPoint = Utils.raycastForBlock(level, center, center.add(0, 2, 0), ClipContext.Fluid.NONE).getLocation();
        for (Entity entity : level.getEntities(this, this.getBoundingBox().inflate(radius))) {
            if (entity == this.caster || !canHurt(entity)) {
                continue;
            }
            double distanceSqr = entity.distanceToSqr(center);
            if (distanceSqr >= radiusSqr) {
                continue;
            }
            if (!Utils.hasLineOfSight(level, losPoint, entity.getBoundingBox().getCenter(), true)) {
                continue;
            }
            double falloff = 1.0D - distanceSqr / radiusSqr;
            DamageSources.applyDamage(entity, (float) (this.damage * falloff),
                    SpellRegistry.FIREBALL_SPELL.get().getDamageSource(this, this.caster));
        }

        if (ServerConfigs.SPELL_GREIFING.get()) {
            Explosion explosion = new Explosion(level, null,
                    SpellRegistry.FIREBALL_SPELL.get().getDamageSource(this, this.caster), null,
                    center.x, center.y, center.z, radius / 2.0F, true, Explosion.BlockInteraction.DESTROY);
            if (!MinecraftForge.EVENT_BUS.post(new ExplosionEvent.Start(level, explosion))) {
                explosion.explode();
                explosion.finalizeExplosion(false);
            }
        }

        this.playSound(SoundEvents.GENERIC_EXPLODE, 4.0F,
                (1.0F + (level.random.nextFloat() - level.random.nextFloat()) * 0.2F) * 0.7F);
    }

    private boolean canHurt(Entity entity) {
        if (entity == this || !entity.isAlive()) {
            return false;
        }
        if (this.caster == null) {
            return true;
        }
        return !(this.caster.isAlliedTo(entity) || entity.isAlliedTo(this.caster));
    }

    // ------------------------------------------------------------ 客户端

    /** 客户端动画时间：蓄力段夹在 {@link #CHARGE_TIME}，引爆后从 10s 接着往下放 */
    public float getAnimationTime(float partialTick) {
        float age = (this.tickCount + partialTick) / 20.0F;
        int detonateTick = this.entityData.get(DATA_DETONATE_TICK);
        if (detonateTick < 0) {
            return Math.min(age, CHARGE_TIME);
        }
        return CHARGE_TIME + Math.max(0.0F, age - detonateTick / 20.0F);
    }

    // ------------------------------------------------------------ 杂项

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
        this.setRadius(tag.getFloat("Radius"));
        this.tickCount = tag.getInt("Age");
        this.entityData.set(DATA_DETONATE_TICK, tag.getInt("DetonateTick"));
        this.detonating = tag.getBoolean("Detonating");
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
        tag.putFloat("Radius", this.getRadius());
        tag.putInt("Age", this.tickCount);
        tag.putInt("DetonateTick", this.entityData.get(DATA_DETONATE_TICK));
        tag.putBoolean("Detonating", this.detonating);
    }

    @Override
    public boolean shouldBeSaved() {
        return false;
    }

    @Override
    public boolean isPickable() {
        return false;
    }

    @Override
    public boolean canBeCollidedWith() {
        return false;
    }
}
