package org.blackhuhu.commandsystem.subsystem.backend.lua;

import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.database.file_web.ImportWebNode;
import org.blackhuhu.commandsystem.api.database.file_web.detail_file.LuaFileDetail;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaInstance;
import org.blackhuhu.commandsystem.api.html.file.ParsedFile;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.subsystem.database.lua_code_library.LuaCodePageImpl;
import org.blackhuhu.commandsystem.util.infrastructure.ProducerStamp;
import org.squiddev.cobalt.*;
import org.squiddev.cobalt.compiler.LoadState;
import org.squiddev.cobalt.debug.Upvalue;
import org.squiddev.cobalt.function.*;

import java.util.*;

import static org.squiddev.cobalt.Constants.*;

/** 模板内部持有的执行现场。只读版本视图是独立记录，不会反向指到历史闭包。 */
public final class LuaImage {
    private record Revision(long value) implements Stamp {
        @Override public boolean same(Stamp other) { return other != null && value == other.value(); }
    }
    private record Info(LuaInstance instance, Stamp stamp, Stamp sourceStamp, Map<String, LuaInstance.Version> imports,
                        Set<String> functions, Set<String> valueKeys) implements LuaInstance.Version {}

    private final LuaKernelImpl kernel;
    private final LuaCodePageImpl page;
    private final Prototype prototype;
    // HTML 文件戳也随样式、纯模板变化。只保留编译时采用的脚本文本和有序别名，不挂住旧模板树。
    private final String htmlSource;
    private final List<Map.Entry<String, String>> htmlImports;
    private final LuaTable env = new LuaTable();
    private final Map<String, LuaImage> imports;
    private final Map<String, LuaFunction> methods = new LinkedHashMap<>();
    private final Map<String, DataValue> defaults;
    private final Info version;
    private Map<String, LuaValue> initializing = new LinkedHashMap<>();
    final Set<Upvalue> shared = Collections.newSetFromMap(new IdentityHashMap<>());

    LuaImage(LuaKernelImpl kernel, LuaCodePageImpl page, ImportWebNode.Snapshot<LuaFileDetail> source,
             LuaImage previous, Map<String, LuaImage> imports) {
        this.kernel = kernel;
        this.page = page;
        this.imports = imports;
        htmlSource = source.data() instanceof ParsedFile ? source.data().source() : null;
        htmlImports = htmlSource == null ? List.of()
                : source.data().imports().entrySet().stream().map(Map.Entry::copyOf).toList();
        prototype = previous != null && previous.sameSource(source)
                ? previous.prototype : kernel.prototype("@" + page.path(), source.data().source());
        var meta = new LuaTable();
        meta.rawset("__index", LibFunction.create((LibFunction.TwoArg) (vm, table, key) -> read(LuaValues.name(key))));
        meta.rawset("__newindex", LibFunction.create((LibFunction.ThreeArg) (vm, table, key, value) -> {
            write(LuaValues.name(key), value);
            return NIL;
        }));
        meta.rawset("__metatable", FALSE);
        env.setMetatable(kernel.state, meta);
        try {
            LuaSlice init = new LuaSlice(kernel.state, LoadState.interpretedFunction(prototype, env));
            init.sliceBudget(1_000_000);
            var result = init.resume(NONE);
            if (!init.finished() || result == null) throw new LuaError("top level yielded or exceeded budget");
            if (result.first() instanceof LuaFunction main) write("main", main);
            if (result.first() instanceof LuaTable exports) {
                for (LuaValue key = NIL;;) {
                    var entry = exports.next(key);
                    if ((key = entry.first()).isNil()) break;
                    write(LuaValues.name(key), entry.arg(2));
                }
            }
            var fields = new LinkedHashMap<String, DataValue>();
            initializing.forEach((key, value) -> fields.put(key, kernel.values.freeze(value)));
            defaults = Collections.unmodifiableMap(fields);
            initializing = null;
            var versions = new LinkedHashMap<String, LuaInstance.Version>();
            imports.forEach((alias, image) -> versions.put(alias, image.version));
            var stamp = new ProducerStamp();
            stamp.now();
            version = new Info(page.compiled(), new Revision(stamp.value()), source.stamp(),
                    Collections.unmodifiableMap(versions), Set.copyOf(methods.keySet()), Set.copyOf(defaults.keySet()));
            var access = access();
            access.writes.forEach((key, write) -> {
                if (key instanceof Upvalue cell && (write || cell.getValue() instanceof LuaTable table
                        && !LuaKernelImpl.readOnlyCapability(table))) shared.add(cell);
            });
            for (LuaImage child : imports.values()) shared.addAll(child.shared);
        } catch (LuaError | RuntimeException failure) {
            throw new IllegalStateException("Lua 顶层初始化失败 " + page.path() + " / " + LuaValues.diagnostic(failure), failure);
        }
    }

    public LuaCodePageImpl page() { return page; }
    public boolean sameSource(ImportWebNode.Snapshot<LuaFileDetail> source) {
        if (version.sourceStamp().same(source.stamp())) return true;
        return htmlSource != null && source.data() instanceof ParsedFile
                && htmlSource.equals(source.data().source())
                && htmlImports.equals(List.copyOf(source.data().imports().entrySet()));
    }
    public LuaInstance.Version version() { return version; }
    public Map<String, LuaImage> imports() { return imports; }
    public Map<String, DataValue> defaults() { return defaults; }
    LuaFunction method(String name) { return methods.get(name); }
    StaticAccess access() throws LuaError { return new StaticAccess(kernel.state, env, methods.values()); }

    private LuaValue read(String name) throws LuaError {
        if (initializing != null) {
            if (initializing.containsKey(name)) return initializing.get(name);
            if (imports.containsKey(name)) throw LuaValues.error("顶层初始化期间不能访问依赖页 " + name);
            return methods.containsKey(name) ? methods.get(name) : kernel.global(name);
        }
        return kernel.running.get().read(this, name);
    }

    private void write(String name, LuaValue value) throws LuaError {
        if (imports.containsKey(name)) throw LuaValues.error("不可覆盖导入 " + name);
        if (initializing == null) {
            kernel.running.get().write(this, name, value);
        } else if (value instanceof LuaFunction method) {
            initializing.remove(name);
            methods.put(name, method);
        } else {
            methods.remove(name);
            initializing.put(name, value);
        }
    }
}
