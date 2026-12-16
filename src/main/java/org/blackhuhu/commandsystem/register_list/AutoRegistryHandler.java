package org.blackhuhu.commandsystem.register_list;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;
import org.blackhuhu.commandsystem.api.AutoRegistry;
import org.blackhuhu.commandsystem.api.backend.BackendMethod;
import org.blackhuhu.commandsystem.api.backend.BackendRegistry;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.data.codec.RegisterDataCodec;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.command_system.build_config.RegisterBuild;
import org.blackhuhu.commandsystem.subsystem.database.file_source.PackSchema;
import org.blackhuhu.commandsystem.api.database.RegisterFileMethod;
import org.blackhuhu.commandsystem.api.database.RegistrationPath;
import org.blackhuhu.commandsystem.api.database.data_base_server.ServerDatabaseRegistry;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.selection.ServerControlPackCatalog;
import org.blackhuhu.commandsystem.api.sub_system.file_web.RegisterWebNodeFactory;
import org.blackhuhu.commandsystem.api.sub_system.file_web.WebNodeFactory;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaApiHost;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.gui_vm.GuiRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.util.data_object.DataObjectCodecImpl;

import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

/** 集中登记注解与处理器的对应关系，扫描由构造事件统一触发。 */
public final class AutoRegistryHandler {
    private static final DataObjectTypeRegister DATA_TYPES = new DataObjectTypeRegister();
    private static final BackendMethodRegister BACKENDS = new BackendMethodRegister();
    private static final BuildRegister BUILDS = new BuildRegister();
    private static final DatabaseMethodRegister DATABASES = new DatabaseMethodRegister();
    private static final WebNodeFactoryRegister WEB_NODE_FACTORIES = new WebNodeFactoryRegister();
    private static final LuaApiHostRegister LUA_HOSTS = new LuaApiHostRegister();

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

    public static PackSchema packSchema() {
        if (!AutoRegistry.isReady()) throw new IllegalStateException("自动注册尚未完成");
        return new PackSchema(BUILDS.registrations(), WEB_NODE_FACTORIES.readers());
    }

    public static List<ServerControlPackCatalog.Registration> controlPackRegistrations() {
        if (!AutoRegistry.isReady()) throw new IllegalStateException("自动注册尚未完成");
        return DATABASES.controlPackRegistrations();
    }

    public static RegistrationPath databaseDirectory(Side side, String root, String child) {
        if (!AutoRegistry.isReady()) throw new IllegalStateException("自动注册尚未完成");
        return DATABASES.directory(side, root, child);
    }

    /** 每张共享文件网装配一份本端的后缀索引。 */
    public static Function<String, WebNodeFactory<?>> createWebNodeFactories(Side side) {
        if (!AutoRegistry.isReady()) throw new IllegalStateException("自动注册尚未完成");
        return WEB_NODE_FACTORIES.create(side);
    }

    /** 本端 Lua 模块装配时取得已选版的宿主声明。 */
    public static List<LuaApiHostRegister.Host> luaHosts(Side side) {
        if (!AutoRegistry.isReady()) throw new IllegalStateException("自动注册尚未完成");
        return LUA_HOSTS.hosts(side);
    }

    /** 由 {@link AutoRegistry#init()} 手动装配。只登记独立注册项，桥接方法由所属实例绑定。 */
    public static void registerAll() {
        // 双端通用规则（包括单人游戏的内置服务端）
        AutoRegistry.registerVersionedHandler(RegisterDataCodec.class, DATA_TYPES);
        AutoRegistry.registerVersionedHandler(BackendMethod.class, BACKENDS);
        AutoRegistry.registerVersionedHandler(RegisterBuild.class, BUILDS);
        AutoRegistry.registerVersionedHandler(RegisterDatabase.class, DATABASES);
        AutoRegistry.registerVersionedHandler(RegisterFileMethod.class, DATABASES);
        AutoRegistry.registerVersionedHandler(RegisterWebNodeFactory.class, WEB_NODE_FACTORIES);
        AutoRegistry.registerVersionedHandler(LuaApiHost.class, LUA_HOSTS);

        if (FMLEnvironment.dist == Dist.CLIENT) {
            // 物理端筛选先于注册桥的加载，独立服务端不解析 GUI 的胜出类。
            GuiMethodRegister.INSTANCE.registerHandlers();
            HtmlMethodRegister.INSTANCE.registerHandlers();
        }

        if (FMLEnvironment.dist == Dist.DEDICATED_SERVER) {
            // 仅独立服务端规则
        }
    }
}
