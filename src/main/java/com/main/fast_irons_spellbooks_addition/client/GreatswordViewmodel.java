package com.main.fast_irons_spellbooks_addition.client;

import com.main.fast_irons_spellbooks_addition.FastIronsSpellbooksAddition;
import com.main.fast_irons_spellbooks_addition.spells.physical.GreatswordSlashSpell;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import io.redspace.ironsspellbooks.player.ClientMagicData;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.player.PlayerModelPart;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderHandEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * 大剑武装的第一人称（Viewmodel）。
 *
 * <p>整段搬运自「大剑集」：取消原版手部渲染，自己按「掌心的位置 + 剑沿模型 +Y」重画两条手臂和剑。
 * 待机 READY / 收剑 LOWERED / 拔剑 LIFTED / 格挡 GUARD 来自 r2，
 * 三段连击的 STRIKES（蓄力 / 接触 / 收势）来自 r3，时间轴按 1 / 1 / 1.5 秒重排。</p>
 *
 * <p>与原版的差异只有两处，都是「我们这个物品不是真的拿在手里」导致的：</p>
 * <ul>
 *   <li>原版判断 {@code stack.getItem() instanceof GreatswordItem}，这里改判武装状态；</li>
 *   <li>原版连击读服务端同步的 playback，这里改读 {@code ClientMagicData} 的施法进度 + 段号。</li>
 * </ul>
 */
@Mod.EventBusSubscriber(
        modid = FastIronsSpellbooksAddition.MODID,
        bus = Mod.EventBusSubscriber.Bus.FORGE,
        value = Dist.CLIENT
)
public final class GreatswordViewmodel {

    private static final HandState MAIN = new HandState();
    private static final Pose READY = new Pose(0.46F, -0.46F, -1.13F, -23, 8, -14);
    private static final Pose LOWERED = new Pose(0.67F, -1.12F, -0.96F, -62, 34, -37);
    private static final Pose LIFTED = new Pose(0.43F, -0.40F, -1.17F, -29, 7, -12);
    private static final Pose GUARD = new Pose(0.54F, -0.28F, -1.20F, -10, -12, 76);
    // Grip positions and rotations at anticipation, contact, and follow-through.
    private static final Pose[][] STRIKES = {
        {new Pose(0.77F, -0.30F, -0.92F, 18, -36, -70),
         new Pose(0.04F, -0.39F, -1.37F, -14, 4, 31),
         new Pose(-0.48F, -0.67F, -1.15F, -42, 37, 116)},
        {new Pose(-0.49F, -0.67F, -0.97F, -38, 38, 113),
         new Pose(-0.05F, -0.38F, -1.39F, -18, 0, 53),
         new Pose(0.77F, -0.37F, -1.06F, 7, -29, -77)},
        {new Pose(0.29F, 0.39F, -0.81F, 66, -13, -19),
         new Pose(0.19F, -0.13F, -1.48F, -72, 7, 5),
         new Pose(0.12F, -0.78F, -1.26F, -148, 9, 17)}
    };

    private GreatswordViewmodel() {
    }

    @SubscribeEvent
    public static void renderHand(RenderHandEvent event) {
        Minecraft minecraft = Minecraft.getInstance();
        LocalPlayer player = minecraft.player;
        if (player == null) return;

        // 只接管主手：副手保持原版
        InteractionHand hand = event.getHand();
        if (hand != InteractionHand.MAIN_HAND) return;
        if (!GreatswordArmamentClient.isArmed(player)) return;
        // 施法期间交给 PlayerAnimator 的模型手；大剑横扫自己不带施法动画，照常走下面这套
        if (ClientMagicData.isCasting() && !GreatswordArmamentClient.isCastingGreatswordSlash()) return;

        HumanoidArm arm = player.getMainArm();
        boolean left = arm == HumanoidArm.LEFT;
        float side = left ? -1.0F : 1.0F;
        float partialTick = event.getPartialTick();
        float time = player.tickCount + partialTick;
        Pose action = MAIN.sample(player, hand, time, event.getEquipProgress());
        float pitchSway = Mth.clamp(player.getViewXRot(partialTick)
                - Mth.lerp(partialTick, player.xBobO, player.xBob), -25.0F, 25.0F);
        float yawSway = Mth.clamp(Mth.wrapDegrees(player.getViewYRot(partialTick)
                - Mth.lerp(partialTick, player.yBobO, player.yBob)), -25.0F, 25.0F);
        float breathe = Mth.sin(time * 0.13F);

        event.setCanceled(true);
        PoseStack matrices = event.getPoseStack();
        matrices.pushPose();
        try {
            Quaternionf rotation = Axis.ZP.rotationDegrees(side * action.roll + breathe * 0.6F)
                    .mul(Axis.YP.rotationDegrees(side * action.yaw))
                    .mul(Axis.XP.rotationDegrees(action.pitch));
            Vector3f palm = new Vector3f(side * action.x - yawSway * 0.0018F,
                    action.y + breathe * 0.009F + pitchSway * 0.0016F, action.z);
            boolean support = player.getOffhandItem().isEmpty();
            if (!player.isInvisible()) {
                renderArm(matrices, event, player, arm, palm);
                if (support) {
                    Vector3f supportPalm = new Vector3f(0.0F, -6.0F * GreatswordRender.VIEW_SCALE / 16.0F, 0.0F)
                            .rotate(rotation).add(palm);
                    renderArm(matrices, event, player, arm.getOpposite(), supportPalm);
                }
            }
            matrices.translate(palm.x(), palm.y(), palm.z());
            matrices.mulPose(rotation);
            ItemStack stack = GreatswordArmamentClient.displayStack();
            ItemDisplayContext display = left ? ItemDisplayContext.FIRST_PERSON_LEFT_HAND
                    : ItemDisplayContext.FIRST_PERSON_RIGHT_HAND;
            minecraft.getEntityRenderDispatcher().getItemInHandRenderer().renderItem(player, stack, display, left, matrices,
                    event.getMultiBufferSource(), event.getPackedLight());
        } finally {
            matrices.popPose();
        }
    }

