package org.blackhuhu.commandsystem.subsystem.backend.command;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BackendRegistry;
import org.blackhuhu.commandsystem.api.backend.lua.LuaKernel;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.data_base_server.ServerDatabaseRegistry;
import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;
import org.blackhuhu.commandsystem.subsystem.backend.lua.LuaKernelImpl;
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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/** 一个逻辑端、一次运行时的后端模块表和指令森林。宿主按调用上下文提供来源端和数据库绑定。 */
public final class BackendRegistryImpl implements BackendRegistry {
    // 输入分词时跳过空词，空串可唯一表示参数分支。
    private static final String PARAMETER = "";
    private static final Pattern PLACEHOLDER = Pattern.compile("<([^<>:]+)(?::([^<>:]+))?>");

    private record Template(List<String> path, List<CommandInput.Parameter> parameters) {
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
    private volatile DataObject initData;
    private final DataObjectCodec objects;
    private final CommandResults results;
    private final Side side;
    private volatile ModuleHandle<?> boundKernel;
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

    @Override
    public synchronized void registerBackendMethod(String key, ModuleHandle<?> handle) {
        checkKey(key);
        Objects.requireNonNull(handle, "handle");
        if (initData != null) handle.init(initData);
        synchronized (root) {
            if (modules.put(key, handle) == null) return;
            Set<Node> previous = moduleCommands.remove(key);
            if (previous != null) {
                for (Node node : previous) node.target = node.target.disabled();
            }
        }
    }

    @Override
    public void registerCommand(String template, String moduleKey, MethodHandle method) {
        checkKey(moduleKey);
        Template parsed = Template.parse(template);
        var target = CommandTarget.resolve(moduleKey, parsed.parameters(), method, side);
        synchronized (root) {
            Node node = root;
            for (String word : parsed.path()) {
                node = node.children.computeIfAbsent(word, ignored -> new Node());
            }
            if (node.target != null && node.target.enabled()) {
                throw new IllegalArgumentException("指令路径冲突 " + template);
            }
            node.target = target;
            moduleCommands.computeIfAbsent(moduleKey, ignored -> new HashSet<>()).add(node);
        }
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
            Set<Node> commands = moduleCommands.get(target.moduleKey());
            commands.remove(node);
            if (commands.isEmpty()) moduleCommands.remove(target.moduleKey());
            return true;
        }
    }

    @Override
    public synchronized void init(DataObject data) {
        Objects.requireNonNull(data, "data");
        modules.values().forEach(handle -> handle.init(data));
        initData = data;
    }

    @Override
    public CompletionStage<DataObject> execute(String input) {
        return execute(input, source, database, null);
    }

    /** 由客户端宿主绑定到单个 GuiVM。来源只跟随本次调用，不写入参数快照或共享模块。 */
    public CompletionStage<DataObject> executeFromGui(RenderContext context, String input) {
        if (context == null || side == Side.SERVER) return results.reject(Code.FORBIDDEN);
        return executeClient(input, context);
    }

    private CompletionStage<DataObject> executeClient(String input, RenderContext context) {
        return execute(input, () -> Side.CLIENT, () -> {
            throw new SecurityException("客户端不能注入服务端数据库");
        }, context);
    }

    /** 核心按端共享。每次从当前帧取得受限账号入口，不能借用其他调用的绑定或回退到主表。 */
    private CompletionStage<DataObject> executeLua(Side local, DatabaseRegistry scope, String input) {
        if (local == Side.SERVER) {
            if (!(scope instanceof ServerDatabaseRegistry bound)) return results.reject(Code.FORBIDDEN);
            try {
                bound.account();
            } catch (SecurityException denied) {
                return results.reject(Code.FORBIDDEN);
            }
            return execute(input, () -> local, () -> bound, null);
        }
        if (scope == null || scope instanceof ServerDatabaseRegistry) return results.reject(Code.FORBIDDEN);
        return executeClient(input, null);
    }

    private CompletionStage<DataObject> execute(String input, Supplier<Side> caller,
                                                Supplier<ServerDatabaseRegistry> binding, RenderContext context) {
        try {
            if (context != null) {
                if (side == Side.COMMON && source.get() != Side.CLIENT) return results.reject(Code.FORBIDDEN);
                if (!context.isOpen()) return results.reject(Code.UNAVAILABLE);
            }
            return dispatch(input, caller, binding, context);
        } catch (SecurityException denied) {
            return results.reject(Code.FORBIDDEN);
        } catch (RuntimeException failure) {
            return CompletableFuture.completedFuture(results.failure(Code.INTERNAL, "后端分发", failure));
        }
    }

    private CompletionStage<DataObject> dispatch(String input, Supplier<Side> caller,
                                                 Supplier<ServerDatabaseRegistry> binding, RenderContext context) {
        if (initData == null) return results.reject(Code.UNAVAILABLE);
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
        if (target == null) return results.reject(Code.UNKNOWN_COMMAND);
        if (!target.enabled()) return results.reject(Code.COMMAND_DISABLED);

        DataObject bound;
        try {
            bound = parser.bind(target.parameters(), words);
        } catch (IllegalArgumentException invalid) {
            return results.reject(Code.INVALID_ARGUMENT);
        }
        return target.invoke(owner, bound, caller, binding, context, results);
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
            if (handle.type() == LuaKernelImpl.class) {
                synchronized (handle) {
                    var kernel = (LuaKernelImpl) handle.get();
                    if (boundKernel == handle) return Optional.of(type.cast(kernel));
                    try {
                        Side local = side == Side.COMMON ? source.get() : side;
                        kernel.bind(local, objects, (scope, input) -> executeLua(local, scope, input));
                        boundKernel = handle;
                        return Optional.of(type.cast(kernel));
                    } catch (RuntimeException failure) {
                        handle.release();
                        throw new IllegalStateException("Lua 核心装配失败", failure);
                    }
                }
            }
            return Optional.of(type.cast(handle.get()));
        } catch (IllegalStateException failure) {
            throw new IllegalStateException("后端模块加载失败 " + key, failure);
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
        modules.keySet().forEach(this::release);
    }

    @Override
    public boolean release(String key) {
        checkKey(key);
        ModuleHandle<?> handle = modules.get(key);
        // 数据库和既有代码页在整个运行期持有该核心，由本端关闭流程统一停止执行器。
        if (handle != null && (handle == boundKernel
                || LuaKernel.KEY.equals(key) && LuaKernel.class.isAssignableFrom(handle.type()))) return false;
        return handle != null && handle.release();
    }
}
