/**
 * Lua 系统变量与外部数据的单向绑定。
 *
 * <p>Runtime 装配时按静态路径登记来源，如 item、camera.position、world.range。
 * Lua 脚本使用保留命名空间 __command_system.camera.position 等路径。
 * 编译前按 Lua 词法扫描本页实际引用；忽略注释、短字符串和长字符串，
 * 重复引用去重，不将 import 子页的需求合并到父页。扫描只记录需求，不建立订阅或读取世界。
 * 未知路径、命名空间动态索引／整体别名、保留命名空间被声明为 local／形参均明确拒绝。
 * 已选系统变量内部字段可按普通 Lua 方式读取。
 * 通用注册路径仍可使用单段参数模板；不执行用户函数来求参数。
 * 物品目录只注册 item，扫描到 __command_system.item 即确定目录需求；
 * __command_system.item[id] 的 id 是目录内部索引，可在运行时计算。
 *
 * <p>每代 LuaInstance.Version 冻结本页需求。Ref 创建私有值树之后，
 * 每个业务状态只订阅本节点版本所需来源，持有 token 并执行一次首次同步。
 * 无引用的页不创建系统变量订阅。系统变量在实例运行阶段读取，
 * 共享模板顶层初始化不能读取实例的系统数据。
 * 例如在函数体内读取；即使该函数尚未调用，实例也会按本页声明建立监听：
 * <pre>{@code
 * function cameraX()
 *     local position = __command_system.camera.position
 *     return position and position.x
 * end
 * }</pre>
 * HTML 可绑定 {@code __command_system.camera.position.x}；单独写在 HTML 属性中不算 Lua 声明。
 * 每次更新替换只读快照，Lua 保存的旧局部引用不会自动换成新快照，需要重新读取系统路径。
 *
 * <p>实际内容变化在所属 Lua 线程提交，复用业务值戳、字段绑定传播和 HTML 通知链。
 * 同值快照不推进戳。__command_system 及嵌套数据均只读，世界修改仍走 command。
 * 热更新成功后按新版本需求增删订阅，同一业务状态的未变订阅复用；
 * 失败保留旧订阅。节点退出拓扑、Ref 关闭或销毁后停止更新。
 *
 * <p>第一批 GUI 来源复用客户端已有同步：camera.position 是服务端确认的摄像机焦点位置，
 * 包含 x/y/z、sessionId、dimension；无有效摄像机时为 nil。
 * world.range 提供客户端当前 requestedViewDistance、requestedSimulationDistance、
 * viewDistance、simulationDistance、terrainDistance、projectionFarPlane；无世界连接时为 nil。
 * 这是客户端展示快照，不替代服务端 WorldDataFrame 的读取与授权契约。
 *
 * <p>物品缓存按 Ref 与缓存 UUID 隔离，目录只发布格子数，内容通知独立于 Lua。
 */
package org.blackhuhu.commandsystem.api.sub_system.lua.lua_system_variable;