    private static void renderArm(PoseStack matrices, RenderHandEvent event, LocalPlayer player,
            HumanoidArm arm, Vector3f palm) {
        PlayerModel<LocalPlayer> model = "slim".equals(player.getModelName())
                ? GreatswordRender.slimArms : GreatswordRender.wideArms;
        if (model == null) return;
        boolean right = arm == HumanoidArm.RIGHT;
        ModelPart skin = right ? model.rightArm : model.leftArm;
        ModelPart sleeve = right ? model.rightSleeve : model.leftSleeve;
        float side = right ? 1.0F : -1.0F;
        Vector3f towardsPalm = new Vector3f(palm).sub(side * 0.94F, -0.96F, -0.34F).normalize();
        Quaternionf reach = new Quaternionf().rotationTo(0.0F, 1.0F, 0.0F,
                towardsPalm.x(), towardsPalm.y(), towardsPalm.z());
        MultiBufferSource buffers = event.getMultiBufferSource();
        var texture = player.getSkinTextureLocation();
        matrices.pushPose();
        try {
            matrices.translate(palm.x(), palm.y(), palm.z());
            matrices.mulPose(reach);
            // The model's palm is near the end of the arm, eight pixels below its shoulder pivot.
            matrices.translate(-skin.x / 16.0F, -(skin.y + 8.0F) / 16.0F, -skin.z / 16.0F);
            skin.render(matrices, buffers.getBuffer(RenderType.entitySolid(texture)),
                    event.getPackedLight(), OverlayTexture.NO_OVERLAY);
            if (player.isModelPartShown(right ? PlayerModelPart.RIGHT_SLEEVE : PlayerModelPart.LEFT_SLEEVE)) {
                sleeve.render(matrices, buffers.getBuffer(RenderType.entityTranslucent(texture)),
                        event.getPackedLight(), OverlayTexture.NO_OVERLAY);
            }
        } finally {
            matrices.popPose();
        }
    }

    /**
     * 单段挥砍的姿势：蓄力 → 接触 → 收势。
     *
     * <p>时间轴来自「大剑集」r3：命中帧由 {@code IMPACT} 给，收势点 = 命中 + 3（第三段 +5），
     * 剩下到整段结束的部分回落到 READY。段长与命中帧都取自
     * {@link GreatswordSlashSpell#DURATION} / {@link GreatswordSlashSpell#IMPACT}。</p>
     */
    private static Pose strikeAt(int move, float elapsed) {
        Pose[] keys = STRIKES[move];
        int impact = GreatswordSlashSpell.IMPACT[move];
        int windup = impact - 3;
        int followThrough = impact + (move == 2 ? 5 : 3);
        if (elapsed <= windup) return READY.blend(keys[0], ease(elapsed, windup));
        if (elapsed <= impact) {
            float t = Mth.clamp((elapsed - windup) / (float) (impact - windup), 0.0F, 1.0F);
            return keys[0].blend(keys[1], t * t);
        }
        if (elapsed <= followThrough) {
            float t = (elapsed - impact) / (float) (followThrough - impact);
            return keys[1].blend(keys[2], 1.0F - (1.0F - t) * (1.0F - t));
        }
        return keys[2].blend(READY, ease(elapsed - followThrough,
                GreatswordSlashSpell.DURATION[move] - followThrough));
    }

