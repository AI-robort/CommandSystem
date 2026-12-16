package org.blackhuhu.commandsystem.subsystem.gui_vm;

import com.mojang.blaze3d.systems.RenderSystem;
import net.neoforged.neoforge.common.util.Lazy;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.cache.RenderCache;
import org.blackhuhu.commandsystem.api.database.command_system.build_config.Build;
import org.blackhuhu.commandsystem.api.gui_vm.config.GuiConfig;
import org.blackhuhu.commandsystem.subsystem.backend.build_config.BuildTable;
import org.blackhuhu.commandsystem.util.data_object.DataObjectContents;
import org.blackhuhu.commandsystem.api.backend.BackendRegistry;
import org.blackhuhu.commandsystem.api.gui_vm.GuiRegistry;
import org.blackhuhu.commandsystem.api.gui_vm.GuiVM;
import org.blackhuhu.commandsystem.api.gui_vm.RenderLayer;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;
import org.blackhuhu.commandsystem.subsystem.backend.command.BackendRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.gui_vm.input.KeyBindings;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.SequencedMap;
import java.util.Set;
import java.util.function.Supplier;

/** 一个客户端运行时的模块和渲染层索引。界面的创建、回收及输入均在渲染线程执行。 */
public final class GuiRegistryImpl implements GuiRegistry.Configured, AutoCloseable {
    private record Entry(LayerInfo info, Lazy<RenderLayer.Factory> factory) {}

    private final BackendRegistryImpl backend;
    private final Map<String, ModuleHandle<?>> modules = new LinkedHashMap<>();
    private final Map<String, Entry> factories = new LinkedHashMap<>();
    private final Set<GuiVMImpl> open = new LinkedHashSet<>();
    private final Set<RenderLayer> owned = Collections.newSetFromMap(new IdentityHashMap<>());
    private SequencedMap<String, LayerInfo> index;
    private boolean initialized;
    private boolean closed;
    private int building;
    private DataObject empty;

    public GuiRegistryImpl(BackendRegistry backend) {
        if (!(Objects.requireNonNull(backend) instanceof BackendRegistryImpl commands)) {
            throw new IllegalArgumentException("后端必须支持绑定渲染上下文");
        }
        this.backend = commands;
    }

    @Override
    public void registerGuiModule(String key, ModuleHandle<?> handle) {
        checkRegistration();
        checkKey(key);
        if (modules.putIfAbsent(key, Objects.requireNonNull(handle)) != null) {
            throw new IllegalArgumentException("重复的界面模块键 " + key);
        }
    }

    @Override
    public void registerRenderLayer(LayerInfo info, Supplier<? extends RenderLayer.Factory> factory) {
        checkRegistration();
        Objects.requireNonNull(factory);
        checkKey(info.key());
        if (info.implementationVersion().isBlank() || info.provider().isBlank()) {
            throw new IllegalArgumentException("缺少渲染层版本或来源 " + info.key());
        }
        var entry = new Entry(info, Lazy.of(factory::get));
        if (factories.putIfAbsent(info.key(), entry) != null) {
            throw new IllegalArgumentException("重复的渲染层键 " + info.key());
        }
        index = null;
    }

    private void checkRegistration() {
        if (initialized || closed) throw new IllegalStateException("界面登记已结束");
    }

    private static void checkKey(String key) {
        if (key.isBlank()) throw new IllegalArgumentException("界面注册键不能为空");
    }

    @Override
    public SequencedMap<String, LayerInfo> renderLayers() {
        if (index == null) {
            var ordered = new LinkedHashMap<String, LayerInfo>();
            factories.values().stream().map(Entry::info)
                    .sorted(Comparator.comparingInt(LayerInfo::order).thenComparing(LayerInfo::key))
                    .forEachOrdered(info -> ordered.put(info.key(), info));
            index = Collections.unmodifiableSequencedMap(ordered);
        }
        return index;
    }

