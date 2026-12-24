package org.blackhuhu.commandsystem.register_list;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.neoforgespi.language.ModFileScanData;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm.GuiRegistry;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm.RenderLayer;
import org.blackhuhu.commandsystem.version.VersionManager;

import java.util.LinkedHashMap;
import java.util.Map;

/** 客户端按层键选版。工厂类名和绘制顺序保存在同一份胜出声明中。 */
public final class GuiMethodRegister {
    private static final Map<String, VersionManager.Entry<Integer>> LAYERS = new LinkedHashMap<>();
    private static final VersionManager<String, Integer> VERSIONS =
            new VersionManager<>("client/gui_vm/layers", LAYERS);

    private GuiMethodRegister() {}

    static void onScan(ModFileScanData.AnnotationData data, Dist dist, String modId, String version) {
        if (dist != Dist.CLIENT) return;
        var spec = data.annotationData();
        VERSIONS.register((String) spec.get("key"), new VersionManager.Entry<>(
                version, modId, data.clazz().getClassName(), (Integer) spec.get("order")));
    }

    /** 客户端装配时只解析胜出类型。静态初始化和构造留到界面首次选中该层。 */
    public static void install(GuiRegistry registry) {
        var loader = Thread.currentThread().getContextClassLoader();
        LAYERS.forEach((key, entry) -> {
            try {
                var type = Class.forName(entry.member(), false, loader).asSubclass(RenderLayer.Factory.class);
                registry.registerFactory(key, entry.declaration(), type);
            } catch (ClassNotFoundException | ClassCastException invalid) {
                throw new IllegalArgumentException("无效的渲染层工厂 " + key + " / " + entry.member(), invalid);
            }
        });
    }
}
