package com.main.fast_irons_spellbooks_addition.spells.physical;

import com.main.fast_irons_spellbooks_addition.FastIronsSpellbooksAddition;
import com.main.fast_irons_spellbooks_addition.entity.spells.magic.ExplosionRitual;
import com.main.fast_irons_spellbooks_addition.event.FastSpellOnCastEvent;
import com.main.fast_irons_spellbooks_addition.util.FastAttributeUtil;
import io.redspace.ironsspellbooks.api.config.DefaultConfig;
import io.redspace.ironsspellbooks.api.magic.MagicData;
import io.redspace.ironsspellbooks.api.registry.SchoolRegistry;
import io.redspace.ironsspellbooks.api.spells.*;
import io.redspace.ironsspellbooks.api.util.Utils;
import io.redspace.ironsspellbooks.player.ClientMagicData;
import io.redspace.ironsspellbooks.util.ParticleHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.registries.ForgeRegistries;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Optional;

/**
 * 爆裂魔法：200 tick（10 秒）长吟唱，唱完在目标上方开出法阵，光矛落下即结算。
 *
 * <h2>表现与吟唱的对齐方式</h2>
 * <p>法阵实体 {@link ExplosionRitual} 在<b>起手那一刻</b>就生成在目标位置，它动画的前 10 秒
 * 就是这 10 秒吟唱的蓄力：三环反向旋转 → 中心结晶脉动 → 地面法阵逐段浮现。
 * 动画第 10 秒正好是吟唱结束的点，只要让动画跟着实体年龄走，落束与吟唱天然同帧，不需要额外的同步包。
 * ISS 的 LONG 吟唱要玩家松手才真正结束，多按的那几 tick 会让动画停在 10 秒那一帧，
 * 引爆时再从 10 秒接着放爆炸段（详见 {@link ExplosionRitual}）。</p>
 *
 * <p>吟唱期间每 {@value #RETARGET_INTERVAL} tick 把法阵挪到当前准星指向的位置，
 * 保留原来「唱到最后一刻还能改目标」的手感；松手后法阵定格，光矛落在定格处。</p>
 */
public class ExplosionSpell extends AbstractSpell {
    private static final ResourceLocation spellId =
            FastIronsSpellbooksAddition.id("explosion");

    /**
     * 吟唱音效由 KubeJS 注册（kubejs/assets/kubejs/sounds.json + startup_scripts/sounds/register.js），
     * 这里只按 id 取，不做注册表登记。
     */
    private static final ResourceLocation chantSoundId =
            new ResourceLocation("kubejs", "explosion1");

    /** 爆炸半径（格），同时决定法阵模型的整体缩放 */
    private static final float EXPLOSION_RADIUS = 32.0F;
    /** 取目标的最远距离 */
    private static final double TARGET_RANGE = 64.0D;
    /** 吟唱期间重新对准的间隔（tick） */
    private static final int RETARGET_INTERVAL = 2;
    /** 法阵往地面吸的最大距离：打空中实体时也尽量让地面法阵贴地 */
    private static final double GROUND_SNAP = 6.0D;

    private final DefaultConfig defaultConfig = new DefaultConfig()
            .setMinRarity(SpellRarity.COMMON)
            .setSchoolResource(SchoolRegistry.FIRE.getId())
            .setMaxLevel(1)
            .setCooldownSeconds(0)
            .setAllowCrafting(false)
            .build();

    public ExplosionSpell() {
        this.baseManaCost = 0;
        this.manaCostPerLevel = 0;
        this.castTime = 200;
        this.baseSpellPower = 1;
        this.spellPowerPerLevel = 0;
    }

    @Override
    public ResourceLocation getSpellResource() {
        return spellId;
    }

    @Override
    public DefaultConfig getDefaultConfig() {
        return defaultConfig;
    }

    @Override
    public CastType getCastType() {
        return CastType.LONG;
    }

    @Override
    public boolean allowLooting() {
        return false;
    }

    @Override
    public boolean canBeInterrupted(Player player) {
        return false;
    }

    /**
     * 吟唱音效（照 ISS HeatSurgeSpell / BlackHoleSpell 的写法：起手音 + 取消时停音）
     */
    @Override
    public Optional<SoundEvent> getCastStartSound() {
        return Optional.ofNullable(ForgeRegistries.SOUND_EVENTS.getValue(chantSoundId));
    }

