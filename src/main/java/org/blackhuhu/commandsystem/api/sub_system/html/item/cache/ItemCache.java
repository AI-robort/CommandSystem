package org.blackhuhu.commandsystem.api.sub_system.html.item.cache;

import net.minecraft.world.item.ItemStack;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_notification.NotificationToken;

import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * 一份物品展示缓存的只读入口。缓存不持有真实容器、实体或世界对象。
 * 发布由客户端线程串行完成；get 及纯值元数据允许跨线程读取。
 * 消费者每轮取得一份 Snapshot，再按其索引绘制，不能跨版本拼接格子。
 */
public interface ItemCache {
    UUID id();

    /** 当前完整快照；缓存已移除时返回 null，已取得的旧快照仍保持有效。 */
    Snapshot get();

    /**
     * 弱订阅，不立即回调；先保留 token 再 get 首次同步。
     * 内容、排列或状态变化均通知，即使格子数未变；同内容不通知。
     * 关闭以 null 通知，之后拒绝新订阅。回调只安排消费者的更新任务，不能重入修改缓存。
     */
    NotificationToken<Snapshot> subscribe(Consumer<? super Snapshot> listener);

    interface Snapshot extends ItemIndex {
        /** 缓存内部的单调版本，与 Lua 索引表的通知独立。 */
        long version();
        String state();
        String message();
        int slotCount();
        /** 展示索引从 1 开始，越界抛出 IndexOutOfBoundsException。 */
        Slot slot(int index);
        List<Slot> slots();
        /** 来源状态只读快照，不含完整物品数据。 */
        List<DataObject> sources();
    }

    interface Slot {
        int index();
        /** 同一缓存中稳定的物品组键，第一版即 Item 注册名；不随排序位置改变。 */
        String key();
        String itemId();
        long count();
        List<Member> members();
        /** 客户端渲染线程调用，返回代表项的独立副本；合计数量由 count 单独绘制。 */
        ItemStack copyStack();
    }

    interface Member {
        String sourceId();
        /** 真实来源槽位从 0 开始，与展示索引不同。 */
        int sourceSlot();
        int count();
        /** 客户端渲染线程调用；修改返回值不改变缓存。 */
        ItemStack copyStack();
    }
}
