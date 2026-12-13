/**
 * HTML 几何契约：一个盒子在屏幕上的两副面孔。
 *
 * <p>{@link org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderBox} 是"自己"的面：
 * frame 是本节点全部 pass 的绘制区（border box），parent 指向父盒。
 * {@link org.blackhuhu.commandsystem.api.sub_system.html.tree.box.ChildBoxes} 是"容器"的面，
 * 继承 RenderBox：window 是子级的可视窗口（content box），canvas 是内容平面
 * （原点偏移 + 内容尺寸），children 统一包含本作用域节点与嵌入其他作用域的槽位盒。
 *
 * <p>所有节点都实现 ChildBoxes；唯一只实现 RenderBox 的盒子是 Root 的 seam 盒，
 * 它没有子盒，是作用域边界的叶子。父子链跨作用域连通（节点可上溯到父作用域的
 * 节点），但链上不会出现 Root——Root 不实现本包的接口，任何盒子都无法强转成
 * Root，这是"节点拿不到作用域入口"的结构保证。
 *
 * <p>坐标一律位于父盒的画布坐标系，入口 Root 的 seam 盒使用屏幕坐标系。
 * 硬裁剪：子级只在 window 内可见、可命中；canvas 尺寸由子盒汇总，小于窗口的轴
 * 整体居中，超出的轴保留滚动范围。居中和滚动只改 canvas 的原点，不改写任何
 * 子盒坐标。滚动只需在候选中替换画布偏移，保留子盒排布。区域快照复用
 * {@link org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderArea}。
 *
 * <p>普通盒子只公开几何读取入口。滚动目标通过
 * {@link org.blackhuhu.commandsystem.api.sub_system.html.tree.box.Scroll.Target} 单独提交画布位置，
 * 其他几何由布局阶段的写入目标负责。
 */
package org.blackhuhu.commandsystem.api.sub_system.html.tree.box;