    /**
     * 第三人称手臂姿态（ArmPose 的 transformer，在 {@code setupAnim} 末尾执行）。
     *
     * <p>搬运自「大剑集」r3：挥砍中按第一人称同一份姿势表把掌心方向映射到两条手臂；
     * 空闲 / 格挡时用固定角度。只有主手挂了 ARMED 姿态，这里会顺手把副手也摆上（副手为空时）。</p>
     */
    static void poseArms(HumanoidModel<?> model, LivingEntity entity, HumanoidArm arm) {
        if (arm != entity.getMainArm()) return;
        if (!(entity instanceof Player player) || !GreatswordArmamentClient.isArmed(player)) return;
        float side = arm == HumanoidArm.RIGHT ? 1.0F : -1.0F;
        ModelPart main = arm == HumanoidArm.RIGHT ? model.rightArm : model.leftArm;
        ModelPart off = arm == HumanoidArm.RIGHT ? model.leftArm : model.rightArm;
        boolean support = entity.getOffhandItem().isEmpty();
        // 施法进度只有本地玩家有，其他玩家退回到持剑 idle 姿势
        boolean local = player == Minecraft.getInstance().player;
        if (local && GreatswordArmamentClient.isCastingGreatswordSlash()) {
            float age = GreatswordSlashSpell.clientCastElapsed(Minecraft.getInstance().getFrameTime());
            Pose pose = strikeAt(GreatswordSlashSpell.clientStage(), age);
            float reach = (pose.x - READY.x) * 1.35F;
            main.xRot = Mth.clamp(-1.02F - (pose.y + 0.46F) * 2.5F + pose.pitch * 0.012F, -2.95F, 0.15F);
            main.yRot = side * (-0.38F - reach);
            main.zRot = side * Mth.clamp(-pose.roll * 0.011F, -1.5F, 1.4F);
            if (support) {
                off.xRot = main.xRot + 0.18F;
                off.yRot = main.yRot + side * 0.62F;
                off.zRot = side * -0.30F;
            }
            return;
        }
        boolean guard = GreatswordArmamentClient.isGuarding(player);
        main.xRot = guard ? -1.35F : -1.13F;
        main.yRot = side * (guard ? -0.52F : -0.37F);
        main.zRot = side * (guard ? -0.13F : 0.15F);
        if (support) {
            off.xRot = guard ? -1.26F : -0.90F;
            off.yRot = side * (guard ? 0.57F : 0.51F);
            off.zRot = side * -0.15F;
        }
    }

    private static float ease(float elapsed, float duration) {
        float t = Mth.clamp(elapsed / duration, 0.0F, 1.0F);
        return t * t * (3.0F - 2.0F * t);
    }

    private static final class HandState {
        private LocalPlayer player;
        private int slot;
        private float lastFrame = Float.NEGATIVE_INFINITY;
        private float drawStart;
        private boolean guarding;
        private float guardFrom;
        private float guardStart;

        Pose sample(LocalPlayer player, InteractionHand hand, float time, float equip) {
            boolean active = GreatswordArmamentClient.isArmed(player);
            if (!active) {
                lastFrame = Float.NEGATIVE_INFINITY;
                return READY.blend(LOWERED, ease(equip, 1.0F));
            }
            int selected = hand == InteractionHand.MAIN_HAND ? player.getInventory().selected : -1;
            if (this.player != player || slot != selected || time < lastFrame || time - lastFrame > 3.0F) {
                this.player = player;
                slot = selected;
                drawStart = time;
                guarding = false;
                guardFrom = 0.0F;
                guardStart = time;
            }
            lastFrame = time;
            boolean nowGuarding = GreatswordArmamentClient.isGuarding(player);
            if (nowGuarding != guarding) {
                guardFrom = guardAt(time);
                guardStart = time;
                guarding = nowGuarding;
            }

            float drawTime = time - drawStart;
            Pose pose;
            if (GreatswordArmamentClient.isCastingGreatswordSlash()) {
                // 三段连击：段号 + 施法进度决定姿势，命中帧与施法结算对齐
                pose = strikeAt(GreatswordSlashSpell.clientStage(),
                        GreatswordSlashSpell.clientCastElapsed(time - player.tickCount));
            } else {
                pose = drawTime < 5.5F ? LOWERED.blend(LIFTED, ease(drawTime, 5.5F))
                        : LIFTED.blend(READY, ease(drawTime - 5.5F, 3.5F));
            }
            return pose.blend(GUARD, guardAt(time) * ease(drawTime, 3.0F));
        }

        private float guardAt(float time) {
            return Mth.lerp(ease(time - guardStart, guarding ? 4.5F : 5.0F), guardFrom, guarding ? 1.0F : 0.0F);
        }
    }

    private record Pose(float x, float y, float z, float pitch, float yaw, float roll) {
        Pose blend(Pose target, float t) {
            return new Pose(Mth.lerp(t, x, target.x), Mth.lerp(t, y, target.y), Mth.lerp(t, z, target.z),
                    Mth.lerp(t, pitch, target.pitch), Mth.lerp(t, yaw, target.yaw), Mth.lerp(t, roll, target.roll));
        }
    }
}
