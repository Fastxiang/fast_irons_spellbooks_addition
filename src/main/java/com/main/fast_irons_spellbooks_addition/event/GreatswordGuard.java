package com.main.fast_irons_spellbooks_addition.event;

import com.main.fast_irons_spellbooks_addition.FastIronsSpellbooksAddition;
import com.main.fast_irons_spellbooks_addition.network.FastNetwork;
import com.main.fast_irons_spellbooks_addition.network.SyncGreatswordGuardPacket;
import com.main.fast_irons_spellbooks_addition.spells.physical.GreatswordArmamentSpell;
import io.redspace.ironsspellbooks.api.magic.MagicData;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.AbstractArrow;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.entity.living.LivingAttackEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 【大剑武装】武装期间的格挡（服务端判定）。
 *
 * <h2>为什么不用原版盾牌那套</h2>
 * <p>原版 {@code LivingEntity#isBlocking} 要求 {@code isUsingItem} 且手里那个物品带
 * {@code ToolActions.SHIELD_BLOCK}。大剑武装只是把渲染换成大剑，玩家手里其实是别的东西，
 * 所以这里自己记一份"谁在格挡"，并按原版盾牌的规则判伤：</p>
 * <ul>
 *   <li>{@code BYPASSES_SHIELD} 的伤害（穿盾）不挡；</li>
 *   <li>穿透箭（{@code pierceLevel > 0}）不挡；</li>
 *   <li>只挡正面：伤害来源位置到玩家的方向与视线方向点积 &lt; 0 视为背后，不挡；</li>
 *   <li>挡下时广播实体事件 29（原版盾牌格挡音效），近战攻击者还会被击退。</li>
 * </ul>
 *
 * <p>状态本身由客户端右键上报（{@link com.main.fast_irons_spellbooks_addition.network.GreatswordGuardPacket}），
 * 服务端在这里校验武装状态是否还在，再把结果广播给追踪这个玩家的客户端用于第三人称渲染。</p>
 */
@Mod.EventBusSubscriber(
        modid = FastIronsSpellbooksAddition.MODID,
        bus = Mod.EventBusSubscriber.Bus.FORGE
)
public final class GreatswordGuard {

    private static final Set<UUID> guarding = ConcurrentHashMap.newKeySet();

    private GreatswordGuard() {
    }

    public static boolean isGuarding(Player player) {
        return guarding.contains(player.getUUID());
    }

    /**
     * 客户端请求的格挡状态落到服务端。武装状态不在时一律视为 false。
     */
    public static void set(ServerPlayer player, boolean value) {
        boolean wanted = value && hasArmament(player);
        if (wanted) {
            guarding.add(player.getUUID());
        } else {
            guarding.remove(player.getUUID());
        }
        FastNetwork.sendToPlayersTrackingEntityAndSelf(player,
                new SyncGreatswordGuardPacket(player.getUUID(), wanted));
    }

    private static boolean hasArmament(Player player) {
        MagicData magicData = MagicData.getPlayerMagicData(player);
        return magicData != null && magicData.getPlayerRecasts()
                .hasRecastForSpell(GreatswordArmamentSpell.getSpellResourceId().toString());
    }

    @SubscribeEvent
    public static void onLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        guarding.remove(event.getEntity().getUUID());
    }

    @SubscribeEvent
    public static void onDeath(LivingDeathEvent event) {
        if (event.getEntity() instanceof ServerPlayer player && guarding.remove(player.getUUID())) {
            FastNetwork.sendToPlayersTrackingEntityAndSelf(player,
                    new SyncGreatswordGuardPacket(player.getUUID(), false));
        }
    }

    /**
     * 新进入视野的玩家要补一份当前状态，否则他那边看到的还是普通持剑姿势。
     */
    @SubscribeEvent
    public static void onStartTracking(PlayerEvent.StartTracking event) {
        if (!(event.getEntity() instanceof ServerPlayer viewer)) return;
        if (!(event.getTarget() instanceof ServerPlayer target)) return;
        if (guarding.contains(target.getUUID())) {
            FastNetwork.sendToPlayer(viewer, new SyncGreatswordGuardPacket(target.getUUID(), true));
        }
    }

    @SubscribeEvent
    public static void onLivingAttack(LivingAttackEvent event) {
        if (event.getEntity().level().isClientSide) return;
        if (!(event.getEntity() instanceof Player player)) return;
        if (!isGuarding(player)) return;

        DamageSource source = event.getSource();
        if (source.is(DamageTypeTags.BYPASSES_SHIELD)) return;
        if (source.getDirectEntity() instanceof AbstractArrow arrow && arrow.getPierceLevel() > 0) return;

        Vec3 origin = source.getSourcePosition();
        if (origin == null) return;
        Vec3 direction = origin.vectorTo(player.position()).normalize();
        direction = new Vec3(direction.x, 0.0D, direction.z);
        if (direction.dot(player.getViewVector(1.0F)) < 0.0D) return;

        event.setCanceled(true);
        // 原版盾牌的格挡音效就走这个实体事件
        player.level().broadcastEntityEvent(player, (byte) 29);
        if (!source.is(DamageTypeTags.IS_PROJECTILE)
                && source.getEntity() instanceof LivingEntity attacker && attacker != player) {
            attacker.knockback(0.5D, player.getX() - attacker.getX(), player.getZ() - attacker.getZ());
        }
    }
}
