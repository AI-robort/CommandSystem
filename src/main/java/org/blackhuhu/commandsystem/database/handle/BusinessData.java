package org.blackhuhu.commandsystem.database.handle;

import net.minecraft.network.Connection;
import org.blackhuhu.commandsystem.api.backend.CommandFrame;
import org.blackhuhu.commandsystem.api.data.JavaValue;
import org.blackhuhu.commandsystem.api.database.bridge.DataBridge;
import org.blackhuhu.commandsystem.api.database.cache.BakePort;
import org.blackhuhu.commandsystem.api.database.file.BuildReader;
import org.blackhuhu.commandsystem.api.database.storage.StorageChanges;
import org.blackhuhu.commandsystem.api.database.table.DataNode;
import org.blackhuhu.commandsystem.api.subsystem.file_save.ConfigWriter;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.module.Module;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.util.data_object.DataTypes;
import org.blackhuhu.commandsystem.util.data_object.ValueNode;

import java.nio.file.Path;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/** 本地交付保留普通业务引用。权限、宿主实例和连接不出桥，网络交付还须可完整编码。 */
public final class BusinessData {
    private BusinessData() {}

    public static boolean valid(DataObject data, boolean wire) {
        return valid(data, wire, null);
    }

    public static boolean valid(DataObject data, boolean wire, Predicate<UUID> privateId) {
        if (data == null) return true;
        try {
            return check(data, wire, privateId, new IdentityHashMap<>(), DataObjectTypeRegister.shared().limits().depth());
        } catch (RuntimeException invalid) {
            return false;
        }
    }

    private static boolean privateText(String text, Predicate<UUID> privateId) {
        if (text.length() != 36 || text.charAt(8) != '-') return false;
        try { return privateId.test(UUID.fromString(text)); }
        catch (IllegalArgumentException other) { return false; }
    }

    private static boolean check(Object data, boolean wire, Predicate<UUID> privateId,
                                 IdentityHashMap<ValueNode, Boolean> seen, int depth) {
        if (depth < 0) return false;
        Collection<?> fields;
        if (data instanceof DataObject object) {
            var entries = object.values();
            if (privateId != null && entries.keySet().stream().anyMatch(key -> privateText(key, privateId))) return false;
            fields = entries.values();
        } else fields = (List<?>) data;
        for (Object item : fields) {
            var field = (ValueContainer) item;
            var node = ValueNode.source(field.current());
            if (seen.put(node, true) != null) continue;
            if (node.structured()) {
                if (!check(node.structure(), wire, privateId, seen, depth - 1)) return false;
            } else {
                if (privateId != null) {
                    if (DataTypes.UUID.equals(node.type()) && privateId.test(field.toJava(UUID.class))) return false;
                    if (DataTypes.STRING.equals(node.type()) && privateText(field.toJava(String.class), privateId)) return false;
                }
                if (node instanceof JavaValue<?> value) {
                    Object raw = value.value();
                    if (privateId != null && node.type() == null && (raw instanceof UUID id && privateId.test(id)
                            || raw instanceof String text && privateText(text, privateId))) return false;
                    if (raw instanceof Module || raw instanceof DataNode || raw instanceof DataHandle || raw instanceof DataBridge
                            || raw instanceof CallIdentity || raw instanceof CommandFrame
                            || raw instanceof DirtyMarkTransfer || raw instanceof BooleanSupplier
                            || raw instanceof Connection || raw instanceof BakePort || raw instanceof ConfigWriter
                            || raw instanceof StorageChanges || raw instanceof BuildReader
                            || wire && (raw instanceof Path || raw instanceof java.io.File)) return false;
                }
                if (wire && field.toBytes() == null) return false;
            }
        }
        return true;
    }
}
