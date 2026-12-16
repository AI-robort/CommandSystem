package org.blackhuhu.commandsystem.subsystem.gui_vm;

import com.mojang.blaze3d.systems.RenderSystem;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BackendRegistry;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.cache.RenderCache;
import org.blackhuhu.commandsystem.api.database.command_system.build_config.Build;
import org.blackhuhu.commandsystem.api.gui_vm.*;
import org.blackhuhu.commandsystem.api.gui_vm.config.GuiConfig;
import org.blackhuhu.commandsystem.subsystem.gui_vm.html.tree.HtmlPageImpl;
import org.blackhuhu.commandsystem.subsystem.gui_vm.html.tree.HtmlDocuments;
import org.blackhuhu.commandsystem.subsystem.gui_vm.input.KeyBindings;
import org.blackhuhu.commandsystem.util.data_object.DataObjectContents;

import java.util.*;
import java.util.concurrent.*;

/** 每个 Screen 独占一份发布状态；候选层只能看自己的配置，不能调用业务指令。 */
final class ConfiguredVM extends GuiVMImpl implements GuiVM.Configured {
    private record Binding(LayerContext context, RenderLayer layer, DataObject data) {}
    private record Pending(RenderCache.Snapshot<GuiConfig> snapshot, Map<String,Binding> next,
                           List<Binding> added, KeyBindings keys, CompletableFuture<Void> ready) {}
    private final Build.Scope scope;
    private final String key;
    private final DataObject initial;
    private final CompletableFuture<Void> first = new CompletableFuture<>();
    private final DirtyMarkTransfer dirty = new DirtyMarkTransfer();
    private volatile Map<String,Binding> published = Map.of();
    private volatile RenderCache.Snapshot<GuiConfig> config;
    private volatile Throwable error;
    private RenderCache<GuiConfig> source;
    private CompletableFuture<RenderCache.Snapshot<GuiConfig>> loading;
    private Pending pending;
    private long generation = -1;

    ConfiguredVM(GuiRegistryImpl owner, RenderContextImpl root, Build.Scope scope, String key,
                 DataObject initial, KeyBindings empty) {
        super(owner, root, new ArrayList<>(), empty);
        this.scope = scope;
        this.key = key;
        this.initial = initial;
        root.open(Set.of());
    }

    @SuppressWarnings("unchecked")
    void start(BackendRegistry backend) {
        try {
            RenderCache.Provider<GuiConfig> provider = backend.get(GuiConfig.KEY, RenderCache.Provider.class).orElseThrow();
            source = provider.open(scope,key,dirty);
            tick();
        } catch (RuntimeException failed) { fail(failed); }
    }

    @Override public String entryKey() { return key; }
    @Override public Build.Scope scope() { return scope; }
    @Override public String entryPath() {
        var current = config;
        if (current == null) throw new IllegalStateException("入口尚未发布");
        return current.path();
    }
    @Override public CompletionStage<Void> ready() { return first.minimalCompletionStage(); }
    @Override public Optional<GuiConfig> configuration() {
        return Optional.ofNullable(config).map(RenderCache.Snapshot::data);
    }
    @Override public Optional<Throwable> lastError() { return Optional.ofNullable(error); }

    final class LayerContext extends RenderContextImpl implements RenderContext.Configured {
        private volatile RenderCache.Snapshot<GuiConfig> version;
        private final Set<String> used = new HashSet<>();
        private volatile boolean preparingHtml;

        @Override public CompletionStage<DataObject> execute(String input, DirtyMarkTransfer dirty) {
            if (preparingHtml) return CompletableFuture.failedFuture(new IllegalStateException("候选页面不能执行指令"));
            return super.execute(input, dirty);
        }
        LayerContext(RenderCache.Snapshot<GuiConfig> version) {
            super(ConfiguredVM.this.context);
            this.version = version;
        }
        @Override public String entryKey() { return key; }
        @Override public Build.Scope scope() { return scope; }
        @Override public String entryPath() { return version.path(); }
        @Override public DataObject initial() { return initial; }
        RenderContext lookup(String layer) {
            if (preparingHtml) return hasLayer(layer) ? this : null;
            Binding target = published.get(layer);
            return isOpen() && target != null ? target.context : null;
        }
        @Override public <T> T imported(String alias, Class<T> type) {
            var asset = version.data().imports().get(alias);
            if (asset == null || !type.isInstance(asset.data()))
                throw new IllegalArgumentException("没有对应类型的导入 " + alias);
            used.add(alias);
            return type.cast(asset.data());
        }
        boolean reusable(RenderCache.Snapshot<GuiConfig> next, RenderLayer layer) {
            if (!version.path().equals(next.path())) return false;
            for (String alias : used) {
                var before = version.data().imports().get(alias);
                var after = next.data().imports().get(alias);
                if (after == null || !before.path().equals(after.path())) return false;
                if (layer instanceof HtmlPageImpl && after instanceof HtmlDocuments.Asset) continue;
                if (before.data() != after.data()) return false;
            }
            return true;
        }
    }

