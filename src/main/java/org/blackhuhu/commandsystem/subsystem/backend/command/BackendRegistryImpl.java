package org.blackhuhu.commandsystem.subsystem.backend.command;

import net.minecraft.util.thread.BlockableEventLoop;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BackendRegistry;
import org.blackhuhu.commandsystem.api.backend.command.CommandSource;
import org.blackhuhu.commandsystem.api.backend.command.transport.CommandChannel;
import org.blackhuhu.commandsystem.api.backend.command.transport.CommandMessage;
import org.blackhuhu.commandsystem.api.backend.command.transport.CommandRoute;
import org.blackhuhu.commandsystem.subsystem.backend.build_config.BuildSession;
import org.blackhuhu.commandsystem.subsystem.backend.build_config.BuildTable;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.bridge.BridgeFrames;
import org.blackhuhu.commandsystem.subsystem.database.client.ClientDatabaseRegistryImpl;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.command_system.build_config.Build;
import org.blackhuhu.commandsystem.api.database.data_base_server.ServerDatabaseRegistry;
import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;
import org.blackhuhu.commandsystem.util.Side;

import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/** 一个逻辑端、一次运行时的后端模块表和指令森林。宿主按调用上下文提供来源端和数据库绑定。 */
public class BackendRegistryImpl implements BackendRegistry.Networked, CommandWatch {
    // 输入分词时跳过空词，空串可唯一表示参数分支。
    private static final String PARAMETER = "";
    private static final Pattern PLACEHOLDER = Pattern.compile("<([^<>:]+)(?::([^<>:]+))?>");

    private record Template(List<String> path, List<CommandInput.Parameter> parameters) {
        String canonical() {
            var tokens = new ArrayList<>(path);
            for (var p : parameters)
                tokens.set(p.index(), "<" + p.name() + (p.type().isEmpty() ? "" : ":" + p.type()) + ">");
            return String.join(" ", tokens);
        }

        static Template parse(String template) {
            if (template.isBlank()) throw new IllegalArgumentException("指令模板不能为空");
            String[] words = template.strip().split("\\p{javaWhitespace}+");
            var parameters = new ArrayList<CommandInput.Parameter>();
            var names = new HashSet<String>();
            for (int i = 0; i < words.length; i++) {
                String word = words[i];
                if (word.startsWith("[") && word.endsWith("]")) {
                    word = "<" + word.substring(1, word.length() - 1) + ":list>";
                } else if (word.startsWith("{") && word.endsWith("}")) {
                    word = "<" + word.substring(1, word.length() - 1) + ":object>";
                }
                if (!word.contains("<") && !word.contains(">")) continue;
                var match = PLACEHOLDER.matcher(word);
                if (!match.matches()) throw new IllegalArgumentException("无效占位符 " + word);
                String name = match.group(1);
                if (!names.add(name)) throw new IllegalArgumentException("重复参数 " + name);
                parameters.add(new CommandInput.Parameter(i, name, Objects.requireNonNullElse(match.group(2), "")));
                words[i] = PARAMETER;
            }
            return new Template(List.of(words), List.copyOf(parameters));
        }
    }

    private final class Node {
        final Map<String, Node> children = new HashMap<>();
        CommandTarget target;

        CommandTarget find(List<String> words, int index) {
            if (index == words.size()) {
                return target != null && target.matches(modules.get(target.moduleKey())) ? target : null;
            }
            Node literal = children.get(words.get(index));
            if (literal != null) {
                CommandTarget match = literal.find(words, index + 1);
                if (match != null) return match;
            }
            Node parameter = children.get(PARAMETER);
            return parameter == null ? null : parameter.find(words, index + 1);
        }
    }

