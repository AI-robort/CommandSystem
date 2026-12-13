/**
 * HTML 页面有渲染、更新、排布三个帧。工作线程按页面串行准备候选树，
 * 客户端渲染线程只绘制本帧固定的已发布版本。不同页面可以并行准备。
 *
 * <p>文件网只交付完整的解析结果，数据源通知只登记重载目标及等级。
 * {@link org.blackhuhu.commandsystem.api.sub_system.html.tree.update.HtmlUpdateFrame} 负责同步、
 * 绑定和测量。首次加载或几何输入失效时，将同一候选树交给
 * {@link org.blackhuhu.commandsystem.api.sub_system.html.tree.update.HtmlLayoutFrame} 整页排布。
 * 纯绘制变化复用布局。候选封存后，页面在帧间一次发布并确认对应批次。
 *
 * <p>更新或排布失败时丢弃候选，旧版本继续提供渲染和输入。构建中到达的通知保留给下一批。
 */
package org.blackhuhu.commandsystem.api.sub_system.html.tree.update;
