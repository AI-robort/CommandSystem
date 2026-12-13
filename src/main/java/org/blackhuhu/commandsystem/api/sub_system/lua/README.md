# Lua 接口索引

通用接口沿用老项目 `Command_system` 的 `d6e555b`。调度和存档契约另对照本项目重置前的 `5337d63` 及本地备份 `backups/2026-12-12-before-reset/lua.zip`。已接入宿主扫描、异步回执监听、端内并行调度、文件网热更新和 Ref 入口索引。跨次恢复完整业务状态和重跑未完成调用仍是接口约定。

## 后端模块与下属函数

1. [LuaModule](LuaModule.java) 的实现以 `@BackendMethod(key = LuaModule.KEY, side = Side.COMMON)` 和类级版本登记在后端。本端通过 `backend.get(LuaModule.KEY, LuaModule.class)` 取得模块。
2. 下属宿主实现标注 `@LuaApiHost` 和类级版本。扫描时收集宿主声明，按宿主键选版。初始化时解析胜出宿主的 `@LuaCallable`，按端和函数路径选取唯一入口。实现方法可沿用接口的唯一同签名声明。
3. [LuaFunctionRegistry](lua_register/LuaFunctionRegistry.java) 提供本端的完整函数快照。[LuaAssembler](lua_assembly/LuaAssembler.java) 适配执行线程和逻辑端，装载成功后才发布核心。函数工厂在账号库创建前接收 `LuaModule`。

各个宿主分别注册、独立选版。具体类用 `@LuaApiHost` 引用各自的 `KEY`，接口方法用 `@LuaCallable` 指定各自的 `PREFIX`。某个前缀在本端没有可装配的函数时，核心不创建对应的脚本表。

| 下属宿主 | 注册键 | 执行端和线程 |
|---|---|---|
| [command](lua_host/CommandLuaHostRegistration.java) | `commandsystem:command` | 两端装配 `exec` 并沿用调用来源。控制包模板库尚未接入，`template` 会拒绝未装载的模板 |
| [flow](lua_host/FlowLuaHostRegistration.java) | `commandsystem:flow` | 两端装配 `sleep` 和 `await`，独立挂起和恢复当前调用帧 |
| [movement](lua_host/MovementLuaHostRegistration.java) | `commandsystem:movement` | 当前为接口。实现类声明 `clientOnly = true`，仅客户端装配，`position`、`surfaces` 在游戏主线程执行，`order`、`goals` 在 Lua 线程执行 |

## 协程等待

[FlowLuaHost](../../../auto_register/lua/FlowLuaHost.java) 通过函数工厂接收本端执行器。脚本在调用帧里直接等待，挂起期间让出工作线程，同一个 Ref 的后续调用继续排队。

```lua
flow.sleep(120)                         -- 至少等待 120 毫秒
flow.sleep(2, "ticks")                  -- 等待本端两个游戏刻
local reply = flow.await("ready", "cancelled")
```

时长须为非负整数。两种单位的零时长都会让出一次执行机会，恢复后返回 `nil`。从重置前默认按游戏刻等待的脚本迁移时，请显式传入 `"ticks"`。

`await` 的每个参数都是非空字符串事件键，第二个参数也表示键。Java 宿主用 `executor.onEvent(new LuaEvent("ready", snapshot, seq))` 广播，当前已登记的每个匹配帧都能取得该事件的数据。任一键命中即撤销本轮其余登记，没有数据时返回 `nil`。提前投递的历史事件不会补发。取消帧会清理等待与定时器。

## 数据变更与指令回执

[LuaSession](../../../subsystem/backend/lua/LuaSession.java) 为每个脚本来源保留独立环境和调用队列。客户端用 `LuaSession.open(DatabaseNetwork.clientBackend(), ref, renderContext)`，服务端用 `DatabaseNetwork.serverLua(player, ref)`。临时独立脚本可传空 Ref，普通客户端脚本可传空界面上下文。用 `session.run(source)` 提交脚本，结束使用时关闭会话。

`run(source)` 执行本次传入的源码字符串。需要跟随文件更新时，从同一会话调用 `instantiateFile`，见下节。

```lua
local result = command.exec(input)
local stop = command.exec(query, function(reply)
    if reply.code == "SUCCESS" then
        update(reply.data)
    end
end)
-- 页面不再需要结果时调用 stop()
```

单参调用等待一条回执。带回调的调用立即返回退订函数，重复退订安全。只有声明了 [DirtyMarkTransfer](../../database/DirtyMarkTransfer.java) 末参的只读查询才会随数据变化刷新。普通指令仍只执行一次，回调接收这一条结果。

