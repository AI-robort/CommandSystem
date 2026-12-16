package org.blackhuhu.commandsystem.auto_register.html;

import net.minecraft.client.Minecraft;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BackendMethod;
import org.blackhuhu.commandsystem.api.backend.BuildModule;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.database.cache.RenderCache;
import org.blackhuhu.commandsystem.api.database.command_system.build_config.*;
import org.blackhuhu.commandsystem.api.gui_vm.config.GuiConfig;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.sub_system.file_web.*;
import org.blackhuhu.commandsystem.api.sub_system.html.HtmlRegistry;
import org.blackhuhu.commandsystem.api.sub_system.html.file.ParsedFile;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.network.database.DatabaseNetwork;
import org.blackhuhu.commandsystem.subsystem.backend.build_config.BuildSession;
import org.blackhuhu.commandsystem.subsystem.database.cache.RenderProducts;
import org.blackhuhu.commandsystem.subsystem.gui_vm.html.HtmlModule;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.util.data_object.DataObjectContents;
import org.blackhuhu.commandsystem.util.infrastructure.ProducerStamp;

import java.util.*;
import java.util.concurrent.*;

/** GUI 后端选择配置，文件网负责依赖，渲染层只取得已经编译的内容。 */
@Version("1.0.0")
@BackendMethod(key = GuiConfig.KEY, side = Side.CLIENT)
@RegisterBuild(key = GuiConfig.KEY, side = Side.CLIENT, required = true, requiredEntry = "drone", suffix = "json", imports = true)
public final class GuiBuild implements BuildModule, RenderCache.Provider<GuiConfig> {
    private record Config(Map<String,RenderCache.Snapshot<?>> imports, List<Layer> layers,
                          DataObject keybindings) implements GuiConfig {}
    private record Asset(String path, Object data) implements RenderCache.Snapshot<Object> {
        @Override public Object data() { return data instanceof byte[] bytes ? bytes.clone() : data; }
    }
    private final RenderProducts<GuiConfig> products = new RenderProducts<>();
    private final Map<Build.Scope,Map<String,Page>> sources = new EnumMap<>(Build.Scope.class);
    private DataObject empty;

    @Override public void init(DataObject initial) {
        empty = DataObjectContents.readOnly(DataObjectContents.codecOf(initial).orElseThrow().builder().build());
    }

    @Override public CompletionStage<Void> build(Build build, Cache cache) {
        Build.Scope scope = build.scope();
        var owner = BuildSession.owner(build);
        var web = owner.database().get(FileWeb.KEY, FileWebReader.class).orElseThrow();
        var html = (HtmlModule) DatabaseNetwork.ClientEvents.gui().get(HtmlRegistry.KEY, HtmlRegistry.class).orElseThrow();
        var pages = sources.computeIfAbsent(scope, ignored -> {
            var map = new HashMap<String,Page>();
            owner.onClose(() -> sources.remove(scope, map));
            return map;
        });
        products.bind(scope, owner);
        var names = build.read(GuiConfig.KEY).map(data -> data.values().keySet()).orElse(Set.of());
        for (String removed : List.copyOf(pages.keySet())) {
            if (names.contains(removed)) continue;
            pages.remove(removed);
            products.remove(scope, removed);
        }
        var work = new ArrayList<CompletableFuture<?>>();
        for (String name : names) {
            var entry = build.read(GuiConfig.KEY, name).orElseThrow();
            var old = pages.get(name);
            if (old != null && entry.path().equals(old.entry.path())
                    && DataObjectContents.same(old.entry.params(), entry.params())) continue;
            var page = new Page(scope, name, owner, cache, web, html, entry);
            pages.put(name, page);
            work.add(page.prepare());
        }
        return CompletableFuture.allOf(work.toArray(CompletableFuture[]::new));
    }

    @Override public RenderCache<GuiConfig> open(Build.Scope scope, String key, DirtyMarkTransfer dirty) {
        return products.open(scope, key, dirty);
    }

