# 指令帧与数据句柄

[数据库句柄与桥协议](../../database/bridge/README.md) 说明签发键、请求、逐桥授权和业务返回值。[跨端指令与回执](transport/README.md) 说明双向路由、会话切换、回执配对与退订。

## 后端与指令的分工

[BackendMethodRegister](../../../register_list/BackendMethodRegister.java) 在第一阶段按端和模块键选版。全部模组扫描完毕后，第二阶段只读取胜出类的指令声明并校验本端路径与对端转发入口。各端启动时将这份声明绑定到宿主创建的后端。落选类独有的路径从未登记，查询时返回 `UNKNOWN_COMMAND`。

[BackendRegistryImpl](../../../backend/BackendRegistryImpl.java) 按模块键保存句柄，负责初始化、查询、[绑定宿主](../../../backend/BackendBinding.java)和释放。直接查询与指令调用使用同一份句柄。

[CommandRuntime](../../../backend/command/CommandRuntime.java) 管理指令树、调用帧、订阅和跨端通道。同键替换模块时，在指令匹配锁内发布新句柄并禁用旧入口。已匹配的调用保留原方法和原句柄。

## 一次调用

1. [BackendRegistry](../BackendRegistry.java) 匹配完整模板并绑定业务参数。[分发器](CommandDispatcher.java) 固定[原调用者](CommandSource.java)和[调用信息](CommandContext.java)，先建帧，再核验入口、发起端和原绑定。内部调用和监听刷新各自建帧。客户端本地调用核对原界面，服务端从实际连接或宿主取得身份。
2. 指令通过 `frame.database().open(frame.identity(), key, request)` 申请句柄。指令系统持有调用帧，数据库只根据[身份证](../../database/identity/DatabaseIdentity.java)核验原绑定并在本人数据中筛选目标。申请只返回句柄，业务数据由各桥返回。
3. 在计算之前按桥取得获准范围。桥自行解释输入和输出，并在当前帧的隔离视图中工作。框架负责来源、授权边界和帧生命周期，桥负责校验业务数据及约束。
4. 指令系统的[帧存储](CommandFrameStore.java) 在根帧提交前统一复核已使用的桥、原身份和依赖版本。需要传输的同步结果须先确认可交付。完整发布后才通知监听者并向外返回成功回执。回写故障时停止分发，按原存储范围恢复已尝试的目标，禁止重复调用桥。

数据库不接收或保存指令帧。子指令继承原身份证，使用各自的暂存视图。异步回执只带原绑定和必要的复核依据，交付时直接复核，不为检查身份再建指令帧。

## 内部函数怎样修改数据

指令把数据库入口和自己持有的身份证交给内部函数。下面假设存储已经登记了移动桥，`request` 包含候选单位，`order` 是移动订单。

```java
// 指令方法内
return move(frame.database(), frame.identity(), request, order);
```

```java
private DataObject move(DataHandle.Access database, DatabaseIdentity identity,
                        DataObject request, DataObject order) {
    try (var handle = database.open(identity, "entity:selection", request)) {
        return handle.call("entity:movement", order);
    }
}
```

数据库先校验证件及目标归属。移动桥只对获准单位暂存订单。子调用成功后由父帧接管修改，根指令提交后才生效。关闭句柄不会提前提交。独立读取没有写事务，不能用来修改数据。

## 执行边界

- [ServerBackend](../../../backend/ServerBackend.java) 绑定服务器与数据库，签发本服调用来源。[ServerCommandDispatcher](../../../backend/command/ServerCommandDispatcher.java) 管理本服队列，最多保留 1024 个排队或等待回执的请求，每刻处理至多 64 个根请求，在完整请求之间检查 2 毫秒预算。
- 内部调用使用同端同步方法，根帧深度为零，最大深度 32，整棵调用树共用 1024 次子调用预算。并行模式下分支使用同一基线，并在主线程按输入顺序合并，不在工作线程并发访问世界。
- [DataHandleCheck](../../../../../../../../test/java/org/blackhuhu/commandsystem/api/DataHandleCheck.java) 验证授权筛选、旧桥失效、监听与关闭、串并行子调用、提交后动作和故障恢复。可用 `gradle --offline --no-configuration-cache dataHandleCheck` 单独运行。

## 子帧与批量授权

[CommandFrame](CommandFrame.java) 负责压栈、合并和丢弃。子指令继承原调用者和发起端，独立取得句柄。子帧成功只将暂存结果与复核依据交给父帧。子帧失败先丢弃自己的修改，再由父帧处理回执。

| 场景 | A、C 可指挥，B 无权 |
|---|---|
| 一个句柄同时申请 A、B、C | 移动桥只绑定 A、C，可以继续计算。没有可用桥时才因权限失败 |
| 通过 `call` 分别调用子指令 | 父帧可读取 B 的失败回执并跳过，也可调用 `propagate` 向上报告 |
| `callAll` 串行 | A 暂存，B 拒绝，C 不执行。本批随父帧丢弃 |
| `callAll` 并行 | 分支各自从相同父视图开始，跳过 B 并保留其拒绝回执，按输入顺序合并 A、C |

不允许跳过存储故障、分支数据冲突、根来源失效或预算耗尽。若提交时已合并结果依赖的授权丢失，整批停止发布，避免父帧使用无效的计算结果。只有根帧可以通过 `afterCommit` 等待提交后的动作。

Minecraft 世界访问和提交留在所属端主线程。调用来源跟随逻辑帧，不能依赖当前工作线程确定。
