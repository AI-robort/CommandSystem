package org.blackhuhu.commandsystem.subsystem.html.file;

import org.blackhuhu.commandsystem.api.data.JavaValue;
import org.blackhuhu.commandsystem.api.subsystem.html.file.FileNode;
import org.blackhuhu.commandsystem.api.subsystem.html.lua.LuaEmbedding;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua.luaRef;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.register_list.HtmlMethodRegister;
import org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs;
import org.blackhuhu.commandsystem.util.data_object.DataTypes;
import org.blackhuhu.commandsystem.util.data_object.ValueContainer;
import org.blackhuhu.commandsystem.util.data_object.ValueNode;
import org.blackhuhu.commandsystem.util.infrastructure.MarkPool;
import org.jetbrains.annotations.ApiStatus;

import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;

/** 文件声明只持有函数编号和源码。每次实际展开时才把编号绑定给本次文件实例。 */
@ApiStatus.Internal
public final class EmbeddingFactory {
    private static final Pattern VARIABLE = Pattern.compile("[A-Za-z_]\\w*(?:\\.[A-Za-z_]\\w*)*");
    private static final Pattern INPUT = Pattern.compile("\\bdata\\b");
    private record Declaration(int position, String key, String body, boolean style) {}

    /** 同端共享声明。仅修改样式或文案时保留原编号，旧快照释放后允许连同编号一起回收。 */
    public static final class Pool {
        private final Map<Declaration, WeakReference<EmbeddingFactory>> cache = new WeakHashMap<>();

        private synchronized EmbeddingFactory acquire(Declaration key) {
            var ref = cache.get(key);
            var found = ref == null ? null : ref.get();
            if (found != null) return found;
            var factory = new EmbeddingFactory(key);
            cache.remove(key);
            cache.put(key, new WeakReference<>(factory));
            return factory;
        }

        public Map<String, EmbeddingFactory> prepare(Map<String, String> bindings, int offset, StringBuilder functions) {
            if (bindings.isEmpty()) return Map.of();
            var result = new LinkedHashMap<String, EmbeddingFactory>();
            bindings.forEach((name, body) -> {
                var entry = acquire(new Declaration(offset + result.size(), name, body.strip(),
                        HtmlMethodRegister.CSS.declared(name)));
                entry.append(functions);
                result.put(name, entry);
            });
            return Collections.unmodifiableMap(result);
        }
    }

    private final Declaration declaration;
    private final String function;

    private EmbeddingFactory(Declaration declaration) {
        this.declaration = declaration;
        function = Integer.toString(MarkPool.next(this));
    }

    public static Map<String, EmbeddingFactory> of(FileNode node) { return HtmlFileView.factories(node); }

    public boolean style() { return declaration.style; }

    /** 包装函数只通过形参 data 访问节点输入。未使用时无需复制整个作用域。 */
    public boolean usesInput() { return INPUT.matcher(declaration.body).find(); }

    /** 简单字段路径在脚本未提供该值时仍可使用页面或循环项的外部参数。 */
    public String variable() {
        return VARIABLE.matcher(declaration.body).matches() ? declaration.body : null;
    }

    private void append(StringBuilder output) {
        String body = declaration.body;
        output.append("\n_ENV[\"").append(function).append("\"] = function(data)\n");
        if (variable() != null && body.contains(".")) {
            for (int dot = body.indexOf('.'); dot > 0; dot = body.indexOf('.', dot + 1))
                output.append("if ").append(body, 0, dot).append(" == nil then return nil end\n");
        }
        if (variable() != null || declaration.style && !body.matches("(?s)return\\b.*")) output.append("return ");
        output.append(body).append("\nend\n");
    }

    /** 只交付一个表参数。Ref 在入队前取得协议快照，表内的显式 nil 和有序返回值由 Lua 保留。 */
    public LuaEmbedding bind(luaRef ref) {
        return data -> {
            try {
                var registry = DataObjectTypeRegister.shared();
                var table = BuiltinCodecs.fromJava(registry, DataTypes.OBJECT, arguments(data, registry.limits().depth()));
                return ref.call(function, List.of(ValueContainer.of(table)));
            } catch (RuntimeException invalid) {
                return CompletableFuture.failedStage(invalid);
            }
        };
    }

    /** GUI 坐标常用 Integer，帧时间常用 Float。显式导入时按协议转换，保留已经指定类型的字段。 */
    private static Map<String, Object> arguments(DataObject input, int depth) {
        if (depth < 0) throw new IllegalArgumentException("Lua 嵌入参数嵌套过深");
        var result = new LinkedHashMap<String, Object>();
        input.values().forEach((key, value) -> {
            if (ValueNode.source(value.current()) instanceof JavaValue<?> raw && raw.type() == null) {
                var item = raw.value();
                result.put(key, item instanceof DataObject nested ? arguments(nested, depth - 1) : item);
            } else result.put(key, value);
        });
        return result;
    }
}
