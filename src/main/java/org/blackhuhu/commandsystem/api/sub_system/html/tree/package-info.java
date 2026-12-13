/**
 * HTML 作用域实例树：Root 与 Node。
 *
 * <p>Root 是一个作用域的实例化入口，也是进入该作用域的唯一钥匙。它不实现
 * RenderBox，只持有两个几何对象：box（父侧看到的 seam 盒，叶子）与
 * childBoxes（自己节点的窗口、画布与子盒）。childBoxes 的 parent 就是 box，
 * 所以盒子链跨作用域连通，但链上不含 Root。
 *
 * <p>Node 一律实现 ChildBoxes：直接子盒统一存放在 children，叶子就是 children 为空的容器。
 * Node 不持有 Root，任何盒子也无法强转成 Root，因此节点读不到 Root 的节点表、
 * LuaRef 或 CSS 容器。数据只自上而下传递（子节点可读父节点），结构只由持有
 * Root 的调用方进入（seam 盒没有子盒）。
 *
 * <p>三套顺序：
 * <ul>
 *   <li>绘制：本作用域全部节点先序，再按 rootList 递归子作用域（子作用域整层在上）；</li>
 *   <li>命中：逆 rootList 先试子作用域，再按逆先序试本作用域节点；</li>
 *   <li>布局：父侧写 seam 的 frame，子 Root 在自己的窗口内自上而下重排。</li>
 * </ul>
 * 绘制、命中和事件分发使用同一次发布的完整版本。后台更新只写入独立的候选树。
 *
 * <p>结构、几何、模板绑定与渲染数据在一帧绘制期间保持稳定，更新在帧间提交。
 * 同父节点以 NodeKey 做双端匹配。匹配后用逻辑身份延续节点和作用域，兼容的作用域复用同一 LuaRef。
 * 不同版本的节点只对实际变化的数据和必要的连接路径做写时复制。
 * 已退役的树由缓冲区在全部读取者退出后回收，仍被新版本引用的状态继续有效。
 * 本包只定义数据契约，不实现匹配算法、更新驱动或 Lua 调度。
 */
package org.blackhuhu.commandsystem.api.sub_system.html.tree;