其他 `@LuaCallable` 异步方法也遵循同一规则。只返回 `CompletionStage<T>` 的方法可附带函数接收一次结果。需要持续刷新时，声明同名重载并在 Java 末尾追加脏标记，将它传给实际的数据源。指令失败通过统一回执的 `code` 识别，普通异步宿主异常交付 `nil, message`。

1. [LuaCallable](lua_register/LuaCallable.java) 注册桥为每次监听单独保存原 Ref、值节点、版本和来源。Java 方法收到脏标记，脚本回调留在调用端。
2. 首次读取和登记同时进行。标记从净变脏时安排一次刷新。普通查询在重读前置净，读取和回调期间的新通知留到下一轮。文件网仍由其持有方按整组确认版本。
3. 连续置脏可以合并。每条实际回执都由原 Ref 按顺序执行一次回调，使用独立调用 ID。回调帧不复用发起帧的等待键，也不写入存档。
4. 退订、关闭页面或 Ref、替换目标版本、切换账号及断连会释放监听。迟到回执不能触发新回调。

## 文件入口与 refKey

入口接受 `command_system:`、`controlPack:`、`resource:` 或 `builtin:` 开头的[完整文件键](../file_web/README.md)。文件网异步读取入口和所有 import，成功后返回持有该根的 [LuaRef](lua_instance/LuaRef.java)。下例在宿主侧新建并复用同一实例，`session` 使用同一个账号和界面来源。

```java
String path = "command_system:lua/main.lua";
session.instantiateFile(path).thenCompose(ref -> {
    UUID refKey = ref.refKey();
    return session.instantiateFile(path, refKey);
}).thenAccept(sameRef -> sameRef.call("sample", ValueContainer.ofJava(3)));
```

省略 UUID 或显式传入 `null` 都会创建独立 Ref。传入仍存活的 `refKey` 返回原对象，不重复订阅，也不重置私有值。未知键、路径不匹配、切号、跨包或跨界面复用都会失败。最后一个使用者不再需要该实例时调用 `ref.close()`，显式关闭会注销这个键。

数据库模块 `lua_refs` 按本端的存储目录保存 `lua-refs.dat`，只登记 UUID、规范入口路径和控制包。正常保存后重开运行库，按原键重新装载当前文件，重建同一 UUID 的新实例。编号 `id()`、协程和业务变量不会由这份索引恢复。临时界面 Ref 不写入索引。

例如 `lua/main.lua` 可以通过相对路径导入同一文件根内的 `lua/lib/math_helper.lua`。

```lua
import "lib/math_helper.lua" as helper
count = 0
function sample(x)
    count = count + 1
    return helper.calc(x), count
end
```

在 `lua/lib/math_helper.lua` 中声明导出函数。

```lua
function calc(x)
    return x * 2
end
```

每个文件 Ref 用同一个脏标记订阅完整依赖图。主文件、直接和间接依赖的修改都会触发刷新。装载器沿文件网给出的子节点按依赖顺序构建候选版本。只有依赖换版时，父页复用旧闭包并换接线。源码编译失败、缺少文件或循环导入时保留旧版，可通过 `ref.updateError()` 查看原因。修复后自动重试，无需重新实例化。

## 核心与工作线程

每个服务端实例和每个客户端各有一个 [LuaKernel](lua_kernel/LuaKernel.java)、一个 Cobalt `LuaState` 和一个 [LuaExecutor](lua_executor/LuaExecutor.java)。单机游戏中的两端也各自独立。增加账号只增加库内状态，不增加核心或工作线程。

| 范围 | 持有的数据 |
|---|---|
| 逻辑端 | 核心、宿主函数表、并行工作池、一条 Lua 串行线程及调度配额 |
| [代码库](lua_code_library/LuaCodeLibrary.java) | 客户端一份，服务端每个账号一份。同库同页同版本只编译、初始化一次，闭包、顶层 local 和依赖缓存按库隔离 |
| [LuaRef](lua_instance/LuaRef.java) | 私有值树和按提交顺序排列的调用。队首挂起仍保留位置，终态清理后才放行下一帧 |
| [LuaFrame](lua_executor/LuaFrame.java) | 调用 ID、版本、值节点路由、等待和预算。取得现场后持有根协程、当前协程、调用栈及中断标志 |
| 工作线程 | 执行片段期间的当前帧引用，片段退出后解除绑定 |

[LuaExecutorImpl](../../../subsystem/backend/lua/LuaExecutorImpl.java) 把本端可用处理器数减一，限制在 2 到 8 之间，作为固定工作池大小。每个 Ref 只绑定一个会话。入口脚本、监听刷新和回调共用该会话的队列。不同会话可同时运行，同一会话挂起只让出线程，后续调用仍在它之后。各账号轮转，新调用与恢复帧交替取得工作线程。异步宿主回执按每次等待的独立键匹配，早到的回执等当前片段解除绑定后才生效。