    private final Map<String, ModuleHandle<?>> modules = new ConcurrentHashMap<>();
    // root 锁保护树和按模块键索引的有效终点。替换时只访问该键的终点，不遍历整片森林。
    private final Node root = new Node();
    private final Map<String, Set<Node>> moduleCommands = new HashMap<>();
    // 由 root 锁保护。关闭后仅保留弱键和空值，迟到的刷新不能重新匹配到其他指令。
    private final Map<DirtyMarkTransfer, CommandSubscription> subscriptions = new WeakHashMap<>();
    private volatile DataObject initData;
    final DataObjectCodec objects;
    private final Map<UUID, CommandLink> channels = new ConcurrentHashMap<>();
    private final Map<UUID, CommandLink> players = new ConcurrentHashMap<>();
    private volatile CommandLink clientLink;
    private volatile long routesVersion;
    final CommandResults results;
    final BridgeFrames frames = new BridgeFrames();
    private DatabaseRegistryImpl local;
    private BlockableEventLoop<?> clientThread;
    private volatile boolean failed;
    final Side side;
    private final Supplier<Side> source;
    private final Supplier<ServerDatabaseRegistry> database;

    public BackendRegistryImpl(DataObjectCodec objects, Supplier<Side> source, Supplier<ServerDatabaseRegistry> database) {
        this(Side.COMMON, objects, source, database);
    }

    public BackendRegistryImpl(Side side, DataObjectCodec objects, Supplier<Side> source,
                               Supplier<ServerDatabaseRegistry> database) {
        this.side = Objects.requireNonNull(side);
        this.objects = Objects.requireNonNull(objects);
        this.results = new CommandResults(objects);
        this.source = Objects.requireNonNull(source);
        this.database = Objects.requireNonNull(database);
    }

    /** 在 init 锁外按当前胜出句柄调度。无构建能力的模块仍保持懒加载。 */
    public CompletionStage<Void> build(BuildSession session, BuildTable table) {
        if (initData == null || failed) throw new IllegalStateException("后端尚未就绪");
        return session.update(side, table, List.copyOf(modules.values()), this::bind);
    }

    /** 客户端宿主在初始化时指定本端存储，不允许按业务参数选择实例。 */
    public void attachLocal(DatabaseRegistryImpl database, BlockableEventLoop<?> clientThread) {
        if (side != Side.CLIENT || local != null || initData != null)
            throw new IllegalStateException("只能在客户端初始化前绑定一次");
        local = Objects.requireNonNull(database);
        this.clientThread = Objects.requireNonNull(clientThread);
    }

    void storageFailure(Exception cause) {
        failed = true;
        results.failure(Code.INTERNAL, "指令存储", cause);
    }

    @Override
    public CommandChannel connect(CommandMessage.Open binding, CommandChannel.Peer peer) {
        if (initData == null || failed || side == Side.COMMON) throw new IllegalStateException("后端未就绪");
        if (!peer.active() || binding.generation() <= 0 || binding.accountEpoch() < 0 || binding.packVersion() < 0)
            throw new SecurityException("连接或绑定无效");
        UUID player = side == Side.SERVER ? peer.player().orElseThrow(SecurityException::new).getUUID() : null;
        var existing = outbound(player);
        if (existing != null) {
            if (existing.samePeer(peer)) {
                if (existing.binding().equals(binding)) return existing;
                if (binding.generation() <= existing.binding().generation()) throw new SecurityException("会话已过期");
            } else if (existing.live()) throw new SecurityException("原连接仍有效");
            existing.close();
        }
        var link = new CommandLink(this, binding, peer, player);
        if (channels.putIfAbsent(binding.sessionId(), link) != null) throw new SecurityException("会话编号冲突");
        if (side == Side.CLIENT) clientLink = link;
        else players.put(player, link);
        try {
            link.start();
            return link;
        } catch (RuntimeException failure) {
            link.close();
            throw failure;
        }
    }

    CommandLink channel(UUID session) { return channels.get(session); }

    CommandLink outbound(UUID player) {
        return side == Side.CLIENT ? clientLink : player == null ? null : players.get(player);
    }

