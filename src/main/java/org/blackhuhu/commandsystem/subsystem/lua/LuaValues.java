package org.blackhuhu.commandsystem.subsystem.lua;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.database.handle.BusinessData;
import org.blackhuhu.commandsystem.util.data_object.ValueNode;
import org.blackhuhu.commandsystem.util.data_object.codec.SnapshotCodec;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs;
import org.blackhuhu.commandsystem.util.data_object.DataTypes;
import org.squiddev.cobalt.Constants;
import org.squiddev.cobalt.LuaError;
import org.squiddev.cobalt.LuaString;
import org.squiddev.cobalt.LuaTable;
import org.squiddev.cobalt.LuaValue;
import org.squiddev.cobalt.ValueFactory;
import org.squiddev.cobalt.Varargs;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.blackhuhu.commandsystem.util.data_object.ValueContainer.of;

/** 按实际数量逐项复制。nil 占一位，Lua 表不能带着活动 VM 的引用进入 Java 宿主。 */
final class LuaValues {
    private LuaValues() {}

    static String name(LuaValue key) throws LuaError {
        if (!(key instanceof LuaString)) throw error("Lua 字段需要字符串键");
        return BuiltinCodecs.text(BuiltinCodecs.luaBytes(key));
    }

    static LuaString string(String value) { return LuaString.valueOf(BuiltinCodecs.utf8(value)); }

    static LuaError error(String message) { return new LuaError(string(message)); }

    /** Cobalt 的异常把每个原始字节映射为一个字符。在 Java 诊断出口恢复 UTF-8。 */
    static String diagnostic(Throwable failure) {
        String message = failure.getMessage();
        if (!(failure instanceof LuaError || failure instanceof org.squiddev.cobalt.compiler.CompileException)
                || message == null || !StandardCharsets.ISO_8859_1.newEncoder().canEncode(message)) return message;
        try { return BuiltinCodecs.text(message.getBytes(StandardCharsets.ISO_8859_1)); }
        catch (IllegalArgumentException binary) { return message; }
    }

    static List<ValueContainer> freeze(Varargs args) {
        var types = DataObjectTypeRegister.shared();
        var result = new ArrayList<ValueContainer>(args.count());
        for (int i = 1; i <= args.count(); ++i) {
            LuaValue value = args.arg(i);
            try {
                var type = switch (value.type()) {
                    case Constants.TNIL -> DataTypes.NULL;
                    case Constants.TBOOLEAN -> DataTypes.BOOLEAN;
                    case Constants.TSTRING -> DataTypes.STRING;
                    case Constants.TNUMBER -> {
                        double n = value.toDouble();
                        yield n == Math.rint(n) && n >= -0x1p63 && n < 0x1p63 ? DataTypes.LONG : DataTypes.DOUBLE;
                    }
                    case Constants.TTABLE -> ((LuaTable) value).rawget(1).isNil() ? DataTypes.OBJECT : DataTypes.LIST;
                    default -> throw new IllegalArgumentException("不支持的 Lua 值 " + value.typeName());
                };
                result.add(of(BuiltinCodecs.fromLua(types, type, value)));
            } catch (IllegalArgumentException failure) {
                throw new IllegalArgumentException("无法转换 Lua 第 " + i + " 个值", failure);
            }
        }
        return List.copyOf(result);
    }

    static Varargs thaw(List<ValueContainer> args) {
        var values = new LuaValue[args.size()];
        for (int i = 0; i < values.length; i++) {
            values[i] = args.get(i).toLua();
            if (values[i] == null) throw new IllegalArgumentException("第 " + (i + 1) + " 个值缺少 Lua 转换器");
        }
        return ValueFactory.varargsOf(values);
    }

    static List<ValueContainer> errorReply(String code) {
        return List.of(of(BuiltinCodecs.fromJava(DataObjectTypeRegister.shared(), DataTypes.OBJECT,
                new org.blackhuhu.commandsystem.util.data_object.DataObject(java.util.Map.of("errorCode", code)))));
    }

    /** 指令和句柄都只交付完整的可转换数据。Java 引用、帧、身份都不能混进结果表。 */
    static List<ValueContainer> reply(DataObject result) {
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
        return errorReply("NOT_TRANSFERABLE");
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
