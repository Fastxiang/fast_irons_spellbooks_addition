package com.main.fast_irons_spellbooks_addition.network;

import com.main.fast_irons_spellbooks_addition.client.GreatswordArmamentClient;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.UUID;
import java.util.function.Supplier;

/**
 * 服务端 → 客户端：同步某个玩家的格挡状态。
 *
 * <p>只用于第三人称渲染（{@code _guard} 模型与手臂姿态），
 * 机械判伤在服务端做，客户端拿不到也不影响格挡生效。</p>
 */
public class SyncGreatswordGuardPacket {

    private final UUID playerId;
    private final boolean guarding;

    public SyncGreatswordGuardPacket(UUID playerId, boolean guarding) {
        this.playerId = playerId;
        this.guarding = guarding;
    }

    public SyncGreatswordGuardPacket(FriendlyByteBuf buf) {
        this.playerId = buf.readUUID();
        this.guarding = buf.readBoolean();
    }

    public void toBytes(FriendlyByteBuf buf) {
        buf.writeUUID(playerId);
        buf.writeBoolean(guarding);
    }

    public boolean handle(Supplier<NetworkEvent.Context> supplier) {
        NetworkEvent.Context ctx = supplier.get();
        ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> () -> GreatswordArmamentClient.setRemoteGuarding(playerId, guarding)));
        return true;
    }
}
