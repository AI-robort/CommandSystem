package org.blackhuhu.commandsystem.subsystem.lua;

import org.blackhuhu.commandsystem.api.subsystem.lua.LuaKernel;
import org.blackhuhu.commandsystem.api.subsystem.lua.LuaSlice;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.subsystem.lua.LuaCodeLibrary.Page;
import org.jetbrains.annotations.ApiStatus;
import org.squiddev.cobalt.LuaError;

import java.util.ArrayDeque;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;

/** 一个账号一份。版本由公共代码库和已绑定的帧保活，环境本身不反向持有旧版 Page。 */
@ApiStatus.Internal
public final class LuaEnvironment {
    private final LuaKernel kernel;
    private final StaticUndo.Readers shared = new StaticUndo.Readers();
    private final Map<Page, LuaKernel.Image> published = new WeakHashMap<>();
    private boolean closed;

    LuaEnvironment(LuaKernel kernel) { this.kernel = kernel; }

    public record Observer(DirtyMarkTransfer mark, BiConsumer<String, String> field) {}

    /** 在首次实际进入解释器前才初始化。取句柄、排队以及重建待恢复记录都不运行脚本。 */
    public LuaSlice prepare(Page page, String function, List<ValueContainer> arguments, DataObject fields,
                            Observer observe) {
        var slice = image(page).prepare(function, arguments, fields);
        if (slice instanceof org.blackhuhu.commandsystem.subsystem.lua.LuaSlice running) {
            running.observe = observe;
            running.readers = shared;
        }
        return slice;
    }

    // 只在组装本账号的新版本时互斥。整组初始化成功后再发布，失败不会改变已有帧。
    private synchronized LuaKernel.Image image(Page root) {
        if (closed) throw new IllegalStateException("Lua 账号环境已关闭");
        if (!root.belongsTo(kernel)) throw new IllegalArgumentException("Lua 代码页不能跨逻辑端或跨运行期使用");
        var existing = published.get(root);
        if (existing != null) return existing;
        var pending = new ArrayDeque<Page>();
        var built = new IdentityHashMap<Page, LuaKernel.Image>();
        pending.push(root);
        while (!pending.isEmpty()) {
            var page = pending.peek();
            if (built.containsKey(page) || published.containsKey(page)) {
                pending.pop();
                continue;
            }
            for (var child : page.imports().values()) {
                if (!built.containsKey(child) && !published.containsKey(child)) pending.push(child);
            }
            if (pending.peek() != page) continue;
            pending.pop();
            var imports = new LinkedHashMap<String, LuaKernel.Image>();
            page.imports().forEach((name, child) -> imports.put(name, built.getOrDefault(child, published.get(child))));
            try {
                built.put(page, kernel.assemble(page.path(), page.prototype(), Map.copyOf(imports)));
            } catch (LuaError | IllegalArgumentException failure) {
                throw new LuaCodeLibrary.Failure("LUA_INIT_ERROR", page.path() + " " + LuaValues.diagnostic(failure));
            }
        }
        published.putAll(built);
        return built.get(root);
    }

    public synchronized void close() {
        closed = true;
        published.clear();
    }
}
