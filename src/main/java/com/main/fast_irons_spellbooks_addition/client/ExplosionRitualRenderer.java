package com.main.fast_irons_spellbooks_addition.client;

import com.main.fast_irons_spellbooks_addition.FastIronsSpellbooksAddition;
import com.main.fast_irons_spellbooks_addition.entity.spells.magic.ExplosionRitual;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.NotNull;

/**
 * 爆裂魔法的吟唱法阵渲染：读 {@code effect/explosion_ritual.json}（由 bbmodel 转出），
 * 按实体自身年龄推进动画 —— 蓄力段与吟唱同步，引爆后接着放落束 / 火球 / 冲击波 / 余烬。
 */
public class ExplosionRitualRenderer extends EntityRenderer<ExplosionRitual> {

    private static final ResourceLocation MODEL =
            FastIronsSpellbooksAddition.id("effect/explosion_ritual.json");
    private static final ResourceLocation TEXTURE =
            FastIronsSpellbooksAddition.id("textures/entity/crimson_explosion.png");

    private static BbModel model;
    private static boolean modelLoaded;

    public ExplosionRitualRenderer(EntityRendererProvider.Context context) {
        super(context);
        this.shadowRadius = 0.0F;
        this.shadowStrength = 0.0F;
    }

    @Override
    public void render(ExplosionRitual entity, float entityYaw, float partialTick, PoseStack poseStack,
                       MultiBufferSource bufferSource, int packedLight) {
        BbModel bbModel = model();
        if (bbModel != null) {
            // 模型单位是 1/16 格，再乘实体给的半径缩放
            bbModel.render(poseStack, bufferSource, entity.getAnimationTime(partialTick),
                    entity.getRenderScale() / 16.0F);
        }
        super.render(entity, entityYaw, partialTick, poseStack, bufferSource, packedLight);
    }

    private static BbModel model() {
        if (!modelLoaded) {
            modelLoaded = true;
            model = BbModel.load(MODEL, TEXTURE);
        }
        return model;
    }

    /**
     * 法阵直径远超实体碰撞箱，默认的视锥剔除会把整块特效在边缘处突然切掉；这里直接放行。
     */
    @Override
    public boolean shouldRender(ExplosionRitual entity, @NotNull Frustum frustum, double camX, double camY, double camZ) {
        return true;
    }

    @Override
    public @NotNull ResourceLocation getTextureLocation(@NotNull ExplosionRitual entity) {
        return TEXTURE;
    }
}
