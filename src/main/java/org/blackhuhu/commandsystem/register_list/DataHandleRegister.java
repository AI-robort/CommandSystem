package org.blackhuhu.commandsystem.register_list;

import net.neoforged.neoforgespi.language.ModFileScanData;
import net.neoforged.fml.loading.modscan.ModAnnotation;
import org.blackhuhu.commandsystem.api.database.annotation.RegisterDataHandle.Caller;
import org.blackhuhu.commandsystem.api.database.registry.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.util.MemberScan;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.version.VersionManager;
import org.blackhuhu.commandsystem.version.VersionManager.Entry;
import org.objectweb.asm.Opcodes;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** 单端句柄声明独立选版。只解析胜出类的静态签发入口，不持有账号、存储或已签发的桥。 */
final class DataHandleRegister {
    private record Access(boolean localOnly, Caller caller) {}
    private final Map<String, Entry<Access>> handles = new LinkedHashMap<>();
    private final VersionManager<String, Access> versions;

    DataHandleRegister(Side side) {
        versions = new VersionManager<>(side.directory() + "/database/handle", handles);
    }

    void onScan(ModFileScanData.AnnotationData data, String modId, String version) {
        var spec = data.annotationData();
        var caller = spec.get("caller") instanceof ModAnnotation.EnumHolder value
                ? Caller.valueOf(value.value()) : Caller.BOTH;
        versions.register((String) spec.get("value"), new Entry<>(version, modId,
                data.clazz().getClassName(), new Access(Boolean.TRUE.equals(spec.get("localOnly")), caller)));
    }

    Map<String, DatabaseRegistry.Handle> resolve(MemberScan scan) {
        var selected = new LinkedHashMap<String, DatabaseRegistry.Handle>();
        handles.forEach((key, entry) -> selected.put(key, resolveHandle(scan, entry)));
        return Collections.unmodifiableMap(selected);
    }

    private static final MethodType HANDLE = MethodType.methodType(DataHandle.class,
            DataTable.class, String.class, DataObject.class);
    private static final MethodType SHORT_HANDLE = HANDLE.dropParameterTypes(1, 2);

    private static DatabaseRegistry.Handle resolveHandle(MemberScan scan, Entry<Access> entry) {
        var owner = DatabaseRegistration.load(entry.member());
        MethodHandle target = null;
        for (var method : scan.read(entry.member()).methods) {
            if (!method.name.equals("getHandle") || (method.access & Opcodes.ACC_STATIC) == 0) continue;
            var signature = MethodType.fromMethodDescriptorString(method.desc, owner.getClassLoader());
            if (!signature.equals(HANDLE) && !signature.equals(SHORT_HANDLE)) continue;
            if (target != null) throw new IllegalArgumentException("句柄类重复声明 getHandle " + entry.member());
            try {
                target = MethodHandles.privateLookupIn(owner, MethodHandles.lookup())
                        .findStatic(owner, method.name, signature);
            } catch (ReflectiveOperationException failure) {
                throw new IllegalArgumentException("无法装配句柄 " + entry.member(), failure);
            }
        }
        if (target == null) throw new IllegalArgumentException("缺少静态 DataHandle getHandle(DataTable, [String,] DataObject) "
                + entry.member());
        var call = target.type().equals(HANDLE) ? target : MethodHandles.dropArguments(target, 1, String.class);
        return new DatabaseRegistry.Handle((table, key, data) -> {
            try {
                return (DataHandle) call.invokeExact(table, key, data);
            } catch (RuntimeException | Error e) {
                throw e;
            } catch (Throwable failure) {
                throw new IllegalStateException("句柄调用失败 " + entry.member(), failure);
            }
        }, entry.declaration().localOnly(), entry.declaration().caller());
    }
}