    void disconnected(CommandLink link) {
        channels.remove(link.binding().sessionId(), link);
        if (clientLink == link) clientLink = null;
        if (link.playerId() != null) players.remove(link.playerId(), link);
    }

    void onMain(Runnable action) {
        if (clientThread == null || clientThread.isSameThread()) action.run();
        else clientThread.execute(action);
    }

    long routesVersion() { return routesVersion; }

    Map<UUID, CommandRoute> exports() {
        synchronized (root) {
            Map<UUID, CommandRoute> result = new HashMap<>();
            for (var nodes : moduleCommands.values()) for (var node : nodes) {
                var t = node.target;
                if (t.exportId() != null) result.put(t.exportId(), t.route());
            }
            return Map.copyOf(result);
        }
    }

    boolean accepts(CommandRoute route) {
        if (route.caller() != side) return false;
        synchronized (root) {
            var node = root;
            for (var segment : Template.parse(route.template()).path()) {
                node = node.children.get(segment);
                if (node == null) return false;
            }
            return node.target != null && node.target.proxy() && route.equals(node.target.route());
        }
    }

    boolean matches(CommandRoute route, String input) {
        List<String> words = new CommandInput(objects).split(input);
        synchronized (root) {
            var target = root.find(words, 0);
            return target != null && route.equals(target.route());
        }
    }

    CompletionStage<DataObject> forward(CommandFrameImpl frame, CommandRoute route, CommandSubscription watch) {
        var origin = frame.origin();
        if (origin.remote != null || frame.depth() != 0) return results.reject(Code.FORBIDDEN);
        if (side == Side.SERVER && (origin.kind() != CommandSource.Kind.PLAYER || origin.player.get() == null))
            return results.reject(Code.FORBIDDEN);
        var link = origin.outbound;
        if (link == null || !link.live() || link != outbound(origin.id())) return results.reject(Code.UNAVAILABLE);
        return link.forward(route, frame.input(), watch, origin);
    }

    CompletionStage<DataObject> inbound(CommandLink channel, RemoteCall remote, DirtyMarkTransfer dirty) {
        var call = remote.request;
        if (side == Side.SERVER) {
            if (!(this instanceof ServerBackend server)) return results.reject(Code.UNAVAILABLE);
            var player = channel.player();
            if (player == null) return results.reject(Code.FORBIDDEN);
            return server.executeRemote(server.player(player, Side.CLIENT), call, dirty);
        }
        return dispatchIssued(identify(Side.SERVER, null, null).remote(remote), call.input(), dirty);
    }

    @Override
    public synchronized void registerBackendMethod(String key, ModuleHandle<?> handle) {
        checkKey(key);
        Objects.requireNonNull(handle, "handle");
        if (initData != null) handle.init(initData);
        synchronized (root) {
            if (modules.put(key, handle) != null) {
                Set<Node> previous = moduleCommands.remove(key);
                if (previous != null) {
                    for (Node node : previous) node.target = node.target.disabled();
                    routesVersion++;
                }
            }
        }
        closeReplaced();
    }

    @Override
    public void registerCommand(String template, String moduleKey, MethodHandle method) {
        var parsed = Template.parse(template);
        install(parsed, CommandTarget.resolve(template, moduleKey, parsed.parameters(), method, side));
    }

    /** 只有从注解扫描胜出的方法可对外发布。 */
    public void registerDeclared(String template, String moduleKey, MethodHandle method) {
        var parsed = Template.parse(template);
        var target = CommandTarget.resolve(template, moduleKey, parsed.parameters(), method, side);
        if (target.caller() != null && target.caller() != side) {
            target = target.expose(new CommandRoute(moduleKey, parsed.canonical(), target.caller(), side, target.watchable()));
        }
        install(parsed, target);
    }

    public void registerProxy(CommandRoute route) {
        var parsed = Template.parse(route.template());
        var fixed = new CommandRoute(route.moduleKey(), parsed.canonical(), route.caller(), route.executor(), route.watchable());
        install(parsed, new CommandTarget(fixed.template(), fixed.moduleKey(), parsed.parameters(), null,
                fixed.caller(), fixed.watchable(), fixed, null));
    }

