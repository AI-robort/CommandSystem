package org.blackhuhu.commandsystem.register_list;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;
import org.blackhuhu.commandsystem.api.AutoRegistry;
import org.blackhuhu.commandsystem.api.backend.BackendMethod;
import org.blackhuhu.commandsystem.api.backend.BackendRegistry;
import org.blackhuhu.commandsystem.api.backend.lua.LuaApiHost;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.data.codec.RegisterDataCodec;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.cache.RegisterResourceCaches;
import org.blackhuhu.commandsystem.api.database.command_system.RegisterCommandSystemData;
import org.blackhuhu.commandsystem.api.database.control_pack.RegisterControlPackMethod;
import org.blackhuhu.commandsystem.api.database.control_pack.render.RegisterControlPackRender;
import org.blackhuhu.commandsystem.api.database.data_base_server.ServerDatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.file_web.RegisterWebNodeFactory;
import org.blackhuhu.commandsystem.api.database.file_web.WebNodeFactory;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.cache.ResourceCacheRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.command_system.CommandSystemDataRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.control_pack.ControlPackRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.gui_vm.GuiRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.util.data_object.DataObjectCodecImpl;

import java.nio.file.Path;
import java.util.function.Function;
import java.util.function.Supplier;

/** 集中登记注解与处理器的对应关系，扫描由构造事件统一触发。 */
public final class AutoRegistryHandler {
    private static final DataObjectTypeRegister DATA_TYPES = new DataObjectTypeRegister();
    private static final BackendMethodRegister BACKENDS = new BackendMethodRegister();
    private static final DatabaseMethodRegister DATABASES = new DatabaseMethodRegister();
    private static final WebNodeFactoryRegister WEB_NODE_FACTORIES = new WebNodeFactoryRegister();
    private static final ResourceCacheMethodRegister RESOURCE_CACHE = new ResourceCacheMethodRegister();
    private static final ControlPackMethodRegister CONTROL_PACKS = new ControlPackMethodRegister();
    private static final CommandSystemDataMethodRegister COMMAND_SYSTEM_DATA = new CommandSystemDataMethodRegister();

    private AutoRegistryHandler() {
    }

    /** 扫描完成后，每个逻辑端各自构建并持有一份。 */
    public static DataObjectCodecImpl createDataObjects() {
        if (!AutoRegistry.isReady()) throw new IllegalStateException("自动注册尚未完成");
        return DATA_TYPES.create();
    }

    /** 每个逻辑端独立装配后端及指令森林。宿主在首次执行前调用 init，按每次调用提供来源和账户库。 */
    public static BackendRegistry createBackend(Side side, DataObjectCodec objects, Supplier<Side> source,
                                                Supplier<ServerDatabaseRegistry> database) {
        if (!AutoRegistry.isReady()) throw new IllegalStateException("自动注册尚未完成");
        return BACKENDS.create(side, objects, source, database);
    }

    /** 客户端后端就绪后装配界面注册表。由客户端宿主传入初始化数据。 */
    public static GuiRegistryImpl createGui(BackendRegistry backend) {
        if (FMLEnvironment.dist != Dist.CLIENT) throw new IllegalStateException("只能在客户端装配界面");
        if (!AutoRegistry.isReady()) throw new IllegalStateException("自动注册尚未完成");
        return GuiMethodRegister.INSTANCE.create(backend);
    }

    /** 每个运行时只向本端主表装配一次。服务端账号共用声明，不重新扫描。 */
    public static void installDatabase(Side side, DatabaseRegistryImpl registry) {
        if (!AutoRegistry.isReady()) throw new IllegalStateException("自动注册尚未完成");
        DATABASES.install(side, registry);
    }

    /** 每张共享文件网装配一份本端的后缀索引。 */
    public static Function<String, WebNodeFactory<?>> createWebNodeFactories(Side side) {
        if (!AutoRegistry.isReady()) throw new IllegalStateException("自动注册尚未完成");
        return WEB_NODE_FACTORIES.create(side);
    }

    /** 每个数据库主表一份。宿主补齐本端私有存储后再冻结。 */
    public static ResourceCacheRegistryImpl createResourceCache(Side side, Path root, DataObjectCodec codec) {
        if (!AutoRegistry.isReady()) throw new IllegalStateException("自动注册尚未完成");
        return RESOURCE_CACHE.create(side, root, codec);
    }

    /** 每个逻辑运行时装配一次，各账号共享本端的内容方法和静态外观索引。 */
    public static ControlPackRegistryImpl createControlPacks(Side side) {
        if (!AutoRegistry.isReady()) throw new IllegalStateException("自动注册尚未完成");
        return CONTROL_PACKS.create(side);
    }

    /** 复用文件网、控制包和缓存的本端登记结果，只为额外的业务键装配一次。 */
    public static CommandSystemDataRegistryImpl createCommandSystemData(Side side, ControlPackRegistryImpl packs,
                                                                        ResourceCacheRegistryImpl cache,
                                                                        Function<String, WebNodeFactory<?>> factories) {
        if (!AutoRegistry.isReady()) throw new IllegalStateException("自动注册尚未完成");
        return COMMAND_SYSTEM_DATA.create(side, packs, cache, factories);
    }

    /** 由 {@link AutoRegistry#init()} 手动装配。只登记独立注册项，桥接方法由所属实例绑定。 */
    public static void registerAll() {
        // 双端通用规则（包括单人游戏的内置服务端）
        AutoRegistry.registerVersionedHandler(RegisterDataCodec.class, DATA_TYPES);
        AutoRegistry.registerVersionedHandler(BackendMethod.class, BACKENDS);
        AutoRegistry.registerVersionedHandler(LuaApiHost.class, LuaApiHostRegister.INSTANCE);
        AutoRegistry.registerVersionedHandler(RegisterDatabase.class, DATABASES);
        AutoRegistry.registerVersionedHandler(RegisterWebNodeFactory.class, WEB_NODE_FACTORIES);
        AutoRegistry.registerVersionedHandler(RegisterResourceCaches.class, RESOURCE_CACHE);
        AutoRegistry.registerVersionedHandler(RegisterCommandSystemData.class, COMMAND_SYSTEM_DATA);
        AutoRegistry.registerVersionedHandler(RegisterControlPackMethod.class, CONTROL_PACKS);
        AutoRegistry.registerVersionedHandler(RegisterControlPackRender.class, CONTROL_PACKS);

        if (FMLEnvironment.dist == Dist.CLIENT) {
            // 物理端筛选先于注册桥的加载，独立服务端不解析 GUI 的胜出类。
            GuiMethodRegister.INSTANCE.registerHandlers();
        }

        if (FMLEnvironment.dist == Dist.DEDICATED_SERVER) {
            // 仅独立服务端规则
        }
    }
}
