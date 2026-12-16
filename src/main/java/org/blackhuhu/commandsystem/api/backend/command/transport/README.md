# 跨端指令与回执

调用方继续使用 `backend.execute(input)`、`command.exec(input)` 或现有监听形式。选包的数据库请求和无人机的专用信号保持原样。下文的单位查询和通知仅为声明示例，联机探针在独立测试源集中注册。

## 如何决定发往哪一端

[方法上的 @Command.side](../../Command.java) 指定谁可以发起，[类上的 @BackendMethod.side](../../BackendMethod.java) 指定在哪里执行。注册桥按执行端选版，从胜出类读取[公开声明](CommandRoute.java)。调用端只读取声明和安装转发方法，独立服不加载客户端业务类。

| 调用端 | 执行端 | 调用路径 |
|---|---|---|
| CLIENT | CLIENT 或 COMMON | 客户端本地执行，可沿用原界面上下文 |
| SERVER | SERVER 或 COMMON | 服务端本地执行，沿用原始来源 |
| CLIENT | SERVER | 发给当前连接的服务端，由真实连接确认玩家 |
| SERVER | CLIENT | 只发给发起本次调用的玩家所绑定的客户端，缺少有效玩家目标时拒绝 |

例如服务端模块 `units` 的 `@Command(template = "unit status <id>", side = Side.CLIENT)` 允许客户端发起查询。客户端模块 `notice` 的 `@Command(template = "notice show <text:string>", side = Side.SERVER)` 允许服务器向指定玩家调用已公开的本地展示入口。客户端回执只能作为非权威输入，任何后续服务端修改都须重新开帧并通过数据库授权。

只有双方声明一致的入口可用。未知文本不自动发往对端，不能用较宽的参数分支代替失效的固定入口。手工注册的普通方法不会因此公开。跨端方法不能要求注入客户端的 `RenderContext`。服务端不得通过业务字段选择其他玩家、虚拟主体或系统身份，客户端不得借用当前前台界面。

## 从发送到回执

1. 网络宿主为一条真实的 PLAY 连接调用 [BackendRegistry.Networked.connect](../../BackendRegistry.java)。服务端下发 `Open`，客户端核对同一连接的数据库绑定。两端交换 `Catalog`，在各自的指令森林中保留校验一致的转发入口。单机客户端和集成服务端也走这条路径。
2. 调用端匹配完整模板，检查参数并固定原 GUI、Lua 等待项或本地调用者。转发桩调用 [CommandChannel.send](CommandChannel.java)，先登记等待项，再发送原始指令文本。只传一份原文，保留引号、数字和嵌套 JSON。等待项、调用帧、权限、数据句柄和回调留在本端。
3. 通道接收完整的 `Request` 后，检查会话、方向、请求编号和入口。客户端请求通过 [CommandDispatcher.Remote.executeRemote](../CommandDispatcher.java) 进入服务端队列。反向请求在客户端主线程执行，来源为当前服务端连接。接收端按自己的指令森林解析原文，实际命中的入口标识必须与请求一致。出队前被替换的入口不能执行。
4. 执行端独立建立[指令帧](../CommandFrame.java)，通过[数据句柄](../../../database/bridge/README.md)核验目标。同步结果在提交前校验整个回执能否编码。若根帧登记了 `afterCommit`，提交成功才启动动作，等待动作结束后只发一次结果。同步子调用不能等待对端，跨端没有共同的回滚范围。
5. 执行端通过原连接发送 `Reply`。调用端核对原连接、会话、发起方向、请求号和订阅号，校验完整回执后只完成一次等待。原界面、账号或 Lua 来源失效时丢弃迟到结果。Lua 调度器恢复原等待或排入回调帧，网络处理线程不直接调用 Lua。

例如一次查询返回以下内容。外层请求编号留在通道内，脚本直接取得 `result`，不会多套一层 `data`。

```json
{
  "code": "SUCCESS",
  "message": "",
  "data": { "health": 90 }
}
```

## 消息与监听

[CommandMessage](CommandMessage.java) 定义七种消息，共用 `sessionId`。每个会话有两个独立的请求编号空间，分别对应两个发起方向。分段传输编号、Lua 调用编号、指令帧编号与网络请求编号互相独立。

| 消息 | 方向 | 约定 |
|---|---|---|
| `Open` | 服务端到客户端 | 新连接、切号或切包产生新会话。代次、绑定版本只用于核对，未建号的连接仍可使用获准入口 |
| `Catalog` | 执行端到调用端 | 只发布明确允许对端调用的模板，按版本整批替换。替换方法须更换入口 ID |
| `Request` | 调用端到执行端 | 原文和入口 ID。单次调用的订阅号为 0，首次监听用本次请求号作订阅号 |
| `Reply` | 执行端到调用端 | 一次请求的最终结果。失败保留原错误码和公开消息，`data` 为显式空值 |
| `Dirty` | 执行端到调用端 | 按订阅号和递增变更序号通知刷新，不推送业务数据 |
| `Cancel` | 调用端到执行端 | 主动退订，停止后续刷新，释放原标记和句柄 |
| `Revoked` | 执行端到调用端 | 入口失效或权限撤销，终止原订阅和等待，不投递到同名新入口 |

