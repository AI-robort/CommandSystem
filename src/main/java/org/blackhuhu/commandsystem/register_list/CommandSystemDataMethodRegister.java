package org.blackhuhu.commandsystem.register_list;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.modscan.ModAnnotation;
import net.neoforged.neoforgespi.language.ModFileScanData;
import org.blackhuhu.commandsystem.api.AutoRegistry;
import org.blackhuhu.commandsystem.api.database.command_system.CommandSystemDataRegistry.Registration;
import org.blackhuhu.commandsystem.api.database.file_web.WebNodeFactory;
import org.blackhuhu.commandsystem.subsystem.database.cache.ResourceCacheRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.command_system.CommandSystemDataRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.control_pack.ControlPackRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.util.infrastructure.RegistrationFactory;
import org.blackhuhu.commandsystem.version.VersionManager;
import org.blackhuhu.commandsystem.version.VersionManager.Entry;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;

/** 按组键和逻辑端选版。扫描期间只记录类型名，装配时才创建本端胜出的登记类。 */
public final class CommandSystemDataMethodRegister implements AutoRegistry.VersionedRegistryHandler {
    private final Map<String, Entry<Side>> client = new LinkedHashMap<>();
    private final Map<String, Entry<Side>> server = new LinkedHashMap<>();
    private final VersionManager<String, Side> clientGroups = new VersionManager<>("client/command_system", client);
    private final VersionManager<String, Side> serverGroups = new VersionManager<>("server/command_system", server);

    @Override
    public void register(ModFileScanData.AnnotationData data, Dist dist, String modId, String version) {
        var declared = (ModAnnotation.EnumHolder) data.annotationData().get("side");
        var side = declared == null ? Side.COMMON : Side.valueOf(declared.value());
        String key = (String) data.annotationData().get("key");
        var item = new Entry<>(version, modId, data.clazz().getClassName(), side);
        if (dist == Dist.CLIENT && side != Side.SERVER) clientGroups.register(key, item);
        if (side != Side.CLIENT) serverGroups.register(key, item);
    }

    public CommandSystemDataRegistryImpl create(Side side, ControlPackRegistryImpl packs, ResourceCacheRegistryImpl cache,
                                                 Function<String, WebNodeFactory<?>> factories) {
        if (side != packs.side() || side != cache.side()) throw new IllegalArgumentException("数据注册端不匹配");
        var result = new CommandSystemDataRegistryImpl();
        var loader = Thread.currentThread().getContextClassLoader();
        (side == Side.CLIENT ? client : server).forEach((key, entry) -> {
            try {
                var type = Class.forName(entry.member(), false, loader).asSubclass(Registration.class);
                result.register(key, RegistrationFactory.factory(type).get());
            } catch (ClassNotFoundException | RuntimeException | LinkageError failure) {
                throw new IllegalArgumentException("装配数据注册组失败 " + key + " / " + entry.member(), failure);
            }
        });
        result.freeze(packs, cache, factories);
        return result;
    }
}
