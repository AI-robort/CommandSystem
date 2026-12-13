package org.blackhuhu.commandsystem.api.sub_system.html.file;

import org.blackhuhu.commandsystem.api.sub_system.html.tree.data.NodeWatch;

import java.util.List;
import java.util.Map;

/**
 * ElementData —— 数据标签（&lt;&gt; 的结构化产物）：一个 html 元素的纯结构数据
 * （标签、属性、子级）。编译期据此生成
 * {@link org.blackhuhu.commandsystem.api.sub_system.html.file.scope.CompiledTree.Node}，
 * 装载期才创建运行期节点；事件声明在 attrs 内，样式在 style 属性。
 *
 * <p><b>样式书写规范</b>：所有 css 声明
 * 一律写在 <b>style 属性</b>内——{@code style="color: red; font-size: 12px"}
 * （attrs 的 {@code "style"} 键装载 css 组合，多声明分号分隔）；
 * <b>不设独立样式属性</b>（{@code color="red"} 这类散装属性不解析、
 * 不装载）。元素级样式的唯一入口是 style；文档级走 &lt;style&gt; 段 /
 * .css 文件（import 装载）。
 *
 * <p><b>混排 children</b>：子级为
 * {@link ContentNode} 混排序列——{@link ElementData 元素}与
 * {@link TextData 文本}交错（数组顺序即文档顺序，富文本保序）。
 *
 * <p><b>事件声明格式</b>：
 * {@code onclick="button(@var)"}——声明值是 <b>lua 片段</b>（函数名
 * 调用是特例；复杂逻辑可直写，如 {@code onclick="count = count + 1"}），
 * 编译期打包成
 * {@link org.blackhuhu.commandsystem.api.sub_system.html.file.scope.LuaEventSource}
 * （事件键、编号、形参和函数体），以数字字符串键注入本文件的 Lua 模块。
 * 事件触发时通过所属作用域的 {@link org.blackhuhu.commandsystem.api.sub_system.html.tree.page.HtmlLua} 提交调用。
 * 片段内全局函数引用<b>晚绑定</b>（lua 侧更新即生效，绑定不重编译）；
 * {@code @var} 的求值与实例绑定由装载模块接入独立的 Lua API。
 *
 * <p><b>作用域标记</b>：标签上的 {@code scope="id"} 属性声明作用域模板，id 是模板键的
 * 一部分；组件标记、注册分域属性与内置标签也可划分作用域。id 值统一转小写，不得含 {@code :} /
 * {@code @} 与空白；同一文件内唯一——仅大小写不同的按重复处理，重复即编译错误、
 * 整份文件不更新。该 id 与 CSS 的 {@code #id} 分属两套命名空间，互不查重。
 *
 * <p><b>编译指令</b>：{@code scope} 与已注册分域属性解析后从 {@link #attrs()} 剔除，
 * 分别经 {@link #scopeId()} 与 {@link #watchFactories()} 暴露。分域属性的值原样绑定到
 * 工厂；未注册的键仍是普通属性，不预设 if / for 或表达式语法。
 *
 * <p><b>闭合</b>：作用域不再改变标签名，闭合按普通标签处理（jsoup 容错）；解析器
 * 自维护标签栈，闭合与栈顶不匹配时记 WARN。
 *
 * <p>纯数据袋无行为；实现类在包外（快照构建时由文件解析产出）。
 */
public interface ElementData extends ContentNode {

    /** 标签名（小写；与作用域无关，如 "input" / "col"——组件与 css 匹配的 key）。 */
    String tag();

    /**
     * 作用域 id（小写）：{@code scope} 属性的值；普通标签为空串。
     *
     * <p>同一文件内唯一（仅大小写不同的按重复处理）；重复时编译错误、整份文件不更新。
     * 该 id 与 CSS 的 {@code #id} 分属两套命名空间，互不查重。
     */
    String scopeId();

    /**
     * 是否为划分点。解析器把已注册 ScopeComponent 的类型身份固化在快照中；
     * 划分点包括显式 scope、内置 slot / import 与分域属性，不伪造用户声明的 id。
     */
    boolean scopeBoundary();

    /** 注册属性键 → 已绑定声明原文的监听工厂；只读、有序，不持有运行期监听。 */
    Map<String, NodeWatch.Factory> watchFactories();

    /** 划分键的原始表达式；与 watchFactories 同键，用于内容匹配，不在解析时求值。 */
    Map<String, String> watchExpressions();

    /** 属性表（小写键，不含 scope 与已提取的分域键；含行内 style 与事件声明等）。 */
    Map<String, String> attrs();

    /**
     * 子级混排序列（元素与文本交错——顺序即文档顺序；富文本保序）。
     *
     * @return 混排子级（空 list = 无内容）
     */
    List<ContentNode> children();
}
