package org.blackhuhu.commandsystem.auto_register.html;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;
import org.blackhuhu.commandsystem.api.sub_system.html.file.CompiledFile;
import org.blackhuhu.commandsystem.api.sub_system.html.file.scope.LuaEventSource;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.page.*;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_code_library.LuaCodePage;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_executor.LuaFrame;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.LuaValueTable;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_notification.NotificationToken;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_value.ValueContainer;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.subsystem.backend.lua.EmbeddedLua;

import java.util.*;

/** 每个页面独占载体，每个作用域独占逻辑 Ref。换版时旧树仍可提交旧事件。 */
@Version("1.0.0")
@RegisterPageLua(name = "html", since = "1.0.0")
public final class GuiPageLua implements PageLua {
    private RenderContext context;
    private PageVm vm;
    private final Set<Binding> bindings = Collections.newSetFromMap(new IdentityHashMap<>());

    @Override public synchronized void attach(RenderContext source) {
        if (context != null && context != source) throw new IllegalStateException("不能跨界面绑定");
        context = Objects.requireNonNull(source);
    }
    @Override public synchronized void attach(PageVm source) {
        if (vm != null && vm != source) throw new IllegalStateException("不能跨页面绑定");
        vm = Objects.requireNonNull(source);
    }

    @Override public synchronized HtmlLua bind(CompiledFile file, LuaCodePage page, HtmlLua previous) {
        if (context == null || !context.isOpen() || !page.fileName().equals(file.path())) {
            throw new IllegalStateException("页面或代码页已失效 " + file.path());
        }
        var old = previous instanceof Binding b && bindings.contains(b) ? b.script : null;
        var next = new Binding(file, new EmbeddedLua(page, context, old));
        bindings.add(next);
        return next;
    }

    @Override public synchronized void detach() {
        List.copyOf(bindings).forEach(Binding::close);
        context = null;
        vm = null;
    }

    public final class Binding implements HtmlLua {
        private final CompiledFile file;
        private final EmbeddedLua script;
        Binding(CompiledFile file, EmbeddedLua script) { this.file = file; this.script = script; }
        public void commit() { script.commit(); }
        public NotificationToken<LuaValueTable> watch(Runnable changed) { return script.watch(changed); }
        public boolean shadows(String key) {
            return script.declares(key) && !file.parameterKeys().contains(key);
        }
        public boolean matches(CompiledFile next, LuaCodePage code) {
            return script.matches(code) && next.eventSources().equals(file.eventSources())
                    && next.parameterKeys().equals(file.parameterKeys());
        }
        public DataObject snapshot(DataObject data) { return script.snapshot(data, file.parameterKeys()); }
        @Override public boolean sharesRefWith(HtmlLua other) { return other instanceof Binding b && script.same(b.script); }
        @Override public long valueStamp() { return script.stamp(); }
        @Override public ValueContainer value(String key) { return script.value(key); }
        @Override public LuaFrame call(LuaEventSource event, Map<String, ?> args) {
            if (!file.eventSources().contains(event)) throw new IllegalArgumentException("不属于当前文件版本的事件");
            var values = new ValueContainer[event.params().size() + (args.containsKey("input") ? 1 : 0)];
            int i = 0;
            for (String key : event.params()) {
                Object value = args.get(key);
                values[i++] = value == null ? ValueContainer.nil() : ValueContainer.ofJava(value);
            }
            if (args.containsKey("input")) values[i] = ValueContainer.ofJava(args.get("input"));
            return script.call(List.of(), event.functionKey(), values);
        }
        @Override public LuaFrame call(String name, ValueContainer... args) { return call(List.of(), name, args); }
        @Override public LuaFrame call(List<String> aliases, String name, ValueContainer... args) {
            if (!name.matches("[a-zA-Z_][a-zA-Z_0-9]*")) throw new IllegalArgumentException("无效 Lua 函数名 " + name);
            return script.call(aliases, name, args);
        }
        @Override public void close() {
            synchronized (GuiPageLua.this) { bindings.remove(this); }
            script.close();
        }
    }
}