    /**
     * 手动打断（松开右键 / 换法术触发 CancelCastPacket）时让客户端停掉吟唱音
     */
    @Override
    public boolean stopSoundOnCancel() {
        return true;
    }

    // ------------------------------------------------------------ 吟唱

    /**
     * 起手：在目标位置立起法阵。法阵自己跑 12 秒动画，前 10 秒正好对上这次吟唱。
     */
    @Override
    public void onServerPreCast(Level level, int spellLevel, LivingEntity entity, @Nullable MagicData playerMagicData) {
        super.onServerPreCast(level, spellLevel, entity, playerMagicData);
        if (level.isClientSide || playerMagicData == null) {
            return;
        }
        ensureRitual(level, entity, playerMagicData);
    }

    /**
     * 吟唱途中的蓄力粒子，配合法阵与客户端脚下的魔法阵（{@code ExplosionChantLayer}）
     * 以及目标处 bbmodel 法阵的同步蓄力。
     * 粒子照基岩版的 {@code explosion_orb_charge}：在施法者周围一个圆柱体里不断冒红色火星并上飘，
     * 每 20 tick 补一圈更规整的环，读起来是「在聚气」。
     * 只在服务端发、走原版粒子包，不需要额外网络代码。
     */
    @Override
    public void onServerCastTick(Level level, int spellLevel, LivingEntity entity, @Nullable MagicData playerMagicData) {
        super.onServerCastTick(level, spellLevel, entity, playerMagicData);
        if (!(level instanceof ServerLevel serverLevel)) {
            return;
        }

        // 柱状火星：每 2 tick 一把，随机落在半径 1.1、高度 0.9 的范围里
        if (entity.tickCount % 2 == 0) {
            serverLevel.sendParticles(
                    ParticleHelper.EMBERS,
                    entity.getX(),
                    entity.getY() + 0.9,
                    entity.getZ(),
                    4, 1.1, 0.9, 1.1, 0.01
            );
        }

        // 每 20 tick 一圈更规整的环，给个节拍
        if (entity.tickCount % 20 == 0) {
            final int points = 8;
            for (int i = 0; i < points; i++) {
                double angle = (entity.tickCount / 20.0 + i) * Mth.TWO_PI / points;
                serverLevel.sendParticles(
                        ParticleHelper.EMBERS,
                        entity.getX() + Math.cos(angle) * 2.2,
                        entity.getY() + 0.3,
                        entity.getZ() + Math.sin(angle) * 2.2,
                        1, 0.0, 0.05, 0.0, 0.0
                );
            }
        }

        // 法阵跟着准星走：保留「唱到最后一刻还能改目标」的手感
        if (entity.tickCount % RETARGET_INTERVAL == 0) {
            ExplosionRitual ritual = ensureRitual(level, entity, playerMagicData);
            if (ritual != null) {
                Vec3 target = groundPoint(level, entity, findTarget(entity));
                ritual.setPos(target.x, target.y, target.z);
            }
        }
    }

    /**
     * 取（必要时补建）这一发法术的法阵。起手时 {@code onServerPreCast} 会建好；
     * 这里兜底，避免非玩家施法者（走不到 preCast 的路径）到最后没有东西可炸。
     */
    @Nullable
    private ExplosionRitual ensureRitual(Level level, LivingEntity caster, @Nullable MagicData magicData) {
        if (magicData == null) {
            return null;
        }
        if (magicData.getAdditionalCastData() instanceof RitualCastData castData) {
            return castData.ritual.isRemoved() ? null : castData.ritual;
        }
        Vec3 target = groundPoint(level, caster, findTarget(caster));
        ExplosionRitual ritual = new ExplosionRitual(level, target, caster, EXPLOSION_RADIUS);
        level.addFreshEntity(ritual);
        magicData.setAdditionalCastData(new RitualCastData(ritual));
        return ritual;
    }

    @Override
    public int getEffectiveCastTime(int spellLevel, @Nullable LivingEntity entity) {
        return getCastTime(spellLevel);
    }

    @Override
    public List<MutableComponent> getUniqueInfo(int spellLevel, LivingEntity caster) {
        return List.of(
                Component.translatable("ui.irons_spellbooks.damage", getDamageText(spellLevel, caster))
        );
    }

