package org.blackhuhu.commandsystem.network.command;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.data.transport.DataObjectTransfer.Part;
import org.blackhuhu.commandsystem.network.ObjectParts;

/** 指令使用独立的双向 PLAY 载荷。 */
public record CommandPayload(Part part) implements CustomPacketPayload {
    public static final Type<CommandPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(Commandsystem.MODID, "command"));
    public static final StreamCodec<FriendlyByteBuf, CommandPayload> CODEC =
            ObjectParts.CODEC.map(CommandPayload::new, CommandPayload::part);

    @Override public Type<CommandPayload> type() { return TYPE; }
}
