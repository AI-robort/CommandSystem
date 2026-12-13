package org.blackhuhu.commandsystem.api.sub_system.html.file.component;

import net.minecraft.resources.ResourceLocation;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;

import java.util.List;
import java.util.Map;

/**
 * 一个 GuiVM 的组件显示请求。所属界面键取自 {@link RenderContext#guiVmId()}，
 * 组件来源和渲染器 ID 只在该界面内区分请求。显示请求与页面业务快照分别管理。
 * 请求持续到替换、撤回或关闭，多个界面仍可共享只读的世界数据。
 */
public interface ClientRenderData extends AutoCloseable {
    /** 所属 GuiVM 在本次生命周期内的实例键。 */
    int guiVmId();

    /**
     * 客户端主线程原子取得本 VM 当前的全部请求。该帧的渲染器共享这份不可变快照。
     * 与写入并发时，快照只反映写入前或写入后的完整状态。关闭后调用抛出 IllegalStateException。
     */
    Snapshot snapshot();

    /** 宿主装配组件时为该实例创建独立来源，在客户端主线程或所属 HTML 线程调用。关闭后调用抛出 IllegalStateException。 */
    Source openSource();

    /**
     * 宿主在 VM 销毁、退出世界或替换世界时关闭整个范围，同时撤回所有来源的请求。
     * 重复关闭安全。宿主一并丢弃旧帧，旧来源的延迟操作不能写入复用同一编号的新界面。
     */
    @Override
    void close();

    /**
     * 一个组件实例的写入入口。HTML 线程与客户端主线程均可调用，成功的操作对随后取得的快照可见。
     * 来源或其 VM 范围关闭后，replace 和 remove 抛出 IllegalStateException。参数均须非 null。
     */
    interface Source extends AutoCloseable {
        /** 创建此来源的 GuiVM 的键，由宿主绑定。 */
        int guiVmId();

        /** 向指定渲染器原子提交此来源的完整请求。再次提交会替换上一份，字段由该渲染器约定。 */
        void replace(ResourceLocation rendererId, DataObject request);

        /** 撤回此来源向指定渲染器提交的请求。原先没有请求时也可调用。 */
        void remove(ResourceLocation rendererId);

        /** 组件移除或替换时关闭此来源，撤回它向所有渲染器提交的请求。重复关闭安全。 */
        @Override
        void close();
    }

    /** 一次读取固定下来的本 VM 显示请求。后续替换、撤回和关闭均不改变快照内容。 */
    interface Snapshot {
        /** 取得快照时绑定的 GuiVM 键。 */
        int guiVmId();

        /**
         * 按渲染器 ID 分组的全部请求，映射及每组列表均不可变。仅收录有请求的渲染器，
         * 每组按组件来源的创建顺序排列，替换请求保留原位置。整个 VM 没有请求时返回空映射。
         */
        Map<ResourceLocation, List<DataObject>> requests();
    }
}