    private float getDamage(int spellLevel, LivingEntity entity) {
        // 和本 mod 其他法术保持一致：每升 1 级 +10% 伤害
        return 30 * FastAttributeUtil.getMagicAttack(entity)
                * (1f + ((spellLevel - 1) * 0.1f))
                * getDamageUp(spellLevel, entity);
    }

    private float getDamageUp(int spellLevel, LivingEntity entity) {
        Level world = entity.level();
        MagicData magicData = MagicData.getPlayerMagicData(entity);
        float mana = magicData.getMana();
        if (world.isClientSide) {
            mana = ClientMagicData.getPlayerMana();
        }
        return 1.0f + (mana / 100.0f) * 0.01f;
    }

    private float getDamageText(int spellLevel, LivingEntity entity) {
        if (entity != null) {
            return getDamage(spellLevel, entity);
        }
        return 0;
    }

    // ------------------------------------------------------------ 引爆

    /**
     * 吟唱结束：交给法阵引爆。伤害数值在这里算好传过去，法阵在光矛落地那 2 tick 后结算。
     * 原来的「从 20 格高掉一颗火球、落地才炸」被法阵自己的落束动画取代，落点就是法阵位置。
     */
    @Override
    public void onCast(
            Level world,
            int spellLevel,
            LivingEntity caster,
            CastSource castSource,
            MagicData magicData
    ) {
        var event = new FastSpellOnCastEvent(caster, spellLevel, getSpellId(), this);
        ExplosionRitual ritual = ritualOf(magicData);
        if (!MinecraftForge.EVENT_BUS.post(event)) {
            if (ritual != null) {
                ritual.detonate(getDamage(spellLevel, caster));
            }
            magicData.setMana(0);
        } else if (ritual != null) {
            // KubeJS 那边否掉了这一发：法阵静默撤掉，不留下一发无主的爆炸
            ritual.dismiss();
        }
        super.onCast(world, spellLevel, caster, castSource, magicData);
    }

    // ------------------------------------------------------------ 目标

    /** 和原来 onCast 里的取点逻辑完全一致：先实体、再方块、最后射程尽头 */
    private Vec3 findTarget(LivingEntity caster) {
        Level world = caster.level();
        Vec3 start = caster.getEyePosition();
        Vec3 look = caster.getLookAngle();
        Vec3 end = start.add(look.scale(TARGET_RANGE));

        EntityHitResult entityHit = ProjectileUtil.getEntityHitResult(
                world,
                caster,
                start,
                end,
                caster.getBoundingBox().expandTowards(look.scale(TARGET_RANGE)).inflate(1.5),
                (entity) -> !entity.isSpectator() && entity.isPickable() && entity != caster
        );
        if (entityHit != null) {
            return entityHit.getEntity().getBoundingBox().getCenter();
        }

        HitResult blockHit = caster.pick(TARGET_RANGE, 0, false);
        if (blockHit.getType() != HitResult.Type.MISS) {
            return blockHit.getLocation();
        }
        return end;
    }

    /** 打空中实体时把法阵吸到脚下，地面法阵才不会浮在半空；够不到就保持原点 */
    private Vec3 groundPoint(Level level, LivingEntity caster, Vec3 pos) {
        HitResult ground = Utils.raycastForBlock(level, pos, pos.subtract(0, GROUND_SNAP, 0), ClipContext.Fluid.NONE);
        if (ground.getType() == HitResult.Type.MISS) {
            return pos;
        }
        return ground.getLocation().add(0, 0.02D, 0);
    }

    @Nullable
    private static ExplosionRitual ritualOf(@Nullable MagicData magicData) {
        if (magicData == null) {
            return null;
        }
        if (magicData.getAdditionalCastData() instanceof RitualCastData castData && !castData.ritual.isRemoved()) {
            return castData.ritual;
        }
        return null;
    }

    /**
     * 挂在 {@link MagicData#getAdditionalCastData()} 上的法阵句柄。
     * ISS 在施法结束 / 取消时都会 {@code reset()} 一次，这里把还没引爆的法阵静默撤掉，
     * 已经引爆的（{@code detonate} 之后）不受影响。
     */
    private record RitualCastData(ExplosionRitual ritual) implements ICastData {
        @Override
        public void reset() {
            ritual.dismiss();
        }
    }
}
