package org.blackhuhu.commandsystem.subsystem.html.tree;

import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.gui_vm.GuiVM;
import org.blackhuhu.commandsystem.api.gui_vm.RegisterRenderLayer;
import org.blackhuhu.commandsystem.api.subsystem.html.HtmlRegistry;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.HtmlRef;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.ClientManager;
import org.blackhuhu.commandsystem.database.file_web.FileWebStorage;
import org.blackhuhu.commandsystem.database.html.HtmlStorage;
import org.blackhuhu.commandsystem.subsystem.html.HtmlRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** GuiVM 和本地数据库共用页面工厂。两条入口都在第一次绘制时按实际尺寸展开页面。 */
@Version("1.0")
@RegisterRenderLayer(key = HtmlRegistry.KEY, order = 300)
@RegisterDataHandle(value = HtmlStorage.KEY, side = Side.CLIENT, localOnly = true)
public final class HtmlLayerFactory implements HtmlRef.Factory {
    private static final Set<String> FIELDS = Set.of("path", "build", "page", "data");
    private record Mount(UUID id, HtmlPage ref, DataObject options) {}

    @Override public HtmlRef create(GuiVM guiVM, DataObject data) {
        var options = object(data, "html");
        var page = new HtmlPage(HtmlRegistryImpl.getInstance(), NodeData.snapshot(object(options, "data")));
        // 私有的本地凭证由工厂创建，外部 DataObject 不能选择、冒用或复用 GuiVM 标识。
        var input = new org.blackhuhu.commandsystem.util.data_object.DataObject()
                .withLocal("mount", new Mount(guiVM.getKey(), page, options));
        var handle = ClientManager.getInstance().call(HtmlStorage.KEY, input);
        if (!handle.getBridges().containsKey("read"))
            throw new IllegalArgumentException("无效的 HTML 页面入口");
        handle.get("read", null).whenComplete(page::mounted);
        return page;
    }

    public static DataHandle getHandle(DataTable table, DataObject input) {
        if (input == null) return table.handle(Map.of());
        var internal = input.get("mount").map(value -> value.toJava(Object.class)).orElse(null);
        if (internal != null && (input.values().size() != 1 || !(internal instanceof Mount))) return table.handle(Map.of());
        var mount = (Mount) internal;
        DataObject options = mount == null ? input : mount.options;
        if (!FIELDS.containsAll(options.values().keySet())) return table.handle(Map.of());
        String path = text(options, "path");
        String build = text(options, "build");
        String page = text(options, "page");
        if ((path == null) == (build == null)) return table.handle(Map.of());
        if (path != null) FileWebStorage.canonical(path, "");
        DataObject initial = mount == null ? NodeData.snapshot(object(options, "data")) : null;
        var request = new org.blackhuhu.commandsystem.util.data_object.DataObject(
                path != null ? Map.of("root", path) : Map.of("key", build));
        return HtmlStorage.issue(table, mount == null ? null : mount.id, path != null ? "file_web" : "get_build",
                request, grant -> {
                    var source = new PageSource(grant.source(), page, grant.access());
                    if (grant.loaded() != null) source.accept(grant.loaded());
                    var ref = mount != null ? mount.ref : new HtmlPage(HtmlRegistryImpl.getInstance(), NodeData.snapshot(initial));
                    ref.attach(source, grant.detach(), mount == null);
                    return ref;
                });
    }

    private static String text(DataObject data, String key) {
        return data.get(key).map(field -> {
            String value = field.toJava(String.class);
            if (value.isBlank() || !value.equals(value.strip()))
                throw new IllegalArgumentException("无效的 HTML 参数 " + key);
            return value;
        }).orElse(null);
    }

    private static DataObject object(DataObject owner, String key) {
        var field = owner.get(key);
        if (field.isEmpty()) return new org.blackhuhu.commandsystem.util.data_object.DataObject();
        Object value = field.get().toJava(Object.class);
        if (value instanceof DataObject data) return data;
        if (value instanceof Map<?, ?> map) {
            var result = new org.blackhuhu.commandsystem.util.data_object.DataObject();
            map.forEach((name, item) -> {
                if (!(name instanceof String text)) throw new IllegalArgumentException("HTML 参数键必须是字符串");
                result.put(text, item);
            });
            return result;
        }
        throw new IllegalArgumentException("HTML 参数需为对象 " + key);
    }
}
