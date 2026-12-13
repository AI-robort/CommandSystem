/**
 * HTML 标签的无状态组件能力。
 *
 * <p>Component 由 RegisterComponent 注册；renderFactory 仅提供 SlotDraft 静态声明，
 * 包含职责键、共享方法键与激活条件，不烘焙当前值。更新器绑定当前实例的 ValueSource，
 * 真正绘制由注册的 RenderMethod 完成。声明未变时复用候选与绑定，状态变化不重建它们。
 *
 * <p>默认事件独立存储，Lua 显式事件后装覆盖。ScopeComponent 的类型身份仍决定分域，
 * 模板、代码页和 CSS 产物仍由文件层管理，不把运行期节点私有状态塞进共享组件。
 */
package org.blackhuhu.commandsystem.api.sub_system.html.file.component;