    @Override
    public void init(DataObject data) {
        if (closed) throw new IllegalStateException("界面注册表已关闭");
        Objects.requireNonNull(data);
        modules.values().forEach(handle -> handle.init(data));
        renderLayers();
        empty = DataObjectContents.codecOf(data).orElseThrow().builder().build();
        initialized = true;
    }

    @Override
    public boolean has(String key, Class<?> type, Class<?>... required) {
        return lookup(key, type, required) != null;
    }

    @Override
    public <T> Optional<T> get(String key, Class<T> type, Class<?>... required) {
        ModuleHandle<?> handle = lookup(key, type, required);
        if (handle == null) return Optional.empty();
        if (closed) throw new IllegalStateException("界面注册表已关闭");
        try {
            return Optional.of(type.cast(handle.get()));
        } catch (IllegalStateException failure) {
            throw new IllegalStateException("界面模块加载失败 " + key, failure);
        }
    }

    private ModuleHandle<?> lookup(String key, Class<?> type, Class<?>[] required) {
        checkKey(key);
        ModuleHandle<?> handle = modules.get(key);
        boolean match = matches(handle, type);
        for (Class<?> extra : required) match &= matches(handle, extra);
        return match ? handle : null;
    }

    private static boolean matches(ModuleHandle<?> handle, Class<?> type) {
        if (!type.isInterface()) throw new IllegalArgumentException("查询类型必须为接口 " + type);
        return handle != null && type.isAssignableFrom(handle.type());
    }

    private record Scoped(GuiRegistryImpl registry, Build.Scope scope) implements GuiRegistry.Configured {
        public Configured forScope(Build.Scope other) { return registry.forScope(other); }
        public GuiVM.Configured create(String key) { return create(key, registry.empty); }
        public GuiVM.Configured create(String key, DataObject data) { return registry.configured(scope,key,data); }
        public GuiVM create(List<String> keys, DataObject data) { return registry.create(keys,data); }
        public void registerGuiModule(String key, ModuleHandle<?> handle) { registry.registerGuiModule(key,handle); }
        public void registerRenderLayer(LayerInfo info, Supplier<? extends RenderLayer.Factory> factory) {
            registry.registerRenderLayer(info,factory);
        }
        public SequencedMap<String, LayerInfo> renderLayers() { return registry.renderLayers(); }
        public void init(DataObject data) { registry.init(data); }
        public boolean has(String key, Class<?> type, Class<?>... also) { return registry.has(key,type,also); }
        public <T> Optional<T> get(String key, Class<T> type, Class<?>... also) { return registry.get(key,type,also); }
        public boolean release(String key) { return registry.release(key); }
        public void saveOnRelease() { registry.saveOnRelease(); }
    }

    @Override public Configured forScope(Build.Scope scope) {
        return Objects.requireNonNull(scope) == Build.Scope.LOCAL ? this : new Scoped(this, scope);
    }
    @Override public GuiVM.Configured create(String key) { return create(key, empty); }
    @Override public GuiVM.Configured create(String key, DataObject initial) {
        return configured(Build.Scope.LOCAL, key, initial);
    }

    private GuiVM.Configured configured(Build.Scope scope, String key, DataObject initial) {
        RenderSystem.assertOnRenderThread();
        if (!initialized || closed) throw new IllegalStateException("界面注册表尚未就绪或已关闭");
        var vm = new ConfiguredVM(this, new RenderContextImpl(backend), scope, BuildTable.key(key),
                DataObjectContents.readOnly(initial), KeyBindings.from(empty));
        open.add(vm);
        vm.start(backend);
        return vm;
    }

    /** 发布与创建都在渲染线程。即使宿主尚未把 Screen 放到前台也能完成首次装配。 */
    public void tick() {
        RenderSystem.assertOnRenderThread();
        for (var vm : List.copyOf(open)) if (vm instanceof ConfiguredVM bound) bound.tick();
    }