    private void install(Template parsed, CommandTarget target) {
        String moduleKey = target.moduleKey();
        checkKey(moduleKey);
        synchronized (root) {
            Node node = root;
            for (String word : parsed.path()) {
                node = node.children.computeIfAbsent(word, ignored -> new Node());
            }
            if (node.target != null && node.target.enabled()) {
                throw new IllegalArgumentException("指令路径冲突 " + target.template());
            }
            node.target = target;
            routesVersion++;
            moduleCommands.computeIfAbsent(moduleKey, ignored -> new HashSet<>()).add(node);
        }
        closeReplaced();
    }

    @Override
    public boolean unregisterCommand(String template) {
        Template parsed = Template.parse(template);
        synchronized (root) {
            Node node = root;
            for (String word : parsed.path()) {
                node = node.children.get(word);
                if (node == null) return false;
            }
            CommandTarget target = node.target;
            if (target == null || !target.enabled() || !target.parameters().equals(parsed.parameters())) return false;
            node.target = target.disabled();
            routesVersion++;
            Set<Node> commands = moduleCommands.get(target.moduleKey());
            commands.remove(node);
            if (commands.isEmpty()) moduleCommands.remove(target.moduleKey());
        }
        closeReplaced();
        return true;
    }

    @Override
    public synchronized void init(DataObject data) {
        Objects.requireNonNull(data, "data");
        modules.values().forEach(handle -> handle.init(data));
        initData = data;
    }

    @Override
    public CompletionStage<DataObject> execute(String input) {
        return execute(input, null);
    }

    @Override
    public CompletionStage<DataObject> execute(String input, DirtyMarkTransfer dirty) {
        if (clientThread != null && !clientThread.isSameThread()) {
            var binding = local.cache();
            var active = clientLink;
            return clientThread.submit(() -> binding == local.cache() && active == clientLink
                    ? execute(input, source, null, null, dirty) : results.reject(Code.UNAVAILABLE))
                    .thenCompose(receipt -> receipt);
        }
        return execute(input, source, null, null, dirty);
    }

    /** 只接受宿主为本次服务端调用捕获的权限视图，不从业务参数或默认会话推断账号。 */
    public CompletionStage<DataObject> executeForAccount(ServerDatabaseRegistry database, String input,
                                                         DirtyMarkTransfer dirty) {
        if (side != Side.SERVER || database == null) return results.reject(Code.FORBIDDEN);
        if (!valid(database)) {
            invalidateExisting(dirty);
            return results.reject(Code.FORBIDDEN);
        }
        return execute(input, () -> Side.SERVER, database, null, dirty).thenApply(reply -> {
            if (valid(database)) return reply;
            invalidateExisting(dirty);
            return results.error(Code.FORBIDDEN);
        });
    }

    static boolean valid(ServerDatabaseRegistry account) {
        try {
            return account.account() != null;
        } catch (SecurityException | IllegalStateException expired) {
            return false;
        }
    }

    /** 由客户端宿主绑定到单个 GuiVM。来源只跟随本次调用，不写入参数快照或共享模块。 */
    public CompletionStage<DataObject> executeFromGui(RenderContext context, String input) {
        return executeFromGui(context, input, null);
    }

    public CompletionStage<DataObject> executeFromGui(RenderContext context, String input, DirtyMarkTransfer dirty) {
        if (context == null || side == Side.SERVER) return results.reject(Code.FORBIDDEN);
        return execute(input, () -> Side.CLIENT, null, context, dirty);
    }