会话绑定已有 Ref 时，首次执行由串行线程按版本分析导出闭包和依赖页，合并可写上值。不同 Ref 的私有计算可以并行。第一次实际访问共享上值前，[LuaSlice](../../../subsystem/backend/lua/LuaSlice.java) 暂停原协程，再从原指令串行继续。简单加减写回和可判定结束的辅助函数可以提前回池，其余访问保守执行到入口返回。共享段禁止等待、调用宿主或把私有值表及未发布的方法入口存入共享数据。违规、未捕获异常、取消和超限只回滚当前共享段。普通工作片默认 5 毫秒或 16,000 次 VM 检查，单次共享操作最多 50,000 次检查。

默认每端最多接收 65,536 个未完成请求，同时保留 1,024 个执行现场。服务端每个账号库最多占用 992 个现场，给其他账号留出 32 个。排队未取得现场的请求处于 `QUEUED`，挂起帧保留现场。需要库内没有活动片段的操作通过 `atBoundary(library, operation)` 提交。`currentFrame()` 只查询当前片段。旧的 `luaThread()` 仅指专用串行线程。

并行调度依赖技术文档 §7.2.1 的 Cobalt 0.9.9 Mixin。启动执行器时会校验 `LuaState`、`LuaThread` 和 `LuaInterpreter` 三个目标，缺少任意一个就拒绝启动。Gradle 的 `luaWatchCheck` 在独立 JVM 中加载同一份 Mixin 配置，使用真实 Cobalt 闭包和测试用 Ref 验证调度、换版与上值回滚。游戏内的 `runDatabaseClientCheck` 由 `src/test/gradle/database-client-check.gradle` 注册，客户端和集成服务端各开两个指令监听，逐轮检查并行回调、跨游戏刻恢复、游戏主线程调用及退订。

## 挂起与重启

同次运行中，等待命中后恢复原协程。游戏刻等待用 `delay(ticks)`，毫秒等待沿用 `schedule(frame, delayMillis)`。帧切换线程、挂起或恢复都不重置累计执行预算。

嵌套的 `beginAtomic()` 和 `endAtomic()` 只推迟普通时间片及已登记的等待，直到最外层退出。其间仍检查取消和硬预算。多个等待键中任一命中时，执行器撤销其余登记。唤醒不会在当前调用栈内重入。

当已有 Ref 在库的安全边界切换版本时，已接收的调用保留原版本和原值树，后续调用使用新版。旧版本监听失效后不再接收回执。Ref 请求平滑关闭后停止接收新调用，已接收的调用可以继续完成。显式关闭会话或强制销毁 Ref 会取消未完成的调用。

完整跨次恢复的接口设计见 [LuaCodeLibrary.snapshot()](lua_code_library/LuaCodeLibrary.java)。下列重跑约定尚未接入存档，当前自动保存的范围仅为文件入口索引。

- `refKey` 标识库内持久实例，`callId` 标识一次原始调用。运行期地址和等待键在重启后重建。
- `restore` 先校验并登记快照。后端就绪后，`replayPendingCalls` 用当前代码和原参数从入口重跑。容量不足时保留剩余请求，后续游戏刻再试。
- 每条已发送的指令按调用内的顺序和原文核对。已确认的回执可以复用，结果未知或原文不符时停止重发。脚本自己的计算和写入仍可能再次发生。

重置前的实现可从提交 `28dba7b` 查看单核心接入，从 `09cedba` 查看调度、存档写回和重跑修复。后续 `8a24869` 接入了临时界面实例。复验整套旧检查使用完整的 `source.zip`，其中包含 `lua.zip` 缺少的工程依赖和测试资源。

## 按功能查找

