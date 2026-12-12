package org.blackhuhu.commandsystem.subsystem.backend.lua;

import net.neoforged.fml.LogicalSide;
import net.neoforged.neoforge.common.util.LogicalSidedProvider;
import org.blackhuhu.commandsystem.api.AutoRegistry;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.lua.LuaCallable.RunThread;
import org.blackhuhu.commandsystem.api.backend.lua.LuaFunctionRegistry;
import org.blackhuhu.commandsystem.api.backend.lua.LuaKernel;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.data.codec.DataCodecRegistry;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaRef;
import org.blackhuhu.commandsystem.register_list.LuaApiHostRegister;
import org.blackhuhu.commandsystem.util.Side;
import org.squiddev.cobalt.LuaValue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.regex.Pattern;

/** 每个核心持有自己的宿主实例。用不可变表一次替换整批绑定，已经发出的调用保持原入口。 */
public final class LuaFunctionRegistryImpl implements LuaFunctionRegistry {
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z_0-9]*");
    private static final Set<String> KEYWORDS = Set.of("and", "break", "do", "else", "elseif", "end",
            "false", "for", "function", "goto", "if", "in", "local", "nil", "not", "or", "repeat",
            "return", "then", "true", "until", "while");
    private static final Set<String> RESERVED = Set.of("_G", "_ENV", "_VERSION", "assert", "error", "ipairs",
            "next", "pairs", "pcall", "select", "tonumber", "tostring", "type", "unpack", "xpcall",
            "rawequal", "rawget", "rawset", "rawlen", "setmetatable", "getmetatable", "string", "math",
            "table", "utf8", "coroutine", "package", "debug", "io", "os", "require", "load", "loadfile",
            "dofile", "loadstring", "getfenv", "setfenv", "collectgarbage", "print", "import");

    private record Binding(RunThread thread, Handler handler, boolean manual) {}

    /** 只有明确保证同步完成且无外部业务副作用的本地观察方法可在共享段中执行。 */
    private interface SerialSafe extends Handler {}

    static Handler serialSafe(Handler handler) {
        return (SerialSafe) handler::invoke;
    }

    private final LuaKernel kernel;
    private final DataCodecRegistry<LuaValue> codecs;
    private final Executor minecraft;
    private volatile Map<String, Map<String, Binding>> bindings = Map.of();
    private boolean assembling;
    private boolean automatic;

    public LuaFunctionRegistryImpl(LuaKernel kernel, DataCodecRegistry<LuaValue> codecs) {
        this(kernel, codecs, task -> LogicalSidedProvider.WORKQUEUE.get(
                kernel.side() == Side.CLIENT ? LogicalSide.CLIENT : LogicalSide.SERVER).execute(task));
    }

    LuaFunctionRegistryImpl(LuaKernel kernel, DataCodecRegistry<LuaValue> codecs, Executor minecraft) {
        this.kernel = Objects.requireNonNull(kernel);
        this.codecs = Objects.requireNonNull(codecs);
        this.minecraft = Objects.requireNonNull(minecraft);
    }

    /** 游戏中使用扫描结果，独立 JVM 复用同一条装配路径。 */
    public void reload() {
        reload(AutoRegistry.isReady() ? LuaApiHostRegister.INSTANCE : LuaApiHostRegister.builtins());
    }

    synchronized void reload(LuaApiHostRegister bridge) {
        if (assembling) throw new IllegalStateException("正在装配 Lua 宿主");
        assembling = true;
        try {
            var staged = new LuaFunctionRegistryImpl(kernel, codecs, minecraft);
            bindings.forEach((prefix, group) -> group.forEach((name, binding) -> {
                if (binding.manual()) staged.put(prefix, name, binding);
            }));
            staged.automatic = true;
            bridge.install(kernel, codecs, staged);
            bindings = staged.bindings;
        } finally {
            assembling = false;
        }
    }

    @Override
    public synchronized void register(String prefix, String name, Side side, RunThread thread, Handler handler) {
        if (assembling) throw new IllegalStateException("正在装配 Lua 宿主");
        if (side == null || side != Side.COMMON && side != kernel.side()) {
            throw new IllegalArgumentException("未配置该执行端的 Lua 转发 " + side);
        }
        put(prefix, name, new Binding(Objects.requireNonNull(thread), Objects.requireNonNull(handler), !automatic));
    }

    private void put(String prefix, String name, Binding binding) {
        if (!identifier(prefix) || RESERVED.contains(prefix) || !identifier(name)) {
            throw new IllegalArgumentException("无效或保留的 Lua 方法名 " + prefix + "." + name);
        }
        var group = new HashMap<>(bindings.getOrDefault(prefix, Map.of()));
        if (group.putIfAbsent(name, binding) != null) {
            throw new IllegalArgumentException("重复的 Lua 入口 " + prefix + "." + name);
        }
        publish(prefix, group);
    }

    private static boolean identifier(String name) {
        return name != null && IDENTIFIER.matcher(name).matches() && !KEYWORDS.contains(name);
    }

    @Override
    public synchronized boolean unregister(String prefix, String name) {
        if (assembling) throw new IllegalStateException("正在装配 Lua 宿主");
        var existing = bindings.get(prefix);
        if (existing == null || !existing.containsKey(name)) return false;
        var group = new HashMap<>(existing);
        group.remove(name);
        publish(prefix, group);
        return true;
    }

    private void publish(String prefix, Map<String, Binding> group) {
        var next = new HashMap<>(bindings);
        if (group.isEmpty()) next.remove(prefix);
        else next.put(prefix, Map.copyOf(group));
        bindings = Map.copyOf(next);
    }

    Set<String> prefixes() {
        return bindings.keySet();
    }

    @Override
    public Set<String> byPrefix(String prefix) {
        return bindings.getOrDefault(prefix, Map.of()).keySet();
    }

    /** 每次按路径重新查询，脚本保存的旧函数也必须经过这里。 */
    CompletionStage<List<DataValue>> invoke(String prefix, String name, Context context, List<DataValue> args) {
        return invoke(prefix, name, context, args, false);
    }

    CompletionStage<List<DataValue>> invoke(String prefix, String name, Context context, List<DataValue> args,
                                            boolean serial) {
        Binding binding = bindings.getOrDefault(prefix, Map.of()).get(name);
        if (binding == null) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Lua 入口未登记 " + prefix + "." + name));
        }
        // 查到同一个绑定后再做预检，不能先调用再根据 Future 的完成速度决定是否放行。
        if (serial && (binding.thread() != RunThread.LUA || !(binding.handler() instanceof SerialSafe))) {
            return CompletableFuture.failedFuture(new IllegalStateException("共享操作中不能调用该宿主 " + prefix + "." + name));
        }
        try {
            var arguments = List.copyOf(args);
            if (binding.thread() == RunThread.LUA) {
                return binding.handler().invoke(context, arguments).thenApply(List::copyOf);
            }
            var main = new MainContext(context);
            return CompletableFuture.completedFuture(main)
                    .thenComposeAsync(call -> binding.handler().invoke(call, arguments), minecraft)
                    .thenApply(List::copyOf);
        } catch (RuntimeException error) {
            return CompletableFuture.failedFuture(error);
        }
    }

    /** 主线程只取得调用身份和授权入口，不能通过 Ref 访问运行帧。 */
    private record MainContext(Context origin) implements Context {
        @Override public Side source() { return origin.source(); }
        @Override public UUID callId() { return origin.callId(); }
        @Override public Optional<LuaRef> ref() { return Optional.empty(); }
        @Override public DatabaseRegistry database() { return origin.database(); }
        @Override public CompletionStage<DataObject> execute(String input) { return origin.execute(input); }
    }
}
