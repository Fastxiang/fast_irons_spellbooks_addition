package com.main.fast_irons_spellbooks_addition.client;

import com.main.fast_irons_spellbooks_addition.FastIronsSpellbooksAddition;
import com.main.fast_irons_spellbooks_addition.network.FastNetwork;
import com.main.fast_irons_spellbooks_addition.network.GreatswordGuardPacket;
import com.main.fast_irons_spellbooks_addition.registry.FastItemRegistry;
import io.redspace.ironsspellbooks.player.ClientMagicData;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 【大剑武装】渲染侧的共用判断。
 *
 * <p>状态读的是同步到客户端的 {@code PlayerRecasts}：法术施放时服务端写入
 * {@code RecastInstance}，客户端拿到同一份数据，{@code hasRecastForSpell} 内部还会判
 * {@code remainingTicks > 0}，所以状态一到期这里立刻返回 false。</p>
 *
 * <p>{@link #displayStack()} 返回的那个 ItemStack 只用于渲染，
 * 不参与任何游戏逻辑，也不该出现在玩家背包里。</p>
 *
 * <h2>格挡状态</h2>
 * <p>大剑是武装状态虚拟出来的，手里并没有真的拿着可 {@code use} 的物品，所以不能像「大剑集」
 * 那样靠 {@code isUsingItem} 表达格挡。这里自己维护一份：</p>
 * <ul>
 *   <li>本地玩家：按住右键（且武装中、没开界面、没在施法）即格挡，客户端立刻生效，
 *       状态变化时发 {@link GreatswordGuardPacket} 通知服务端；</li>
 *   <li>其他玩家：由服务端把格挡状态广播过来，存在 {@link #remoteGuarding} 里，
 *       供第三人称的 {@code _guard} 模型判定。</li>
 * </ul>
 */
public final class GreatswordArmamentClient {

    private static final String SPELL_ID = FastIronsSpellbooksAddition.MODID + ":greatsword_armament";
    private static final String SLASH_ID = FastIronsSpellbooksAddition.MODID + ":greatsword_slash";

    private static ItemStack displayStack;

    private static volatile boolean localGuarding;
    private static final Set<UUID> remoteGuarding = ConcurrentHashMap.newKeySet();

    private GreatswordArmamentClient() {
    }

    public static boolean isArmed(Player player) {
        if (player == null) return false;
        try {
            var recasts = ClientMagicData.getRecasts();
            return recasts != null && recasts.hasRecastForSpell(SPELL_ID);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static ItemStack displayStack() {
        if (displayStack == null) {
            displayStack = new ItemStack(FastItemRegistry.GREATSWORD.get());
        }
        return displayStack;
    }

    /**
     * 当前吟唱的是不是大剑横扫本身。
     *
     * <p>横扫已经不用 ISS 的施法动画（{@code AnimationHolder.none()}），第一人称不会切成模型手，
     * 所以这 10 tick 里要把画面交回给移植的那套 Viewmodel，否则点击到落点之间会"空手"。</p>
     */
    public static boolean isCastingGreatswordSlash() {
        try {
            return SLASH_ID.equals(ClientMagicData.getCastingSpellId());
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 这个实体此刻是不是在格挡。武装状态到期时无论如何都返回 false。
     */
    public static boolean isGuarding(@Nullable LivingEntity entity) {
        if (!(entity instanceof Player player) || !isArmed(player)) return false;
        if (Minecraft.getInstance().player == player) {
            return localGuarding;
        }
        return remoteGuarding.contains(player.getUUID());
    }

    /**
     * 每客户端 tick 调用：把「按右键」翻译成格挡状态，只在状态变化时发包。
     */
    public static void updateGuard(Minecraft minecraft) {
        LocalPlayer player = minecraft.player;
        boolean wanted = player != null
                && minecraft.screen == null
                && isArmed(player)
                && minecraft.options.keyUse.isDown()
                // 横扫自己不带施法动画，举盾时左键不该把格挡姿态打断
                && (!ClientMagicData.isCasting() || isCastingGreatswordSlash());
        if (wanted == localGuarding) return;
        localGuarding = wanted;
        if (player != null) {
            FastNetwork.sendToServer(new GreatswordGuardPacket(wanted));
        }
    }

    public static void setRemoteGuarding(UUID playerId, boolean guarding) {
        if (guarding) {
            remoteGuarding.add(playerId);
        } else {
            remoteGuarding.remove(playerId);
        }
    }

    public static void resetGuard() {
        localGuarding = false;
        remoteGuarding.clear();
    }
}