    private CompletionStage<DataObject> execute(String input, Supplier<Side> caller,
                                                ServerDatabaseRegistry binding, RenderContext context,
                                                DirtyMarkTransfer dirty) {
        try {
            if (context != null) {
                if (side == Side.COMMON && source.get() != Side.CLIENT) return results.reject(Code.FORBIDDEN);
                if (!context.isOpen()) {
                    closeFromGui(context);
                    return results.reject(Code.UNAVAILABLE);
                }
            }
            return dispatch(input, caller, binding, context, dirty, null, null);
        } catch (SecurityException denied) {
            invalidateExisting(dirty);
            return results.reject(Code.FORBIDDEN);
        } catch (RuntimeException failure) {
            invalidateExisting(dirty);
            return CompletableFuture.completedFuture(results.failure(Code.INTERNAL, "后端分发", failure));
        }
    }

    private CompletionStage<DataObject> dispatch(String input, Supplier<Side> caller,
                                                 ServerDatabaseRegistry binding, RenderContext context,
                                                 DirtyMarkTransfer dirty, CommandFrameImpl parent, CallOrigin issued) {
        if (initData == null || failed) return results.reject(Code.UNAVAILABLE);
        if (input == null || input.isBlank()) return results.reject(Code.SYNTAX);
        var parser = new CommandInput(objects);
        List<String> words;
        try {
            words = parser.split(input);
        } catch (IllegalArgumentException invalid) {
            return results.reject(Code.SYNTAX);
        }

        CommandTarget target;
        ModuleHandle<?> owner;
        synchronized (root) {
            target = root.find(words, 0);
            // 同时取出入口和所属句柄，避免换版后把旧方法绑定到新模块上。
            owner = target == null ? null : modules.get(target.moduleKey());
        }
        if (parent == null && issued != null && issued.remote != null) {
            var remote = issued.remote;
            if (!remote.canRun() || target == null || !remote.request.routeId().equals(target.exportId()))
                return results.reject(Code.COMMAND_DISABLED);
            if (dirty != null && !target.watchable()) return results.reject(Code.FORBIDDEN);
        }
        if (target == null) return results.reject(Code.UNKNOWN_COMMAND);
        if (!target.enabled()) return results.reject(Code.COMMAND_DISABLED);

        DataObject bound;
        try {
            bound = parser.bind(target.parameters(), words);
        } catch (IllegalArgumentException invalid) {
            return results.reject(Code.INVALID_ARGUMENT);
        }
        Side origin = caller.get();
        if (target.caller() != null && target.caller() != origin) {
            invalidateExisting(dirty);
            return results.reject(Code.FORBIDDEN);
        }
        if (context != null && target.needsDatabase()) return results.reject(Code.FORBIDDEN);
        var account = binding;
        if (issued == null && binding == null && (target.needsDatabase() || target.needsFrame() && side == Side.SERVER))
            account = Objects.requireNonNull(database.get(), "缺少服务端数据库绑定");
        if (target.needsDatabase() && account == null) return results.reject(Code.FORBIDDEN);
        CallOrigin identity = issued == null ? identify(origin, account, context) : issued;
        if (dirty == null) return invoke(identity, parent, input, target, owner, bound, null);

        CommandSubscription watch;
        synchronized (root) {
            if (target != root.find(words, 0)) return results.reject(Code.COMMAND_DISABLED);
            watch = subscriptions.get(dirty);
            if (watch != null) {
                if (watch.context != context || watch.caller != origin || (watch.database == null) != (account == null)) {
                    return results.reject(Code.FORBIDDEN);
                }
                if (watch.target != target || !watch.words.equals(words)) return results.reject(Code.COMMAND_DISABLED);
            } else {
                if (subscriptions.containsKey(dirty)) return results.reject(Code.COMMAND_DISABLED);
                if (target.watchable()) {
                    watch = new CommandSubscription(words, target, context, origin, account, dirty);
                    subscriptions.put(dirty, watch);
                }
            }
        }
        if (watch == null) {
            var receipt = invoke(identity, parent, input, target, owner, bound, null);
            return context == null ? receipt : receipt.thenApply(reply ->
                    context.isOpen() ? reply : results.error(Code.UNAVAILABLE));
        }
        return query(watch, owner, bound, account, identity, input);
    }

