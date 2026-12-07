package com.main.fast_irons_spellbooks_addition.client;

import com.main.fast_irons_spellbooks_addition.FastIronsSpellbooksAddition;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.entity.player.PlayerRenderer;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderLivingEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * 第三人称：武装状态下用「持大剑」的手臂姿态。
 *
 * <p>「大剑集」把姿态挂在物品的 {@code IClientItemExtensions#getArmPose} 上，而原版取姿态时
 * 读的是手里真实拿着的物品 —— 我们的大剑是武装状态虚构的，所以取不到。</p>
 *
 * <p>{@code PlayerRenderer#render} 先跑 {@code setModelProperties}（这时原版已经把手臂姿态
 * 设成物品对应的值），再进 {@code LivingEntityRenderer#render} 发这个事件；
 * 在这里换掉姿态字段，随后 {@code setupAnim} 会执行姿态自带的 transformer
 * （{@link GreatswordViewmodel#poseArms}），按当前段号/施法进度把两条手臂摆出来。</p>
 */
@Mod.EventBusSubscriber(
        modid = FastIronsSpellbooksAddition.MODID,
        bus = Mod.EventBusSubscriber.Bus.FORGE,
        value = Dist.CLIENT
)
public final class GreatswordArmPose {

    /** 在 setupAnim 末尾执行的手臂 transformer，能覆盖掉原版抬手/挥手的结果 */
    private static final HumanoidModel.ArmPose ARMED = HumanoidModel.ArmPose.create(
            "FAST_GREATSWORD_ARMED", false, GreatswordViewmodel::poseArms);

    private GreatswordArmPose() {
    }

    @SubscribeEvent
    public static void onRenderPlayer(RenderLivingEvent.Pre<?, ?> event) {
        if (!(event.getEntity() instanceof AbstractClientPlayer player)) return;
        if (!(event.getRenderer() instanceof PlayerRenderer renderer)) return;
        if (!GreatswordArmamentClient.isArmed(player)) return;
        PlayerModel<AbstractClientPlayer> model = renderer.getModel();
        // 只动手臂：原版也是按"拿剑的那只手"给姿态，副手保持原样
        if (player.getMainArm() == HumanoidArm.RIGHT) {
            model.rightArmPose = ARMED;
        } else {
            model.leftArmPose = ARMED;
        }
    }
}
