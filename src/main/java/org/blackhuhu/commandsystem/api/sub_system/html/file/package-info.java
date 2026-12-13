/**
 * HTML 文件的解析输入和不可变编译产物。
 *
 * <p>一个文件可以声明 {@code <import>}、{@code <style>}、{@code <lua>}、
 * {@code <parameters>} 和 {@code <template>}。文件网管理实际路径和直接依赖。
 * {@link org.blackhuhu.commandsystem.api.sub_system.html.file.HtmlParser} 只切分本文件，
 * 保留模板内元素与文本的混排顺序，并提取事件和分域属性所需的原始声明。
 * 参数名单限定可由外部传入的业务字段，不拼入 Lua 源码。
 *
 * <p>{@link org.blackhuhu.commandsystem.api.sub_system.html.file.HtmlCompiler} 接收已解析模块、
 * 有序样式表和上一份成功快照，产出主模板、内部模板表、事件源码和 Lua 输入。
 * 片段重编时允许复用内容等价的模板。CSS 规则容器由引用方共享。
 * Lua 代码页由指定的运行库持有，物理文件节点不持有界面实例或 Ref。
 *
 * <p>依赖关系、模板树、样式和脚本分别核对版本。参数名单独立参与变更通知。
 * 编译失败须保留上一份完整快照，成功发布后通知消费者登记重载范围。
 * 更新帧和排布帧只写候选版本，渲染帧固定读取上次完整发布的结果。
 */
package org.blackhuhu.commandsystem.api.sub_system.html.file;
