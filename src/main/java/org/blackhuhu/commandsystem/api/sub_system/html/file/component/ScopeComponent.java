package org.blackhuhu.commandsystem.api.sub_system.html.file.component;

/**
 * 自动分域组件标记。实现本接口的已注册标签，即使没有 scope 属性也是划分点：
 * 宿主留在父模板，内部内容进入独立模板，可声明已注册的分域属性。
 *
 * <p>不自动生成 scope id；没有显式 id 时使用 tag:序号位置键。
 * 本接口不创建 Root、不执行条件求值，也不持有运行期状态。
 */
public interface ScopeComponent extends Component {
}
