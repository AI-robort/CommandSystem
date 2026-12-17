package org.blackhuhu.commandsystem.register_list;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforgespi.language.ModFileScanData;
import org.blackhuhu.commandsystem.api.AutoRegistry;
import org.blackhuhu.commandsystem.api.backend.BackendRegistry;
import org.blackhuhu.commandsystem.api.gui_vm.GuiRegistry;
import org.blackhuhu.commandsystem.api.gui_vm.RegisterGuiModule;
import org.blackhuhu.commandsystem.api.gui_vm.RegisterRenderLayer;
import org.blackhuhu.commandsystem.api.gui_vm.RenderLayer;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;
import org.blackhuhu.commandsystem.gui_vm.GuiRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.util.infrastructure.RegistrationFactory;
import org.blackhuhu.commandsystem.version.VersionManager;
import org.blackhuhu.commandsystem.version.VersionManager.Entry;

import java.util.LinkedHashMap;
import java.util.Map;

/** 客户端共享模块和渲染层独立选版。扫描时只读取声明，装配时才校验各表的胜出类。 */
public final class GuiMethodRegister implements AutoRegistry.VersionedRegistryHandler {
    private static final GuiMethodRegister SCANNED = new GuiMethodRegister();

    private final Map<String, Entry<Side>> modules = new LinkedHashMap<>();
    private final Map<String, Entry<Integer>> layers = new LinkedHashMap<>();
    private final VersionManager<String, Side> moduleVersions = new VersionManager<>("client/gui/modules", modules);
    private final VersionManager<String, Integer> layerVersions = new VersionManager<>("client/gui/layers", layers);

    static void onScan(ModFileScanData.AnnotationData data, Dist dist, String modId, String version) {
        SCANNED.register(data, dist, modId, version);
    }

    /** 客户端后端就绪后，按本次扫描结果装配界面。 */
    public static GuiRegistryImpl createGui(BackendRegistry backend) {
        if (FMLEnvironment.dist != Dist.CLIENT) throw new IllegalStateException("只能在客户端装配界面");
        if (!AutoRegistry.isReady()) throw new IllegalStateException("自动注册尚未完成");
        return SCANNED.create(backend);
    }

    @Override
    public void register(ModFileScanData.AnnotationData data, Dist dist, String modId, String version) {
        if (dist != Dist.CLIENT) return;
        String member = data.clazz().getClassName();
        String key = (String) data.annotationData().get("key");
        String annotation = data.annotationType().getClassName();
        if (annotation.equals(RegisterGuiModule.class.getName())) {
            moduleVersions.register(key, new Entry<>(version, modId, member, Side.CLIENT));
        } else if (annotation.equals(RegisterRenderLayer.class.getName())) {
            Integer order = (Integer) data.annotationData().get("order");
            layerVersions.register(key, new Entry<>(version, modId, member, order));
        } else {
            throw new IllegalArgumentException("未知的界面注册注解 " + annotation);
        }
    }

    /** 每个运行时持有自己的模块句柄和工厂缓存，构造入口在首次使用时才执行。 */
    public GuiRegistryImpl create(BackendRegistry backend) {
        var registry = new GuiRegistryImpl(backend);
        var loader = Thread.currentThread().getContextClassLoader();
        modules.forEach((key, entry) -> {
            try {
                var type = Class.forName(entry.member(), false, loader).asSubclass(Module.class);
                registry.registerGuiModule(key, new ModuleHandle<>(type));
            } catch (ClassNotFoundException | RuntimeException | LinkageError failure) {
                throw new IllegalArgumentException("装配界面模块失败 " + key + " / " + entry.member(), failure);
            }
        });
        layers.forEach((key, entry) -> {
            try {
                var type = Class.forName(entry.member(), false, loader).asSubclass(RenderLayer.Factory.class);
                var info = new GuiRegistry.LayerInfo(key, entry.declaration(), entry.implementationVersion(), entry.provider());
                registry.registerRenderLayer(info, RegistrationFactory.factory(type));
            } catch (ClassNotFoundException | RuntimeException | LinkageError failure) {
                throw new IllegalArgumentException("装配渲染层失败 " + key + " / " + entry.member(), failure);
            }
        });
        return registry;
    }
}