例如初次监听发出请求 41，订阅号也是 41。若变更 1 先于回执到达，而回执只覆盖版本 0，先交付初次结果，再安排请求 42，订阅号仍为 41。若回执已经覆盖版本 1，忽略该通知。执行端在每次查询开始前记录已覆盖序号，查询期间的新变化留给下一轮。同一订阅最多一个在途查询。

- 只有声明 [DirtyMarkTransfer](../../../database/DirtyMarkTransfer.java) 末参的查询可建立远端监听。普通指令即使附带 Lua 回调，也只执行一次。伪造监听请求不能使修改指令执行。
- 两端各自持有本地标记。执行端只在首次成功后激活监听，初次失败撤销待激活项。调用端每次真正收到回执时回调一次，`Dirty` 本身不回调。每次刷新都复核原来源、原入口和原参数。
- 主动退订或来源关闭时先撤销本地投递，再通知对端。超时和关闭也要结束在途等待。不得因迟到的首次回执重新激活已关闭的监听。若执行端因权限或入口变化主动撤销，`Revoked` 只终止订阅和剩余等待，不得为已完成的请求再合成一条回执。

## 传输和异常

- 两个方向共用 [DataObjectCodec](../../../data/codec/DataObjectCodec.java) 和 [DataObjectTransfer](../../../data/transport/DataObjectTransfer.java)，按连接与方向隔离缓冲区。消息先转换为带种类标识的 DataObject，清单用条目列表表示，每个入口标识只允许出现一次。只传可公开、可编码的字段，禁止传输 Java 类名、方法、栈和可信身份对象。
- 相同会话、方向和请求号最多执行一次。重发必须保持入口、原文和订阅号一致。在途时共用执行结果，已完成时复用缓存回执。同号异文拒绝执行，不覆盖原请求。已淘汰的编号、已退订编号及旧会话不能重新建立请求。等待超时不自动换号重试。
- 发送回执或通知前复核原绑定和权限。若失去目标可见性，丢弃受影响的缓存数据并保留去重记录，返回 `FORBIDDEN`。无法安全重现历史回执时返回 `UNAVAILABLE`，不重新执行指令。
- 复用现有 [BackendRegistry.Code](../../BackendRegistry.java)。入口被替换返回 `COMMAND_DISABLED`，身份或方向错误返回 `FORBIDDEN`，参数错误返回 `INVALID_ARGUMENT`。通道未就绪、断连、限流及超时返回 `UNAVAILABLE`。内部编码故障返回 `INTERNAL`。超时或提交后动作失败时须另查业务状态，不能推断已经回滚。
- 每条连接的每个发起方向独立计数。单次输入上限 128 KiB，入口清单最多 4096 项。每刻入站处理至多 32 个新请求或缓存重发，每个方向至多 64 个在途请求和 256 个订阅，等待上限 30 秒。超过上限的调用返回 `UNAVAILABLE`，不会自动重试。
- 每个方向保留最近至多 256 条完成记录，输入与编码回执的合计预算为 4 MiB。超过历史预算的单条回执仍正常发送一次。记录淘汰后仍保留已处理编号的边界，旧编号不得再次执行。
- 指令使用独立的 `commandsystem:command` 双向 PLAY 载荷，每段最多 30 KiB。会话与数据库绑定分别调度，客户端提前收到握手时暂存最新一代及其清单，待本地绑定版本一致才启用。协商期间每 40 刻重发握手或清单，业务请求不跟着重发。

## 接入与验收

[BackendMethodRegister](../../../../register_list/BackendMethodRegister.java) 按端选版并扫描声明。[CommandConnection](../../../../network/command/CommandConnection.java) 绑定原玩家连接，[CommandLink](../../../../subsystem/backend/command/CommandLink.java) 管理清单和请求历史，[CommandWire](../../../../network/command/CommandWire.java) 负责完整消息与 DataObject 的转换。

`commandTransportCheck` 使用真实对象编解码并控制消息顺序，检查重发、同号异文、旧会话、超时、不可编码回执的提交保护和权限撤销。运行下列命令时请使用项目的 JDK 21 和 Gradle 8.8。

```text
gradle --offline --no-configuration-cache commandTransportCheck
gradle --offline --no-configuration-cache -I src/test/gradle/drone-network-check.gradle -PdroneClients=2 runDroneNetworkCheck
gradle --offline --no-configuration-cache -I src/test/gradle/database-client-check.gradle runDatabaseClientCheck
```

[联机探针](../../../../../../../../../droneNetworkCheck/java/org/blackhuhu/commandsystem/test/drone/RemoteGameProbe.java) 在双方分别通过 Lua 调用对端，核对分段回执、嵌套参数、权限拒绝、按账号隔离的数据监听及退订。Gradle 按玩家账号核对双方报告，专用测试指令不会打入正式模组。