    private final class Page {
        final Build.Scope scope;
        final String key;
        final BuildSession owner;
        final Cache cache;
        final FileWebReader web;
        final HtmlModule html;
        final BuildEntry entry;
        volatile Job active;

        Page(Build.Scope scope, String key, BuildSession owner, Cache cache, FileWebReader web,
             HtmlModule html, BuildEntry entry) {
            this.scope = scope;
            this.key = key;
            this.owner = owner;
            this.cache = cache;
            this.web = web;
            this.html = html;
            this.entry = entry;
        }

        CompletableFuture<GuiConfig> prepare() {
            var job = new Job();
            active = job;
            var work = job.start();
            products.prepare(scope, key, entry.path(), work, job::current, job::release);
            work.whenComplete((config,error) -> {
                if (error != null) CompletableFuture.delayedExecutor(2, TimeUnit.SECONDS).execute(job::update);
            });
            return work;
        }

        private final class Job implements Cache.Source<ImportWebNode.Snapshot<JsonFile>> {
            private final DirtyMarkTransfer dirty = new DirtyMarkTransfer(this::update);
            private final ProducerStamp version = new ProducerStamp();
            private volatile WebNode<JsonFile> root;

            boolean current() { return owner.live() && active == this && !dirty.isDirty(); }

            void update() {
                Minecraft.getInstance().tell(() -> {
                    if (owner.live() && active == this && sources.getOrDefault(scope, Map.of()).get(key) == Page.this)
                        prepare();
                });
            }

            CompletableFuture<GuiConfig> start() {
                version.now();
                return cache.bake(this, this::compile).thenApply(value -> {
                    if (!owner.live() || !owner.database().markCleanIfCurrent(dirty)) throw new CancellationException();
                    return value;
                }).toCompletableFuture();
            }
            @Override public Stamp stamp() {
                if (!owner.live() || active != this) throw new CancellationException();
                return version;
            }
            @Override public CompletionStage<ImportWebNode.Snapshot<JsonFile>> load(Stamp expected) {
                return web.retainRoot(entry.path(), JsonFile.class, dirty).thenApply(node -> {
                    root = node;
                    return ((ImportWebNode<JsonFile>) node).read(dirty);
                });
            }

            private GuiConfig compile(ImportWebNode.Snapshot<JsonFile> source) {
                var json = source.data();
                var imports = new LinkedHashMap<String,RenderCache.Snapshot<?>>();
                json.imports().forEach((alias,path) -> {
                    var node = Objects.requireNonNull(source.children().get(path), "缺少依赖 " + alias);
                    var raw = node.read(dirty).data();
                    imports.put(alias, raw instanceof ParsedFile ? html.documents.prepare(html, node, dirty)
                            : new Asset(node.path(), raw));
                });
                var config = json.data();
                var codec = DataObjectContents.codecOf(config).orElseThrow();
                var layers = new ArrayList<GuiConfig.Layer>();
                var seen = new HashSet<String>();
                for (var raw : config.getList("layers")) {
                    var layer = codec.registry().toJava(raw, DataObject.class);
                    String id = layer.getString("key");
                    if (id.isBlank() || !seen.add(id)) throw new IllegalArgumentException("无效或重复的层 " + id);
                    var data = layer.values().containsKey("data") ? layer.getObject("data") : empty;
                    layers.add(new GuiConfig.Layer(id, DataObjectContents.readOnly(data)));
                }
                var keys = config.values().containsKey("keybindings") ? config.getObject("keybindings") : empty;
                return new Config(Collections.unmodifiableMap(imports), List.copyOf(layers), DataObjectContents.readOnly(keys));
            }

            void release() {
                var file = root;
                if (file != null) {
                    try { web.releaseRoot(file, dirty); }
                    catch (SecurityException | IllegalStateException expired) { /* 已撤销的根自动释放 */ }
                }
            }
        }
    }

    @Override public void saveOnRelease() { sources.clear(); products.close(); }
    @Override public boolean has(String key, Class<?> type, Class<?>... also) { return false; }
    @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... also) { return Optional.empty(); }
    @Override public boolean release(String key) { return false; }
}