    void tick() {
        if (source == null || !context.isOpen()) return;
        try {
            long now = DirtyMarkTransfer.Link.generation(dirty);
            if (generation != now) {
                abandon();
                generation = now;
                loading = source.read().toCompletableFuture();
            }
            if (loading != null && loading.isDone()) {
                var completed = loading;
                loading = null;
                stage(completed.join());
            }
            if (pending == null || !pending.ready.isDone()) return;
            pending.ready.join();
            var ready = pending;
            if (!source.markCleanIfCurrent(ready.snapshot)) {
                abandon();
                generation = -1;
                return;
            }
            pending = null;
            publish(ready);
        } catch (org.blackhuhu.commandsystem.subsystem.database.cache.RenderProducts.Revoked expired) {
            close();
        } catch (CancellationException stale) {
            abandon();
            generation = -1;
        } catch (RuntimeException failed) {
            abandon();
            if (failed.getCause() instanceof CancellationException) generation = -1;
            else fail(failed);
        }
    }

    private void stage(RenderCache.Snapshot<GuiConfig> snapshot) {
        var added = new ArrayList<Binding>();
        try {
            var data = snapshot.data();
            var table = config != null && DataObjectContents.same(config.data().keybindings(),data.keybindings())
                    ? null : KeyBindings.from(DataObjectContents.codecOf(initial).orElseThrow().builder().put(GuiVM.KEYBINDINGS,data.keybindings()).build());
            var ordered = new ArrayList<>(data.layers());
            var index = owner.renderLayers();
            var seen = new HashSet<String>();
            for (var l : ordered) {
                if (!index.containsKey(l.key()) || !seen.add(l.key())) throw new IllegalArgumentException("未知或重复层 " + l.key());
            }
            ordered.sort(Comparator.comparingInt(l -> index.get(l.key()).order()));
            var next = new LinkedHashMap<String,Binding>();
            var waits = new ArrayList<CompletableFuture<Void>>();
            for (var declaration : ordered) {
                var name = declaration.key();
                var old = published.get(name);
                if (old != null && DataObjectContents.same(old.data, declaration.data())
                        && old.context.reusable(snapshot,old.layer)) {
                    next.put(name,old);
                } else {
                    var view = new LayerContext(snapshot);
                    var layer = owner.createLayer(name, view, declaration.data());
                    var binding = new Binding(view, layer, declaration.data());
                    added.add(binding);
                    next.put(name,binding);
                    if (layer instanceof HtmlPageImpl html) {
                        // 候选只绑定自己的页面记录，首棵树可在屏幕尚未挂接时完成排布。
                        view.preparingHtml = true;
                        view.open(Set.of(name));
                        html.prepared(htmlAsset(snapshot, binding));
                    }
                    if (layer instanceof RenderLayer.Preparing preparing) waits.add(preparing.ready().toCompletableFuture());
                }
            }
            pending = new Pending(snapshot, Collections.unmodifiableMap(next), added, table,
                    CompletableFuture.allOf(waits.toArray(CompletableFuture[]::new)));
        } catch (RuntimeException | Error failure) {
            source.discard(snapshot);
            retire(added, failure);
            throw failure;
        }
    }

    private static HtmlDocuments.Asset htmlAsset(RenderCache.Snapshot<GuiConfig> snapshot, Binding binding) {
        var alias = binding.data.getString("page");
        if (snapshot.data().imports().get(alias) instanceof HtmlDocuments.Asset asset) return asset;
        throw new IllegalArgumentException("HTML 层的 page 必须引用已编译的页面 " + alias);
    }

    private void publish(Pending value) {
        var retired = new ArrayList<Binding>();
        published.forEach((name,old) -> {
            if (value.next.get(name) != old) retired.add(old);
        });
        var target = value.next.values().stream().map(Binding::layer).filter(RenderLayer::isActive)
                .reduce((a,b) -> b).orElse(null);
        if (value.keys != null) keys.rebind(value.keys);
        else if (target != inputTarget()) keys.cancel();
        if (!context.isOpen()) { retire(value.added, null); return; }
        published = value.next;
        config = value.snapshot;
        layers.clear();
        for (var b : published.values()) {
            b.context.version = config;
            b.context.open(published.keySet());
            b.context.preparingHtml = false;
            if (b.layer instanceof HtmlPageImpl html) html.prepared(htmlAsset(config, b));
            layers.add(b.layer);
        }
        context.open(published.keySet());
        retire(retired, null);
        error = null;
        first.complete(null);
    }

    private void abandon() {
        if (pending == null) return;
        var next = pending;
        pending = null;
        source.discard(next.snapshot);
        retire(next.added, null);
    }

    private void retire(List<Binding> old, Throwable cause) {
        var layers = new ArrayList<RenderLayer>();
        for (var binding : old) {
            binding.context.invalidate();
            layers.add(binding.layer);
        }
        try { owner.closeLayers(layers,cause); }
        catch (RuntimeException cleanup) { com.mojang.logging.LogUtils.getLogger().warn("释放渲染层失败",cleanup); }
    }

    private void fail(Throwable failure) {
        if (failure instanceof CompletionException && failure.getCause() != null) failure = failure.getCause();
        error = new IllegalStateException("装配界面失败 " + scope + "/" + key, failure);
        first.completeExceptionally(error);
        com.mojang.logging.LogUtils.getLogger().warn("装配界面失败 {}", key, failure);
    }

    @Override public void close() {
        RenderSystem.assertOnRenderThread();
        if (!context.isOpen()) return;
        abandon();
        for (var binding : published.values()) binding.context.invalidate();
        try { super.close(); }
        finally {
            published = Map.of();
            config = null;
            if (source != null) source.close();
            first.cancel(false);
        }
    }
}
