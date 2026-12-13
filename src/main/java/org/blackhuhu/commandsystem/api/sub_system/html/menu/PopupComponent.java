package org.blackhuhu.commandsystem.api.sub_system.html.menu;

import org.blackhuhu.commandsystem.api.sub_system.html.file.component.Component;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_value.ValueContainer;

import java.util.Set;
import java.util.function.Consumer;

/**
 * 节点私有组件实例的弹窗能力。由实例实现，节点负责发起打开请求。
 *
 * <p>组件可在配置的按键行为中通过 {@link #bindPopup} 注入的入口打开包内页面。
 * 旧页的 {@code popup:="别名"} 或 {@code popup:="别名::参数名"} 继续按右键打开。
 * 绑定接管同一物理操作时，优先按节点命中的行为分发。
 */
@FunctionalInterface
public interface PopupComponent extends Component.Instance {
    /**
     * 返回本次点击的数据快照。{@code details::target} 将整份快照写入 target。
     * 在所属页面的 Lua 线程调用，坐标使用 GuiVM 的逻辑坐标。
     * Java 集合由提供者在交付前制作快照，避免后续修改影响已打开的页面。
     */
    ValueContainer popupData(double mouseX, double mouseY);

    /** 装配时提供当前节点的弹窗请求入口。请求中的页面路径相对当前控制包。 */
    default void bindPopup(Consumer<PopupLayer.Request> open) {}

    /**
     * {@code popup:="details"} 打开时调用一次。parameterKeys 是详情 HTML 在
     * {@code <parameters>} 中公开的只读字段名集合。组件可根据这些名字准备本次数据。
     * 返回字符串键 Map 的快照，顶层框按同名字段写入详情页的私有 LuaRef。
     * 缺少的字段作为 Lua nil，无命中可返回 {@link ValueContainer#nil()}。默认复用原快照。
     */
    default ValueContainer popupData(double mouseX, double mouseY, Set<String> parameterKeys) {
        return popupData(mouseX, mouseY);
    }

    /** 弹窗提交时在来源页面的 Lua 线程调用一次。下拉单选框在此接收选项值。 */
    default void onPopupResult(ValueContainer value) {}
}