| 目录 | 职责和主要类型 |
|---|---|
| [lua_kernel](lua_kernel/LuaKernel.java) | `LuaKernel` 编译源码、创建闭包、安装函数 |
| [lua_runtime](lua_runtime/LuaRuntime.java) | `LuaRuntime`、`LuaServerRuntime` 管理代码库、实例与远程调用 |
| [lua_code_library](lua_code_library/LuaCodeLibrary.java) | `LuaCodeLibrary`、`LuaCodePage` 管理代码页、依赖与更新 |
| [lua_file](lua_file/LuaFileDetail.java) | `LuaFileDetail` 和嵌套的 `Source` 连接文件网与代码页 |
| [lua_instance](lua_instance/LuaInstance.java) | `LuaInstance.Version`、`LuaRef`、`LuaValueTable.Binding`、`UpdateResult` 描述共享模板、私有状态和更新结果 |
| [lua_executor](lua_executor/LuaExecutor.java) | `LuaExecutor`、`LuaFrame.State`、`LuaFrame.ExecutionContext`、`LuaEvent`、`LuaLimits` 描述调度、挂起和恢复 |
| [lua_register](lua_register/LuaApiHost.java) | `LuaApiHost`、`LuaCallable`、`LuaFunctionRegistry`、`LuaFunctionContainer`、`RunSide`、`RunThread` 定义宿主声明和执行位置 |
| [lua_assembly](lua_assembly/LuaAssembler.java) | `LuaAssembler` 按运行端适配并装配函数 |
| [lua_host](lua_host) | `command`、`game`、`inventory`、`movement`、`pack` 五组脚本函数及 `CommandRejectedException` |
| [lua_share](lua_share/LuaMailbox.java) | 兼容旧版的 `LuaMailbox`、`LuaMailboxEntry`、`LuaHeartbeat` 和 `LuaThreadHolder`，当前帧调度不使用邮箱 |
| [lua_system_variable](lua_system_variable/package-info.java) | `LuaSystemVariableSource` 订阅、首次同步与释放规则 |
| [lua_notification](lua_notification/NotificationToken.java) | `NotificationToken`、`WeakNotificationRegistry` 约定弱引用订阅生命周期 |
| [lua_value](lua_value/ValueContainer.java) | `ValueContainer` 和 `LuaValues` 负责普通 Cobalt 值与 Java 快照之间的转换 |

## 页面指令和公用参数

HTML 接口约定由 [PageLua](../html/tree/page/PageLua.java) 沿用所属 [RenderContext](../../gui_vm/RenderContext.java)，为每个作用域创建 [HtmlLua](../html/tree/page/HtmlLua.java) 调用入口。组件事件、本页函数及导入函数都由它向私有 Ref 提交调用。[LuaEventSource](../html/file/scope/LuaEventSource.java) 只保存编译时的事件声明。HTML 运行时尚未装配。

脚本通过已注册的 `command.exec(input)` 请求页面操作。函数的首个 Java 形参 `LuaFunctionRegistry.Context` 由宿主注入，提供调用 ID、来源端、Ref 和只读的 `GuiKey`。脚本只传指令文本，无需传入界面编号。

例如 A 和 B 加载同一页。A 发起的调用即使进入导入函数、挂起或切换线程，仍经 A 的 `RenderContext.execute` 投递。客户端指令处理器复核目标层后，按 `source.guiVmId()` 找到 A 的 [PageVm](../html/tree/page/PageVm.java)。A 关闭后返回 `UNAVAILABLE`，即使 B 在前台或复用了 A 的编号也不能改投 B。普通脚本没有界面来源，要求该来源的指令返回 `FORBIDDEN`。

## 迁移核对

下表记录首次迁入的 Lua 模块和 HTML 页面桥接接口，未计入后续新增的调度方法。原项目路径均相对于 `src/main/java/org/blackhuhu/command_system/`。按显式声明统计，重载分别计数，包含嵌套接口及默认方法。

| 原项目来源 | 已核对的范围 |
|---|---|
| `api/lua_api/` | 25 个源文件，含包说明。28 个类型、171 个方法，保留默认方法、静态工厂与兼容构造器 |
| `api/file_web_api/file_detail/LuaFileDetail.java` | 6 个节点方法和 2 个 `Source` 方法 |
| `api/html/tree/page/` 和 `api/html/file/scope/LuaEventSource.java` | 页面绑定、注册注解、6 个页面操作及事件源码载体 |
| 历史页面宿主 | 已撤销直接调用页面及按活动屏路由的接口，页面变更通过来源绑定的指令执行 |
| `api/notification/`、`util/enums/`、`util/LuaValues.java`、`api/command/CommandRejectedException.java` | 通知接口、执行端与线程枚举、值类型依赖和指令拒绝异常 |
| `auto_register/lua_api_host/` | 首次迁入 6 组共 30 个方法。撤销 7 个页面函数后保留 5 组共 23 个声明，指令执行改用调用上下文，物品工厂改用端级模块 |

原有 **27 个接口和 3 个注解** 共声明 **189 个方法**。这项统计包括上表中的嵌套接口，不重复计入从具体宿主类提取的方法。

## 与当前项目的衔接

- Cobalt `0.9.9` 随模组以游戏库形式加载。通过 `luaWatchCheck` 检查真实脚本与普通宿主，`runDatabaseClientCheck` 检查双端订阅和退订。
- 直接引用当前项目的 `WebNode`、`Stamp`、`DataValue` 和 `MarkPool`。显式空值按 `DataValue.isNull()` 判断。保留原来的 `RunSide.BOTH` 和 `RunThread` 语义。
- 旧项目通过 `LuaTrackedTable.rawValues` 解开跟踪表。当前值转换处理普通 Cobalt 表，后续接入跟踪表时须先在所属 Lua 线程取得底层数据。
