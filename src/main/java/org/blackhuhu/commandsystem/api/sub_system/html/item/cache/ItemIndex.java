package org.blackhuhu.commandsystem.api.sub_system.html.item.cache;

import java.util.Map;

/**
 * 同一个物品缓存发布版本的双向只读索引。
 *
 * <p>正向以原始来源槽位定位物品；反向以 Item 注册名定位合计数量及来源成员。
 * 两张表属于同一个不可变快照，返回的 Map 不可修改，也不会随下一次发布变化。
 * 表的查询不访问世界、不运行 Lua、不重新统计所有物品；不承诺 Map 的遍历顺序，
 * 展示顺序仍由 ItemCache.Snapshot.slots 提供。
 *
 * <p>这不是对通用 BidirectionalMap 的行为修改。数量变化、类型替换、组件变化、
 * 来源移除均由缓存更新入口协调，不能由 GUI 分别修改正向表和反向表。
 * ItemCache.Snapshot 继承本接口，两张表应在同一次发布中提供。
 */
public interface ItemIndex {

    /**
     * 原始槽位地址 → 该槽位的非空物品。键包含规范化 sourceId 与 0 起始槽号。
     * 只存非空项；清空槽位移除物品项，不压缩或重编号其他地址。
     * 缺失条目返回 null；结合同版 Snapshot.sources 中的状态与 slotCount，
     * 才能区分有效空槽、越界、未链接或不可用来源。
     * 条目自身保留完整物品数据的只读访问能力，ItemStack 只通过副本返回。
     */
    Map<Address, Entry> forward();

    /**
     * Item 注册名 → 汇总展示组；例如两槽各 64 个木头的 count 为 128。
     * 仅按 Item 类型分组，附加数据不同也合并；数量为 long。
     * 组的 members 保留正向条目的当前实际来源与原槽号，不复制一套 NBT 数据。
     * count 表示监听来源内的实际存量，不代表已预留、已运到或可由指挥视角直接取用的物资。
     * 每个组的 count 等于其全部正向成员数量之和；成员全空时删除该组。
     * 未出现的类型没有条目；返回的组与同版 Snapshot.slots 中的组一致。
     */
    Map<String, ItemCache.Slot> backward();

    /**
     * 原始槽位身份，不是汇总列表的展示下标。sourceId 使用当前快照的规范化来源标识，
     * slot 从 0 开始；缓存入口与绑定入口负责校验非 null 来源及非负槽号。
     */
    record Address(String sourceId, int slot) { }

    /** 正向物品条目；类型、数量和组件数据来自同一个原始槽位的同一份快照。 */
    interface Entry extends ItemCache.Member {
        String itemId();
    }
}