    RenderLayer createLayer(String key, RenderContextImpl context, DataObject data) {
        building++;
        try {
            var factory = factories.get(key).factory.get();
            var layer = Objects.requireNonNull(factory.create(context, data), "渲染层为空");
            if (!owned.add(layer)) throw new IllegalStateException("工厂复用了已交付的渲染层");
            return layer;
        } catch (RuntimeException error) {
            throw new IllegalStateException("创建渲染层失败 " + key, error);
        } finally { building--; }
    }

    @Override
    public GuiVM create(List<String> layerKeys, DataObject data) {
        RenderSystem.assertOnRenderThread();
        if (!initialized || closed) throw new IllegalStateException("界面注册表尚未就绪或已关闭");
        Objects.requireNonNull(data);
        var selected = new HashSet<String>();
        for (String key : layerKeys) {
            checkKey(key);
            if (!factories.containsKey(key)) throw new IllegalArgumentException("未知渲染层 " + key);
            if (!selected.add(key)) throw new IllegalArgumentException("重复选择渲染层 " + key);
        }

        var bindings = KeyBindings.from(data);
        var context = new RenderContextImpl(backend);
        var layers = new ArrayList<RenderLayer>(selected.size());
        building++;
        try {
            // 稳定排序只比较注册序号。同序号沿用本次调用的列表顺序。
            var ordered = new ArrayList<>(layerKeys);
            ordered.sort(Comparator.comparingInt(key -> index.get(key).order()));
            for (String key : ordered) {
                layers.add(createLayer(key, context, data));
            }
            var vm = new GuiVMImpl(this, context, layers, bindings);
            open.add(vm);
            context.open(selected);
            return vm;
        } catch (RuntimeException | Error failure) {
            context.invalidate();
            closeLayers(layers, failure);
            throw failure;
        } finally {
            building--;
        }
    }

    /** 构造回滚与正常关闭都先停用上下文，再逆序回收。 */
    void closeLayers(List<RenderLayer> layers, Throwable original) {
        IllegalStateException failure = null;
        for (RenderLayer layer : layers.reversed()) {
            try {
                layer.close();
            } catch (RuntimeException | Error cleanup) {
                if (original == null) failure = collect(failure, "关闭渲染层失败", cleanup);
                else if (original != cleanup) original.addSuppressed(cleanup);
            } finally {
                owned.remove(layer);
            }
        }
        layers.clear();
        if (failure != null) throw failure;
    }

    private static IllegalStateException collect(IllegalStateException first, String message, Throwable cause) {
        if (first == null) return new IllegalStateException(message, cause);
        if (first != cause) first.addSuppressed(cause);
        return first;
    }

    void removed(GuiVMImpl vm) {
        open.remove(vm);
    }

    @Override
    public boolean release(String key) {
        checkKey(key);
        // 层可能持有共享模块。可复用的工厂每次构造层时重新获取模块，不能跨释放周期缓存实例。
        if (building != 0 || !open.isEmpty()) return false;
        ModuleHandle<?> handle = modules.get(key);
        return handle != null && handle.release();
    }

    @Override
    public void saveOnRelease() {
        IllegalStateException failure = null;
        for (String key : modules.keySet()) {
            try {
                release(key);
            } catch (RuntimeException cleanup) {
                failure = collect(failure, "保存界面模块失败 " + key, cleanup);
            }
        }
        if (failure != null) throw failure;
    }

    @Override
    public void close() {
        RenderSystem.assertOnRenderThread();
        if (closed) return;
        if (building != 0) throw new IllegalStateException("构造界面期间无法关闭注册表");
        closed = true;
        IllegalStateException failure = null;
        for (GuiVMImpl vm : List.copyOf(open).reversed()) {
            try {
                vm.close();
            } catch (RuntimeException cleanup) {
                failure = collect(failure, "关闭界面失败 " + vm.id(), cleanup);
            }
        }
        try {
            saveOnRelease();
        } catch (RuntimeException cleanup) {
            if (failure == null) throw cleanup;
            failure.addSuppressed(cleanup);
        }
        if (failure != null) throw failure;
    }
}