    private CompletionStage<DataObject> query(CommandSubscription watch, ModuleHandle<?> owner, DataObject args,
                                              ServerDatabaseRegistry account, CallOrigin identity, String input) {
        if (!watch.live() || account != null && !watch.database.account().get(ServerDatabaseRegistry.ACCOUNT_ID, UUID.class)
                .equals(account.account().get(ServerDatabaseRegistry.ACCOUNT_ID, UUID.class))) {
            watch.close();
            return results.reject(watch.context != null ? Code.UNAVAILABLE : Code.FORBIDDEN);
        }
        var pending = invoke(identity, null, input, watch.target, owner, args, watch);
        return watch.untilClosed(pending)
                .thenApply(reply -> {
                    if (reply == null || !watch.live()) return results.error(Code.UNAVAILABLE);
                    // 业务失败照常交付。已生效的订阅由调用方在消费回执后决定是否关闭。
                    if (Code.SUCCESS.name().equals(reply.getString("code"))) watch.activate();
                    return reply;
                });
    }

    private CallOrigin identify(Side origin, ServerDatabaseRegistry account, RenderContext gui) {
        if (account != null) {
            DataObject record = account.account();
            return new CallOrigin(this, origin, CommandSource.Kind.PLAYER,
                    record.get(ServerDatabaseRegistry.PLAYER_ID, UUID.class),
                    record.get(ServerDatabaseRegistry.ACCOUNT_ID, UUID.class),
                    account instanceof DatabaseRegistryImpl registry ? registry : null, account, gui,
                    null, () -> null, () -> valid(account));
        }
        var client = local instanceof ClientDatabaseRegistryImpl db ? db : null;
        var tag = client == null ? null : client.accountTag();
        return new CallOrigin(this, origin, CommandSource.Kind.LOCAL, null, tag == null ? null : tag.account(),
                local, null, gui, null, () -> null, () -> client == null || client.accountTag() == tag);
    }

    private CompletionStage<DataObject> invoke(CallOrigin identity, CommandFrameImpl parent, String input,
                                                CommandTarget target, ModuleHandle<?> owner, DataObject args,
                                                CommandSubscription subscription) {
        return new CommandFrameImpl(identity, parent, input, target, args).run(target, owner, subscription);
    }

    DataObject nested(CommandFrameImpl parent, String input) {
        var issuer = parent.origin();
        return dispatch(input, issuer::side, issuer.account, issuer.gui, null, parent, issuer).toCompletableFuture().join();
    }

    CompletionStage<DataObject> dispatchIssued(CallOrigin issuer, String input, DirtyMarkTransfer dirty) {
        if (issuer.host != this || !issuer.live()) return results.reject(Code.FORBIDDEN);
        return dispatch(input, issuer::side, issuer.account, issuer.gui, dirty, null, issuer);
    }

    @Override
    public boolean registered(DirtyMarkTransfer dirty) {
        CommandSubscription watch;
        synchronized (root) { watch = subscriptions.get(dirty); }
        return watch != null && watch.live();
    }

    @Override
    public boolean invalidated(DirtyMarkTransfer dirty) {
        CommandSubscription watch;
        synchronized (root) {
            watch = subscriptions.get(dirty);
            if (watch == null) return subscriptions.containsKey(dirty);
        }
        return !watch.live();
    }

    @Override
    public boolean watching(DirtyMarkTransfer dirty) {
        CommandSubscription watch;
        synchronized (root) { watch = subscriptions.get(dirty); }
        return watch != null && watch.watching();
    }

    @Override
    public void unwatch(DirtyMarkTransfer dirty) {
        if (dirty == null) return;
        // GUI 指令可能还在主线程队列中。提前退订也要阻止该标记随后建立新监听。
        CommandSubscription watch;
        synchronized (root) { watch = subscriptions.put(dirty, null); }
        if (watch != null) watch.close();
    }

