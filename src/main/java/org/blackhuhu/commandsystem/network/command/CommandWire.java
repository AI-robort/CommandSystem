package org.blackhuhu.commandsystem.network.command;

import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.backend.CommandFrame;
import org.blackhuhu.commandsystem.api.data.JavaValue;
import org.blackhuhu.commandsystem.api.data.transport.DataObjectTransfer.Part;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.module.Module;
import org.blackhuhu.commandsystem.event.backend.ClientBackendEvents;
import org.blackhuhu.commandsystem.event.backend.ServerBackendEvents;
import org.blackhuhu.commandsystem.network.ObjectParts;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.util.data_object.ValueNode;

import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 指令使用自己的载荷和重组会话，复用项目的整包编解码与分段格式。 */
@EventBusSubscriber(modid = Commandsystem.MODID)
public record CommandWire(Part part) implements CustomPacketPayload {
    private static final Type<CommandWire> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(Commandsystem.MODID, "command"));

    @Override public Type<CommandWire> type() { return TYPE; }

    @SubscribeEvent
    private static void register(RegisterPayloadHandlersEvent event) {
        event.registrar("1").playBidirectional(TYPE, ObjectParts.CODEC.map(CommandWire::new, CommandWire::part),
                (message, context) -> {
                    if (context.flow() == PacketFlow.CLIENTBOUND)
                        ClientBackendEvents.receive(context.connection(), message.part);
                    else ServerBackendEvents.receive(context.connection(), message.part);
                });
    }

    static DataObject packet(String kind, UUID token, long root, int id) {
        return new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of(
                "kind", kind, "session", token, "root", root, "id", (long) id));
    }

    static <T> T field(DataObject input, String key, Class<T> type) {
        return input.get(key).orElseThrow().toJava(type);
    }

    static int number(DataObject input, String key) {
        return Math.toIntExact(field(input, key, Long.class));
    }

    /** 普通协议会略过未知本地字段。指令回包要求整个对象可交付，且绝不导出宿主对象。 */
    static boolean transferable(DataObject data) {
        return check(data.values().values(), new IdentityHashMap<>(), DataObjectTypeRegister.shared().limits().depth());
    }

    private static boolean check(Collection<?> fields, IdentityHashMap<ValueNode, Boolean> seen, int depth) {
        if (depth < 0) return false;
        for (Object item : fields) {
            ValueContainer field = (ValueContainer) item;
            ValueNode node = ValueNode.source(field.current());
            if (seen.put(node, true) != null) continue;
            if (node.structured()) {
                var children = node.structure() instanceof DataObject object ? object.values().values() : (List<?>) node.structure();
                if (!check(children, seen, depth - 1)) return false;
            } else {
                if (node instanceof JavaValue<?> java && (java.value() instanceof CallIdentity
                        || java.value() instanceof CommandFrame || java.value() instanceof Module)) return false;
                if (field.toBytes() == null) return false;
            }
        }
        return true;
    }
}
