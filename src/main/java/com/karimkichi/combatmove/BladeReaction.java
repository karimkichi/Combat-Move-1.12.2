package com.karimkichi.bladereaction;

import io.netty.buffer.ByteBuf;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLInitializationEvent;
import net.minecraftforge.fml.common.network.NetworkRegistry;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.IMessageHandler;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;
import net.minecraftforge.fml.common.network.simpleimpl.SimpleNetworkWrapper;
import net.minecraftforge.fml.relauncher.Side;

@Mod(modid = "bladereaction", name = "Blade and Reaction", version = "1.0.0",
        acceptedMinecraftVersions = "[1.12.2]")
public class BladeReaction {
    public static final int SWING = 0, DODGE = 1, PARRY = 2, SPIN = 3, COMBO1 = 4, COMBO2 = 5,
            COMBO3 = 6, FINISH = 7, REFLECT = 8;
    public static final SimpleNetworkWrapper NET = NetworkRegistry.INSTANCE.newSimpleChannel("bladereaction");

    @Mod.EventHandler
    public void init(FMLInitializationEvent event) {
        NET.registerMessage(ActionHandler.class, Action.class, 0, Side.SERVER);
        NET.registerMessage(SyncHandler.class, Sync.class, 1, Side.CLIENT);
        MinecraftForge.EVENT_BUS.register(new Combat());
        if (event.getSide().isClient()) Client.init();
    }

    /** Клиент -> сервер: что сделал игрок. */
    public static class Action implements IMessage {
        int type, arg;
        public Action() {}
        Action(int type, int arg) { this.type = type; this.arg = arg; }
        @Override public void fromBytes(ByteBuf b) { type = b.readInt(); arg = b.readInt(); }
        @Override public void toBytes(ByteBuf b) { b.writeInt(type); b.writeInt(arg); }
    }

    /** Сервер -> клиент: анимация (type >= 0) или выносливость (type = -1). */
    public static class Sync implements IMessage {
        int type, value;
        public Sync() {}
        Sync(int type, int value) { this.type = type; this.value = value; }
        @Override public void fromBytes(ByteBuf b) { type = b.readInt(); value = b.readInt(); }
        @Override public void toBytes(ByteBuf b) { b.writeInt(type); b.writeInt(value); }
    }

    public static class ActionHandler implements IMessageHandler<Action, IMessage> {
        @Override public IMessage onMessage(Action m, MessageContext ctx) {
            EntityPlayerMP p = ctx.getServerHandler().player;
            p.getServerWorld().addScheduledTask(() -> Combat.action(p, m.type, m.arg));
            return null;
        }
    }

    public static class SyncHandler implements IMessageHandler<Sync, IMessage> {
        @Override public IMessage onMessage(Sync m, MessageContext ctx) {
            Client.receive(m.type, m.value);
            return null;
        }
    }
}
