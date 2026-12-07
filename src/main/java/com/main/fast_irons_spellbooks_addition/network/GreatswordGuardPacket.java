package com.main.fast_irons_spellbooks_addition.network;

import com.main.fast_irons_spellbooks_addition.event.GreatswordGuard;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/**
 * 客户端 → 服务端：本地玩家开始 / 结束格挡。
 *
 * <p>大剑是武装状态虚拟出来的物品，手里并没有真的拿着能 {@code use} 的东西，
 * 所以「按住右键」这个动作得自己上报；服务端只把它当请求，真正的格挡状态
 * 由 {@link GreatswordGuard#set} 校验（武装状态还在不在）后决定。</p>
 */
public class GreatswordGuardPacket {

    private final boolean guarding;

    public GreatswordGuardPacket(boolean guarding) {
        this.guarding = guarding;
    }

    public GreatswordGuardPacket(FriendlyByteBuf buf) {
        this.guarding = buf.readBoolean();
    }

    public void toBytes(FriendlyByteBuf buf) {
        buf.writeBoolean(guarding);
    }

    public boolean handle(Supplier<NetworkEvent.Context> supplier) {
        NetworkEvent.Context ctx = supplier.get();
        ctx.enqueueWork(() -> {
            ServerPlayer player = ctx.getSender();
            if (player != null) {
                GreatswordGuard.set(player, guarding);
            }
        });
        return true;
    }
}
