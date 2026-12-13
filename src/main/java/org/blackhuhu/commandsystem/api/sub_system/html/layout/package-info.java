/**
 * HTML 排布：约束规则、可挂起计划与子级几何写入。
 *
 * <p><b>约束方向</b>：
 * <ul>
 *   <li>宽度自上而下：父在挂起前必须把 definite 的 content width 下发给子；</li>
 *   <li>高度自下而上：父的 {@code auto} 高度等子排完再汇总；</li>
 *   <li>根节点两个方向都必须 definite，链条有起点；</li>
 *   <li>挂起只发生在“父等子高度”这一侧，宽度在挂起前已经下发。</li>
 * </ul>
 *
 * <p><b>循环降级</b>：百分比尺寸依赖的方向未定（indefinite）时按 {@code auto}
 * 处理，不等待一个永远不会被确定的值；这是把环断在依赖方，不是解方程。
 *
 * <p><b>执行模型</b>：注册表按盒子的排布键集合编译出 {@link LayoutPlan}
 * （步骤 + 中间数据）；{@link LayoutEngine} 用栈执行，步骤要求子尺寸时挂起、
 * 压栈先排子，子弹栈后恢复父计划。弹栈时子盒必然已排布完成。
 *
 * <p><b>数据归属</b>：盒子只保存最终几何（frame / window / canvas）与排布字符串
 * （{@code values()}）；中间数据只存在于 {@link LayoutPlan#scratch()}，跑完即丢。
 *
 * <p>排布不绘制、不重载内容、不跨作用域测量回传；滚动只改画布原点，不重排。
 */
package org.blackhuhu.commandsystem.api.sub_system.html.layout;
