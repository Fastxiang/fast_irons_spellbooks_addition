package com.main.fast_irons_spellbooks_addition.spells.physical;

import com.main.fast_irons_spellbooks_addition.FastIronsSpellbooksAddition;
import com.main.fast_irons_spellbooks_addition.event.BasicAttackHitEvent;
import com.main.fast_irons_spellbooks_addition.event.BasicAttackMissEvent;
import com.main.fast_irons_spellbooks_addition.event.BasicAttackPreEvent;
import com.main.fast_irons_spellbooks_addition.registry.FastSchoolRegistry;
import com.main.fast_irons_spellbooks_addition.util.FastAttributeUtil;
import io.redspace.ironsspellbooks.api.config.DefaultConfig;
import io.redspace.ironsspellbooks.api.magic.MagicData;
import io.redspace.ironsspellbooks.api.spells.AbstractSpell;
import io.redspace.ironsspellbooks.api.spells.CastSource;
import io.redspace.ironsspellbooks.api.spells.CastType;
import io.redspace.ironsspellbooks.api.spells.SpellRarity;
import io.redspace.ironsspellbooks.api.util.AnimationHolder;
import io.redspace.ironsspellbooks.api.util.Utils;
import io.redspace.ironsspellbooks.capabilities.magic.PlayerRecasts;
import io.redspace.ironsspellbooks.capabilities.magic.RecastInstance;
import io.redspace.ironsspellbooks.player.ClientMagicData;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.MinecraftForge;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 【大剑横扫】大剑武装状态下左键打出的三段连击。
 *
 * <h2>结构和物理三连击（{@link TripleStrikeSpell}）同一套</h2>
 * <ul>
 *   <li>首次施放 {@code addRecast(total=3, 80 tick)}，之后每段由 ISS 自动扣一次 recast，
 *       三段打完 recast 消失，下一次左键重新起手；</li>
 *   <li>{@code comboMap} 记「下一段用哪套动画 / 倍率」，玩家起手时清零；</li>
 *   <li>每段伤害链路与物理三连击一致：{@link BasicAttackPreEvent} → {@link BasicAttackHitEvent}
 *       / {@link BasicAttackMissEvent}，命中时 {@code invulnerableTime = 0 → hurt → = 20}。</li>
 * </ul>
 *
 * <h2>时间轴（来自「大剑集」r3 的三段挥砍，按用户要求 1 / 1 / 1.5 秒重排）</h2>
 * <p>{@link #DURATION} 是整段时长（castTime），{@link #IMPACT} 是命中帧。
 * 命中帧保持原版 ~40% 的位置：15/15/25 时的 6/6/11 等比放大到 20/20/30 的 8/8/13，
 * 第一人称与第三人称的手臂姿势都由这两个数组推导（见 {@code GreatswordViewmodel#strikeAt}）。</p>
 *
 * <p>命中在 {@link #onServerCastTick} 里按 {@link #IMPACT} 结算，而不是等到 {@code onCast}：
 * 动画的接触帧在挥砍中段，等施法结束再结算会慢半拍。{@code onCast} 只负责 recast / 段号。</p>
 */
public class GreatswordSlashSpell extends AbstractSpell {

    private static final ResourceLocation spellId =
            FastIronsSpellbooksAddition.id("greatsword_slash");

    /** 三段挥砍的整段时长（tick）：1s / 1s / 1.5s */
    public static final int[] DURATION = {20, 20, 30};
    /** 三段挥砍的命中帧（tick），保持原来 ~40% 的位置（6/15、6/15、11/25 → 8/20、8/20、13/30） */
    public static final int[] IMPACT = {8, 8, 13};

    /** 段数 */
    private static final int COMBO_SIZE = 3;
    /** 两段之间允许的间隔（tick），与物理三连击一致 */
    private static final int RECAST_WINDOW = 80;
    /** 三段伤害倍率，与物理三连击一致：0.8 / 0.8 / 1.4 */
    private static final double[] MULTIPLIER = {0.8D, 0.8D, 1.4D};

    /** 扇形半角（度） */
    private static final double HALF_ANGLE_DEGREE = 60.0D;
    /** 命中后给目标施加的无敌帧，避免同一刀被多段判定重复结算 */
    private static final int HIT_INVULNERABLE_TICKS = 20;

    /** 段号：下一段用第几套动画（0/1/2）。服务端写入，客户端读同一份静态表（与物理三连击一致） */
    private static final Map<UUID, Integer> comboMap = new ConcurrentHashMap<>();

    private final DefaultConfig defaultConfig = new DefaultConfig()
            .setMinRarity(SpellRarity.COMMON)
            .setSchoolResource(FastSchoolRegistry.PHYSICAL_ID)
            .setMaxLevel(5)
            .setCooldownSeconds(0)
            .setAllowCrafting(false)
            .build();

    public GreatswordSlashSpell() {
        this.baseManaCost = 0;
        this.manaCostPerLevel = 0;
        this.castTime = DURATION[0];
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

    /**
     * 不播 ISS 的施法动画：第一人称和第三人称都由「大剑集」那套代码姿势驱动，
     * 客户端按 {@code 施法进度 + 段号} 自己算 pose，见 {@code GreatswordViewmodel}。
     */
    @Override
    public AnimationHolder getCastStartAnimation() {
        return AnimationHolder.none();
    }

    @Override
    public AnimationHolder getCastFinishAnimation() {
        return AnimationHolder.none();
    }

    @Override
    public boolean allowLooting() {
        return false;
    }

    @Override
    public boolean canBeInterrupted(Player player) {
        return false;
    }

    @Override
    public int getRecastCount(int spellLevel, @Nullable LivingEntity entity) {
        return COMBO_SIZE;
    }

    @Override
    public int getEffectiveCastTime(int spellLevel, @Nullable LivingEntity entity) {
        return DURATION[stageOf(entity)];
    }

    @Override
    public List<MutableComponent> getUniqueInfo(int spellLevel, LivingEntity caster) {
        return List.of(Component.translatable("ui.irons_spellbooks.damage",
                Utils.stringTruncation(getDamage(spellLevel, caster), 2)));
    }

    public float getDamage(int spellLevel, LivingEntity entity) {
        if (entity == null) return 0;
        return FastAttributeUtil.getPhysicalAttack(entity) * FastAttributeUtil.getBasicPhysicalDamage(entity);
    }

    /**
     * 这一刀用第几段（0/1/2）。没有 recast（新一套起手）时永远是第 0 段，
     * 和物理三连击在 {@code getCastStartAnimation} 里的判断一致。
     */
    private static int stageOf(@Nullable LivingEntity entity) {
        if (entity == null) return 0;
        if (entity instanceof Player player) {
            MagicData magicData = MagicData.getPlayerMagicData(player);
            if (magicData == null || !magicData.getPlayerRecasts().hasRecastForSpell(spellId.toString())) {
                return 0;
            }
        }
        return Mth.clamp(comboMap.getOrDefault(entity.getUUID(), 0), 0, COMBO_SIZE - 1);
    }

    private DamageSource getDamageSource(LivingEntity entity) {
        if (entity instanceof Player player) {
            return player.damageSources().playerAttack(player);
        }
        return entity.damageSources().mobAttack(entity);
    }

    /**
     * 命中帧结算。{@code castDurationRemaining} 在 {@code MagicManager} 里已经先扣过，
     * 所以 {@code duration - remaining} 就是当前施法已过的 tick。
     */
    @Override
    public void onServerCastTick(Level level, int spellLevel, LivingEntity caster, @Nullable MagicData magicData) {
        super.onServerCastTick(level, spellLevel, caster, magicData);
        if (caster == null || magicData == null || level.isClientSide) return;
        int stage = stageOf(caster);
        int elapsed = magicData.getCastDuration() - magicData.getCastDurationRemaining();
        if (elapsed == IMPACT[stage]) {
            strike(level, spellLevel, caster, stage);
        }
    }

    @Override
    public void onCast(
            Level world,
            int spellLevel,
            LivingEntity caster,
            CastSource castSource,
            MagicData magicData
    ) {
        if (caster == null || world.isClientSide) {
            super.onCast(world, spellLevel, caster, castSource, magicData);
            return;
        }

        PlayerRecasts recasts = magicData.getPlayerRecasts();
        if (!recasts.hasRecastForSpell(getSpellId()) && !magicData.getPlayerCooldowns().isOnCooldown(this)) {
            recasts.addRecast(new RecastInstance(
                    getSpellId(), spellLevel, COMBO_SIZE, RECAST_WINDOW, castSource, null), magicData);
            comboMap.put(caster.getUUID(), 0);
        }

        int combo = comboMap.getOrDefault(caster.getUUID(), 0) + 1;
        if (combo > COMBO_SIZE) combo = 1;
        comboMap.put(caster.getUUID(), combo);

        super.onCast(world, spellLevel, caster, castSource, magicData);
    }

    /**
     * 单段伤害结算：与物理三连击完全相同的事件链，段号 1/2/3、倍率 0.8/0.8/1.4。
     */
    private void strike(Level world, int spellLevel, LivingEntity caster, int stage) {
        int combo = stage + 1;
        BasicAttackPreEvent preEvent = new BasicAttackPreEvent(
                caster,
                combo,
                getDamage(spellLevel, caster),
                MULTIPLIER[stage],
                "physical"
        );
        if (MinecraftForge.EVENT_BUS.post(preEvent)) return;

        double finalDamage = preEvent.getDamage() * preEvent.getDamageMultiplier();
        DamageSource source = getDamageSource(caster);
        double range = FastAttributeUtil.getAttackRange(caster);

        List<LivingEntity> hitTargets = collectTargets(world, caster, range);
        if (hitTargets.isEmpty()) {
            MinecraftForge.EVENT_BUS.post(new BasicAttackMissEvent(caster, combo, null, "physical"));
            return;
        }

        BasicAttackHitEvent hitEvent = new BasicAttackHitEvent(
                caster,
                hitTargets,
                (float) finalDamage,
                combo,
                null,
                "physical",
                source
        );
        MinecraftForge.EVENT_BUS.post(hitEvent);

        for (LivingEntity target : hitTargets) {
            target.invulnerableTime = 0;
            target.hurt(hitEvent.getDamageSource(), hitEvent.getDamage());
            target.invulnerableTime = HIT_INVULNERABLE_TICKS;
        }
    }

    // ---------------------------------------------------------------- 客户端动画辅助

    /**
     * 客户端当前该播第几段的动画（0/1/2）。
     *
     * <p>和物理三连击一样读静态 {@code comboMap}：整合包是单机，客户端与服务端同 JVM，
     * 只要 {@code recast} 还在，就能拿到服务端写进去的段号。</p>
     */
    public static int clientStage() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null) return 0;
        try {
            PlayerRecasts recasts = ClientMagicData.getRecasts();
            if (recasts == null || !recasts.hasRecastForSpell(spellId.toString())) return 0;
            return Mth.clamp(comboMap.getOrDefault(minecraft.player.getUUID(), 0), 0, COMBO_SIZE - 1);
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /**
     * 客户端这段施法已经过了多少 tick（0..时长），用于驱动姿势时间轴。
     */
    public static float clientCastElapsed(float partialTick) {
        int duration = ClientMagicData.getCastDuration();
        if (duration <= 0) return 0.0F;
        float elapsed = duration - ClientMagicData.getCastDurationRemaining() + partialTick;
        return Mth.clamp(elapsed, 0.0F, duration);
    }

    /**
     * 水平扇形判定，逻辑与 {@link TripleStrikeSpell} 一致：
     * AABB 只做粗筛，真正的边界是「水平距离 ≤ range」且「水平夹角 ≤ 60°」。
     */
    private List<LivingEntity> collectTargets(Level world, LivingEntity caster, double range) {
        Vec3 look = caster.getLookAngle();
        Vec3 origin = caster.position().add(0, caster.getEyeHeight(), 0);

        double lookHorizontal = Math.sqrt(look.x * look.x + look.z * look.z);
        double lookX = lookHorizontal > 1.0E-6D ? look.x / lookHorizontal : look.x;
        double lookZ = lookHorizontal > 1.0E-6D ? look.z / lookHorizontal : look.z;

        double cosHalfAngle = Math.cos(Math.toRadians(HALF_ANGLE_DEGREE));
        List<LivingEntity> result = new ArrayList<>();

        for (LivingEntity target : world.getEntitiesOfClass(
                LivingEntity.class,
                caster.getBoundingBox().inflate(range + 1.0D),
                e -> e != caster && e.isAlive() && caster.canAttack(e)
        )) {
            Vec3 targetPos = target.position().add(0, target.getEyeHeight() / 2, 0);
            double dx = targetPos.x - origin.x;
            double dz = targetPos.z - origin.z;
            double horizontalDistance = Math.sqrt(dx * dx + dz * dz);

            if (horizontalDistance > range) continue;

            if (horizontalDistance < 0.5) {
                result.add(target);
                continue;
            }

            double dot = lookX * (dx / horizontalDistance) + lookZ * (dz / horizontalDistance);
            if (dot >= cosHalfAngle) {
                result.add(target);
            }
        }
        return result;
    }
}
