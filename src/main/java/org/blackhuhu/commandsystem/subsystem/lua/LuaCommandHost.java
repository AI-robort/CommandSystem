package org.blackhuhu.commandsystem.subsystem.lua;

import org.blackhuhu.commandsystem.api.subsystem.lua.RegisterLuaFunction;
import org.blackhuhu.commandsystem.api.subsystem.lua.RegisterLuaHost;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.backend.command.CommandResults;
import org.blackhuhu.commandsystem.backend.command.CommandScope;
import org.blackhuhu.commandsystem.database.handle.BusinessData;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs;
import org.blackhuhu.commandsystem.util.data_object.DataTypes;
import org.blackhuhu.commandsystem.util.data_object.ValueNode;
import org.blackhuhu.commandsystem.util.data_object.codec.SnapshotCodec;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import static org.blackhuhu.commandsystem.util.data_object.ValueContainer.of;

/** command.exec 接收一条完整指令。指令树决定目标、参数类型、转发方向和权限。 */
@Version("1.0")
@RegisterLuaHost("command")
public final class LuaCommandHost {
    @RegisterLuaFunction
    private CompletionStage<List<ValueContainer>> exec(List<ValueContainer> args) {
        if (args.size() != 1 || !DataTypes.STRING.equals(args.getFirst().current().type()))
            return CompletableFuture.completedStage(error("INVALID_ARGUMENT"));
        var text = args.getFirst().toJava(String.class);
        if (text.isBlank()) return CompletableFuture.completedStage(error("INVALID_ARGUMENT"));
        return CommandScope.exec(text).thenApply(LuaCommandHost::reply);
    }

    private static List<ValueContainer> error(String code) {
        return List.of(of(BuiltinCodecs.fromJava(DataObjectTypeRegister.shared(), DataTypes.OBJECT,
                CommandResults.error(code))));
    }

    /** 本端指令也只能交付完整的可转换数据。Java 引用、帧、身份都不能混进结果表。 */
    private static List<ValueContainer> reply(DataObject result) {
        try {
            if (result != null && BusinessData.valid(result, true)) {
                var bytes = SnapshotCodec.encode(result);
                if (bytes != null) {
                    var snapshot = of(BuiltinCodecs.fromBytes(DataObjectTypeRegister.shared(), DataTypes.OBJECT, bytes));
                    if (convertible(snapshot)) return List.of(snapshot);
                }
            }
        } catch (IllegalArgumentException invalid) {
            // 整份结果拒绝交付，不把缺字段的数据当成成功回包。
        }
        return error("NOT_TRANSFERABLE");
    }

    /** 在有界快照上逐项转换。缺少解码器或整数会丢失精度时，拒绝整条回包。 */
    private static boolean convertible(ValueContainer value) {
        var field = ValueNode.source(value.current());
        if (!field.structured()) return field.isNull() || value.toLua() != null;
        var nested = field.structure();
        var children = nested instanceof DataObject object ? object.values().values() : (List<?>) nested;
        for (var item : children)
            if (!convertible((ValueContainer) item)) return false;
        return true;
    }
}
