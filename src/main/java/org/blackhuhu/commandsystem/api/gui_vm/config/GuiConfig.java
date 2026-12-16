package org.blackhuhu.commandsystem.api.gui_vm.config;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BuildModule;
import org.blackhuhu.commandsystem.api.database.cache.RenderCache;
import org.blackhuhu.commandsystem.api.gui_vm.GuiVM;
import org.blackhuhu.commandsystem.api.gui_vm.RegisterRenderLayer;
import org.blackhuhu.commandsystem.api.sub_system.file_web.JsonFile;

import java.util.List;
import java.util.Map;

/**
 * GUI 后端的 {@link BuildModule} 主动构建文件网后从 {@link JsonFile} 取得的只读装配声明。
 * 文件名由 build.json 的 client_build.gui 指定。同一文件可被多个入口共用。
 * 不缓存本次打开的业务初值、GuiVM 身份、渲染层实例或手势状态。
 */
public interface GuiConfig {
    /** GUI 后端主动查询的配置键，与后端模块注册键独立。 */
    String KEY = "gui";

    /**
     * 直接导入别名到本版已准备的静态成品，保留声明顺序。未导入时为空表。
     * 后端只按 JSON 节点的 import 和同版 children 取得依赖，完成烘焙后再发布。
     * 快照含规范来源和实际成品，渲染层不需要再按路径加载文件。
     */
    Map<String, RenderCache.Snapshot<?>> imports();

    /**
     * layers 数组中的一项。声明不携带工厂类名或排序权重。
     *
     * @param key 本端已登记的 {@link RegisterRenderLayer#key()}，区分大小写
     * @param data 仅属于本层的只读配置对象，省略时为空对象。文件参数只能使用已声明的别名
     */
    record Layer(String key, DataObject data) {}

    /**
     * 必填的有序数组，保留文件声明顺序。同一层键只能出现一次。
     * 空数组表示无层界面。创建时按注册的 order 稳定排序，不修改此列表。
     */
    List<Layer> layers();

    /**
     * {@link GuiVM#KEYBINDINGS} 对应的有序对象。缺省或空对象保留默认输入。
     * 完整行为键按 {@link DataObject#values()} 的原始字段名和声明顺序读取，点号不分段。
     */
    DataObject keybindings();
}
