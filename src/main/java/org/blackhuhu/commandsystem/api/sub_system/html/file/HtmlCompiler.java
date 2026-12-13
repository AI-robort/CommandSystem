package org.blackhuhu.commandsystem.api.sub_system.html.file;

import org.blackhuhu.commandsystem.api.sub_system.html.css.CssRuleList;
import org.blackhuhu.commandsystem.api.sub_system.html.file.scope.LuaEventSource;
import org.blackhuhu.commandsystem.api.sub_system.html.register.HtmlRegister;

import java.util.List;

/**
 * HtmlCompiler —— 模板编译器：模块包 + 样式容器 → {@link CompiledFile}。
 *
 * <p>只编译 {@code template}：区域划分（显式 id、slot、import 块）→ 模板表 →
 * 节点树 → 事件函数列表；再把事件函数注入 {@code <lua>} 原文生成脚本输入，最后与
 * 主模板、id 模板表、tag 位置表及样式容器一起组装成产物快照。
 * {@code <parameters>} 白名单作为独立不可变元数据随快照发布，不注入 Lua 源码；
 * 校验字段确为 Lua 业务声明由随后指定 Runtime 的文件装载链路完成。
 *
 * <p>import 不在这里处理：它由上层交给文件网解析。样式也不在这里解析：调用方
 * 把编译好的 {@link CssRuleList} 传进来，容器对象由 Root 共享。
 * 代码页在明确指定的 Runtime 内由文件装载链路编译，本接口不创建或持有 Runtime。
 *
 * <p>编译器与解析器共用所属 HTML 模块已冻结的 {@link HtmlRegister}。
 * 先从模板及内层模板收集已登记的组件事件，按事件声明固定形参次序。
 * 同一声明在节点和文件中共用一个 {@link LuaEventSource}，模板别名不得造成重复注入。
 * 由 {@link LuaEventSource#functionKey()} 确定函数键，按 {@link LuaEventSource#params()}
 * 的顺序声明形参，末尾保留变参供输入快照使用。
 * 保留用户的 Lua 原文，在独立行依次追加函数，每个函数的结束标记另起一行。
 * 例如事件编号为 42，声明形参为 x、y 时，生成的代码如下。
 * <pre>{@code
 * _ENV["42"] = function(x, y, ...)
 *     selectAt(x, y)
 * end
 * }</pre>
 * <p>数字字符串键留给内联事件，和已有导出冲突时应报告文件及事件位置，不能静默覆盖。
 * 无显式 Lua 模块时从空源码开始。生成结果仅供运行库编译，不改写磁盘文件。
 * 注入、编译或依赖装载失败须保留上一份可用的事件与代码页。
 *
 * <p>实现不保存页面状态。增量编译时，只有同一位置的事件键、形参列表与函数体均未变化，
 * 才能沿用旧源码对象及编号。仅 CSS 变化时不重新取号，不推进 Lua 版本。
 */
public interface HtmlCompiler {

    /**
     * 编译一份分词结果。
     *
     * @param registry 所属客户端的 HTML 模块，查询组件、事件及其版本一致的元数据
     * @param parsed   分词结果，不为 null
     * @param cssLists 已编译的样式容器，只读、无 null；无样式时为空列表
     * @param previous 上一次成功产物，用于模板复用；首次编译传 null
     * @return 新的不可变产物快照，不为 null
     */
    CompiledFile compile(HtmlRegister registry, ParsedFile parsed, List<CssRuleList> cssLists, CompiledFile previous);
}
