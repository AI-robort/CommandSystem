package org.blackhuhu.commandsystem.gui_vm;

import com.mojang.blaze3d.systems.RenderSystem;
import org.blackhuhu.commandsystem.api.gui_vm.GuiVM;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm.GuiRegistry;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm.RenderLayer;
import org.blackhuhu.commandsystem.register_list.GuiMethodRegister;
import org.blackhuhu.commandsystem.subsystem.html.HtmlRegistryImpl;
import org.blackhuhu.commandsystem.util.infrastructure.RegistrationFactory;
import org.jetbrains.annotations.ApiStatus;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/** 当前逻辑客户端共享工厂。具体界面及各层只由本次创建的 GuiVM 持有。 */
public final class GuiRegistryImpl implements GuiRegistry {
    private static volatile GuiRegistryImpl instance;
    private final Map<String, Factory> factories = new HashMap<>();
    private volatile boolean closed;

    private record Factory(String key, int order, Supplier<? extends RenderLayer.Factory> lazy) {}

    private GuiRegistryImpl() {}

    public static GuiRegistry getInstance() {
        var current = instance;
        if (current == null) throw new IllegalStateException("客户端界面注册表未启动");
        return current;
    }

    @Override public synchronized void registerFactory(String key, int order,
                                                       Class<? extends RenderLayer.Factory> factoryClass) {
        requireOpen();
        if (key == null || key.isBlank() || factories.containsKey(key))
            throw new IllegalArgumentException("渲染层键为空白或已登记 " + key);
        if (factoryClass == null || !RenderLayer.Factory.class.isAssignableFrom(factoryClass))
            throw new IllegalArgumentException("无效的渲染层工厂 " + key);
        factories.put(key, new Factory(key, order, RegistrationFactory.lazy(factoryClass)));
    }

    /** 校验整份请求后再开始构造，执行扩展代码时不持有注册表锁。 */
    private synchronized List<Factory> select(List<String> keys) {
        requireOpen();
        var seen = new HashSet<String>();
        var selected = new ArrayList<Factory>(keys.size());
        for (var key : keys) {
            if (key == null || key.isBlank() || !seen.add(key))
                throw new IllegalArgumentException("渲染层键为空白或重复 " + key);
            var factory = factories.get(key);
            if (factory == null) throw new IllegalArgumentException("未登记渲染层 " + key);
            selected.add(factory);
        }
        selected.sort(Comparator.comparingInt(Factory::order));
        return selected;
    }

    @Override public GuiVM create(List<String> layerKeys, DataObject data) {
        RenderSystem.assertOnRenderThread();
        var selected = select(layerKeys);
        var initial = data.copy();
        var vm = new GuiVMImpl(this, initial);
        var layers = new LinkedHashMap<String, RenderLayer>();
        String key = null;
        try {
            for (var factory : selected) {
                key = factory.key();
                var layer = factory.lazy().get().create(vm, initial);
                layers.put(key, Objects.requireNonNull(layer, "渲染层工厂返回 null"));
            }
            vm.attach(layers);
            return vm;
        } catch (RuntimeException | LinkageError cause) {
            var failure = new IllegalStateException("创建渲染层失败 " + key, cause);
            GuiVMImpl.release(List.copyOf(layers.values()), failure);
            throw failure;
        }
    }

    boolean isOpen() { return !closed; }

    private void requireOpen() {
        if (closed) throw new IllegalStateException("客户端界面注册表已关闭");
    }

    private synchronized void close() {
        closed = true;
        factories.clear();
    }

    /** 仅供客户端生命周期事件装配。全部胜出声明登记成功后才发布单例。 */
    @ApiStatus.Internal
    public static final class Lifecycle {
        private Lifecycle() {}

        /** 只推进已打开过的常驻界面。绑定失效后停止旧层，等宿主再次使用时重新创建。 */
        public static GuiVM retain(GuiVM gui, boolean visible, int width, int height) {
            if (gui == null) return null;
            if (!(gui instanceof GuiVMImpl vm)) throw new IllegalArgumentException("需要本端创建的界面");
            if (!vm.valid()) {
                vm.close();
                return null;
            }
            if (!visible && width > 0 && height > 0) vm.updateHidden(width, height);
            return gui;
        }

        public static synchronized void start() {
            if (instance != null) throw new IllegalStateException("客户端界面注册表已启动");
            var registry = new GuiRegistryImpl();
            GuiMethodRegister.install(registry);
            HtmlRegistryImpl.Lifecycle.start((gui, key) ->
                    gui instanceof GuiVMImpl vm ? vm.findLayer(registry, key) : null);
            instance = registry;
        }

        public static synchronized void stop() {
            var previous = instance;
            instance = null;
            if (previous != null) previous.close();
            HtmlRegistryImpl.Lifecycle.stop();
        }
    }
}
