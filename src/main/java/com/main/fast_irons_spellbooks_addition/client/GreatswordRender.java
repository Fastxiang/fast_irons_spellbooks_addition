package com.main.fast_irons_spellbooks_addition.client;

import com.main.fast_irons_spellbooks_addition.FastIronsSpellbooksAddition;
import com.main.fast_irons_spellbooks_addition.registry.FastItemRegistry;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.item.ItemProperties;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.EntityRenderersEvent;
import net.minecraftforge.client.event.ModelEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;

/**
 * 大剑渲染侧的注册（模型加载器 / 第一人称手臂 / 物品属性）。
 *
 * <p>全部搬运自「大剑集」的 {@code GreatswordClient}，只把物品换成本 mod 的
 * {@link FastItemRegistry#GREATSWORD}。唯一的新增是 {@code guard} 物品属性：
 * 原版那边「是否举盾」读的是物品自身的 {@code isUsingItem}，
 * 我们的大剑是武装状态虚构出来的，所以改读客户端同步过来的格挡状态。</p>
 */
@Mod.EventBusSubscriber(
        modid = FastIronsSpellbooksAddition.MODID,
        bus = Mod.EventBusSubscriber.Bus.MOD,
        value = Dist.CLIENT
)
public final class GreatswordRender {

    static final float VIEW_SCALE = 0.61F;

    static PlayerModel<LocalPlayer> wideArms;
    static PlayerModel<LocalPlayer> slimArms;

    private GreatswordRender() {
    }

    @SubscribeEvent
    public static void registerGeometryLoaders(ModelEvent.RegisterGeometryLoaders event) {
        event.register("greatsword", new GreatswordGeometry.Loader());
    }

    @SubscribeEvent
    public static void bakeArms(EntityRenderersEvent.AddLayers event) {
        wideArms = new PlayerModel<>(event.getEntityModels().bakeLayer(ModelLayers.PLAYER), false);
        slimArms = new PlayerModel<>(event.getEntityModels().bakeLayer(ModelLayers.PLAYER_SLIM), true);
    }

    @SubscribeEvent
    public static void registerProperties(FMLClientSetupEvent event) {
        event.enqueueWork(() -> ItemProperties.register(
                FastItemRegistry.GREATSWORD.get(),
                FastIronsSpellbooksAddition.id("guard"),
                (stack, level, entity, seed) -> GreatswordArmamentClient.isGuarding(entity) ? 1.0F : 0.0F));
    }
}
