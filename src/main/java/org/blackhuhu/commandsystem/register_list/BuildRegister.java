package org.blackhuhu.commandsystem.register_list;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.modscan.ModAnnotation;
import net.neoforged.neoforgespi.language.ModFileScanData;
import org.blackhuhu.commandsystem.api.AutoRegistry;
import org.blackhuhu.commandsystem.api.database.command_system.build_config.Build.Registration;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.version.VersionManager;

import java.util.*;

/** 两端分别选版，只读扫描元数据。独立服不解析被标注的客户端类。 */
public final class BuildRegister implements AutoRegistry.VersionedRegistryHandler {
    private final Map<String, VersionManager.Entry<Registration>> entries = new LinkedHashMap<>();
    private final VersionManager<String, Registration> versions = new VersionManager<>("build", entries);

    @Override public void register(ModFileScanData.AnnotationData data, Dist dist, String modId, String version) {
        var a = data.annotationData();
        String key = (String) a.get("key");
        Side declared = Side.valueOf(((ModAnnotation.EnumHolder) a.get("side")).value());
        for (var side : List.of(Side.CLIENT, Side.SERVER)) {
            if (declared != Side.COMMON && declared != side) continue;
            var rule = new Registration(key, side, Boolean.TRUE.equals(a.get("required")),
                    (String) a.getOrDefault("requiredEntry", "main"), (String) a.getOrDefault("suffix", ""),
                    Boolean.TRUE.equals(a.get("imports")));
            if (key.isBlank() || rule.requiredEntry().isBlank() || rule.suffix().contains("."))
                throw new IllegalArgumentException("无效的 Build 声明 " + key);
            versions.register(side + "/" + key, new VersionManager.Entry<>(version, modId, data.clazz().getClassName(), rule));
        }
    }

    public List<Registration> registrations() {
        return entries.values().stream().map(VersionManager.Entry::declaration).toList();
    }
}