    private void invalidateExisting(DirtyMarkTransfer dirty) {
        if (dirty == null) return;
        CommandSubscription watch;
        // 初次鉴权失败、普通写入等没有订阅。不能将它们的单次回执误判成注销后的迟到结果。
        synchronized (root) { watch = subscriptions.replace(dirty, null); }
        if (watch != null) watch.close();
    }

    @Override
    public void onClose(DirtyMarkTransfer dirty, Runnable callback) {
        Objects.requireNonNull(callback);
        CommandSubscription watch;
        synchronized (root) { watch = subscriptions.get(dirty); }
        if (watch == null || !watch.live()) CommandSubscription.notifyClosed(callback);
        else watch.onClose(callback);
    }

    /** 建号会关闭匿名期的数据句柄。让仍在监听的本地页面用新帧重新取值，单次指令不重放。 */
    public void refreshLocalPageWatches() {
        var localPages = new ArrayList<CommandSubscription>();
        synchronized (root) {
            for (var watch : subscriptions.values()) {
                if (watch != null && !watch.target.proxy() && watch.context instanceof RenderContext.Configured page
                        && page.scope() == Build.Scope.LOCAL) localPages.add(watch);
            }
        }
        localPages.forEach(CommandSubscription::refreshExpiredHandles);
    }

    public void closeFromGui(RenderContext context) {
        Objects.requireNonNull(context);
        closeMatching(watch -> watch.context == context);
    }

    private void closeReplaced() {
        // 新登记的固定路径也可能遮挡原来命中的参数分支。
        closeMatching(watch -> root.find(watch.words, 0) != watch.target);
    }

    private void closeMatching(Predicate<CommandSubscription> invalid) {
        var removed = new ArrayList<CommandSubscription>();
        synchronized (root) {
            for (var entry : subscriptions.entrySet()) {
                var watch = entry.getValue();
                if (watch != null && invalid.test(watch)) {
                    entry.setValue(null);
                    removed.add(watch);
                }
            }
        }
        removed.forEach(CommandSubscription::close);
    }

    @Override
    public boolean has(String key, Class<?> type, Class<?>... required) {
        return lookup(key, type, required) != null;
    }

    @Override
    public <T> Optional<T> get(String key, Class<T> type, Class<?>... required) {
        ModuleHandle<?> handle = lookup(key, type, required);
        if (handle == null) return Optional.empty();
        try {
            var module = handle.get();
            bind(module);
            return Optional.of(type.cast(module));
        } catch (IllegalStateException failure) {
            throw new IllegalStateException("后端模块加载失败 " + key, failure);
        }
    }

    void bind(Module module) {
        if (module instanceof BackendBinding binding) {
            binding.bind(side == Side.COMMON ? source.get() : side, this);
        }
    }

    private ModuleHandle<?> lookup(String key, Class<?> type, Class<?>[] required) {
        checkKey(key);
        ModuleHandle<?> handle = modules.get(key);
        boolean matches = matches(handle, type);
        for (Class<?> extra : required) matches &= matches(handle, extra);
        return matches ? handle : null;
    }

    private static boolean matches(ModuleHandle<?> handle, Class<?> type) {
        if (!type.isInterface()) throw new IllegalArgumentException("查询类型必须为接口 " + type);
        return handle != null && type.isAssignableFrom(handle.type());
    }

    private static void checkKey(String key) {
        if (key.isBlank()) throw new IllegalArgumentException("后端模块键不能为空");
    }

    @Override
    public void saveOnRelease() {
        for (var channel : List.copyOf(channels.values())) channel.close();
        closeMatching(watch -> true);
        modules.keySet().forEach(this::release);
    }

    @Override
    public boolean release(String key) {
        checkKey(key);
        ModuleHandle<?> handle = modules.get(key);
        if (handle == null || !handle.release()) return false;
        closeMatching(watch -> watch.target.moduleKey().equals(key));
        return true;
    }
}
