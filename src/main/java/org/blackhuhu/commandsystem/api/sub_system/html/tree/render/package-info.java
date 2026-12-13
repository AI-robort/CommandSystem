/**
 * 更新帧为每个渲染槽绑定共享的无状态方法引用。候选树交付前冻结绘制数据和几何。
 * 渲染帧在入口固定一次当前版本，未命中的槽无需取值，命中时直接调用共享方法。
 * 首次打开还没有已发布版本时，由渲染帧显示进度。热更新期间沿用当前树。
 *
 * <p>RenderStack 只处理坐标变换和裁剪。RenderPass 与 CustomRender 保留旧 CSS 工厂的
 * 兼容声明，不作为节点的运行期绘制方法或数据仓。
 */
package org.blackhuhu.commandsystem.api.sub_system.html.tree.render;
