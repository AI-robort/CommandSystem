# Lua 方法与 LuaRef

**业务方通过数据库句柄取得 Ref，之后所有 Lua 函数调用都从这个 Ref 发起。** 扩展作者可以把 Java 方法注册成 Lua 函数，供脚本调用。

本文记录设计需求。项目已有数据库句柄、自动注册、存档、启动清单和异步停止机制。Lua 函数注册、实例管理、文件网和运行调度尚待实现。

## 对外接口与内部分工

Lua 模块只有以下两个接口需要人工定稿并放入只读目录。

| 使用者 | 只读接口 | 对外职责 |
| --- | --- | --- |
| 调用 Lua 的业务方 | [`luaRef`](../../../src/main/java/org/blackhuhu/commandsystem/api/zzz_read_only_interface/subsystem/lua/luaRef.java) | 代表一个已经取得的 Lua 实例。业务方持有它，直接通过它调用该实例的函数并取得结果 |
| 向 Lua 提供 Java 函数的扩展作者 | [`LuaFunction`](../../../src/main/java/org/blackhuhu/commandsystem/api/zzz_read_only_interface/subsystem/lua/LuaFunction.java) | 约定脚本调用已注册 Java 函数时，Java 方法如何取得本次运行帧、参数并异步交付返回值 |

**Java 调用 Lua。** 业务方沿用现有的数据库句柄和数据桥，向当前账号的 `lua_instance` 请求 Ref。取得 Ref 后，后续函数调用无需再次提交文件路径，也无需直接操作 Lua 注册表、后端或调度器。

**Lua 调用 Java。** 各模块可以在自己的 Lua 函数类中声明供脚本调用的 Java 方法。项目复用 [AutoRegistry](../../../src/main/java/org/blackhuhu/commandsystem/api/zzz_read_only_interface/AutoRegistry.java) 和 [AutoRegistryHandler](../../../src/main/java/org/blackhuhu/commandsystem/register_list/AutoRegistryHandler.java) 的自动注册流程，将按约定标记的方法登记到 Lua 注册表。脚本以 Lua 函数的形式调用它们。扫描阶段只登记声明，不执行函数或创建 Ref。

Lua 注册表在内部提供按文件路径创建 Ref 的能力。Java 函数注册接口只面向扩展作者，创建入口留在模块内部。句柄、注册表和后端沿用项目已有机制，无需为它们另设 Lua 专用的只读接口。

### 独立的 LuaFrame

[LuaFrame](../../../src/main/java/org/blackhuhu/commandsystem/api/subsystem/lua/LuaFrame.java) 与 [CommandFrame](../../../src/main/java/org/blackhuhu/commandsystem/api/backend/CommandFrame.java) 一样单独维护。两个只读接口仍由人工定稿。每次通过 Ref 调用 Lua 函数时创建一个运行帧。脚本调用注册的 Java 函数时，运行时单独传入当前 `LuaFrame`，不占 Lua 实参位置。

`getCallId()` 标识一次 Lua 函数调用。同一个 Ref 调用两次函数，`luaID` 相同，两个 `callId` 各自独立。由指令发起时保留原指令帧，直接调用 Ref 时允许没有关联的指令帧。挂起和唤醒由调度器管理。

```java
public interface LuaFrame {
    UUID getCallId();
    luaRef getRef();
    Optional<CommandFrame> getCommandFrame();
}
```

### 多参数与多返回值

Java 调用 Lua 和 Lua 调用 Java 都按位置传递 `List<ValueContainer>`，异步返回 `CompletionStage<List<ValueContainer>>`。数据库句柄仍通过 `DataObject` 交付 Ref，后端指令仍按原协议返回 `DataObject`。以下只列出函数调用部分的声明草案。

```java
// luaRef
CompletionStage<List<ValueContainer>> call(String function, List<ValueContainer> args);
CompletionStage<List<ValueContainer>> call(CommandFrame frame, String function, List<ValueContainer> args);
CompletionStage<List<ValueContainer>> call(List<String> imports, String function, List<ValueContainer> args);
CompletionStage<List<ValueContainer>> call(CommandFrame frame, List<String> imports,
                                           String function, List<ValueContainer> args);

// LuaFunction
CompletionStage<List<ValueContainer>> function(LuaFrame frame, List<ValueContainer> args);
```

外层列表的长度就是实参或返回值的实际个数。按 Lua 实际交付的数量逐项转换，保留中间和末尾的 `nil`。每个位置都有一个 [ValueContainer](../../../src/main/java/org/blackhuhu/commandsystem/api/zzz_read_only_interface/data/ValueContainer.java)，其中 `value.current().isNull()` 表示显式 `nil`。禁止用 Java `null` 占位。缺少转换器时应报告对应位置的转换错误，不能跳过元素或替换成 `nil`。

| Lua 返回语句 | 列表长度 | 各位置的内容 |
| --- | --- | --- |
| `return` | 0 | 空列表 |
| `return nil` | 1 | 一个显式空值 |
| `return 7, nil, 9, nil` | 4 | 第 2、4 个容器都是显式空值 |
| `return {7, 9}` | 1 | 一个容器承载整张 Lua 表 |

## 从文件路径取得 Ref

**每个 Ref 都有一个 `luaID`。** 调用方可以在申请时指定，省略时由 Lua 系统自动生成。当前账号下，同一时刻一个 `luaID` 只对应一个有效 Ref。Ref 对外只提供这一个实例标识，无需再提供 `getUUID()`。

建议只读接口的声明为 `String getLuaID();`。无论 ID 来自哪里，调用方都能直接取得它。只要原 Ref 仍有效，同一账号用这个 ID 和相同入口路径再次申请，就能取回原 Ref。

调用方通过[数据库句柄](../三大功能/数据库.md#句柄方法)传入 Lua 入口文件路径，可以同时指定 `luaID`。句柄将请求和本次授权的账号节点交给本端共享的 `lua_instance`。按现有 [DataHandle](../../../src/main/java/org/blackhuhu/commandsystem/api/zzz_read_only_interface/database/DataHandle.java) 契约，签发只返回句柄。实际取 Ref 的操作通过数据桥执行，异步返回的 `DataObject` 在本端携带 [luaRef](../../../src/main/java/org/blackhuhu/commandsystem/api/zzz_read_only_interface/subsystem/lua/luaRef.java) 接口引用。

| 本次请求 | `lua_instance` 的处理 | 调用方取得 |
| --- | --- | --- |
| 只给文件路径 | 每次都生成一个当前账号下未被占用的 `luaID`，再新建实例 | 新 Ref，私有状态独立 |
| 当前账号已有该 `luaID`，入口路径相同 | 取回已有实例，保留其私有状态 | 原 Ref |
| 当前账号已有该 `luaID`，入口路径不同 | 先销毁旧路径的 Ref，再按新路径创建实例并绑定原 `luaID` | 新 Ref，私有状态独立 |
| 给出路径和 `luaID`，当前账号没有对应实例 | 用指定的 `luaID` 创建并登记实例 | 新 Ref，后续可按该 ID 取回 |

**文件网复用与 Ref 复用分别判断。** 取 Ref 的数据桥先让 `lua_instance` 按上表判断能否复用实例。需要新建时，按以下顺序处理。

1. 将入口路径交给 Lua 注册表的内部创建入口。它从数据库取得可用的文件网和代码页。缺少时从入口文件出发，按 [`import` 依赖](文件系统.md#静态建图方法)构建文件网，准备所需的代码页。
2. 创建流程可以调用 [Lua 后端](../三大功能/后端.md#上级后端方法)生成 Ref，使脚本能够使用已注册的 Java 函数。此时还没有业务方的函数调用，不创建对应的运行帧。
3. 创建成功后，将 Ref 放入当前账号的 `lua_instance` 节点运行态。用本次指定或生成的 `luaID` 登记实例，再由数据桥把 Ref 返回给调用方。这里保存的是运行中的实例，写入世界存档的内容遵循[分工与存档](#分工与存档)。

因此，取 Ref 的桥不能按文件路径[烘焙](../三大功能/数据库.md#烘焙方法)并复用上次返回的 Ref。即使连续两次使用同一个句柄，只要两次取实例都没传 `luaID`，就应分别创建 Ref。

```mermaid
flowchart TD
    caller["调用方提供 Lua 文件路径和可选 luaID"] --> handle["调用数据库句柄中的取 Ref 操作"]
    handle --> lookup{"调用方指定了 luaID 吗"}
    lookup -->|有| found{"当前账号已有该 Ref 吗"}
    found -->|有| same{"入口路径相同吗"}
    same -->|是| existing["取回原 Ref"]
    same -->|否| destroy["销毁旧 Ref 及其运行中和挂起的帧，通知原调用方"]
    lookup -->|没有| assign["为当前账号生成新的 luaID"]
    assign --> factory["Lua 注册表按入口路径发起创建"]
    found -->|没有| factory
    destroy --> factory
    factory --> web{"已有可用文件网吗"}
    web -->|有| reuse["复用文件网"]
    web -->|没有| create["读取入口和依赖，建立文件网"]
    reuse --> code["在数据库内取得代码页"]
    create --> code
    code --> fresh["Lua 后端生成 Ref"]
    methods["各模块标记的 Java 方法"] --> scan["自动注册到 Lua 注册表"]
    scan -->|提供脚本可调用的函数| fresh
    fresh --> store["当前账号的 lua_instance 按 luaID 登记 Ref"]
    existing --> result["将 Ref 返回调用方"]
    store --> result
    result -->|调用 Ref 上的函数| backend["Lua 后端创建本次运行帧"]
    backend --> owner["所属 Ref 持有该帧"]
    owner --> dispatch["后端按 Ref 轮转，不同 Ref 可并行"]
    owner -->|仍有效且需要恢复| snapshot["数据库按 Ref 保存可恢复的帧记录"]
```

例如，同一账号连续四次请求 `ai/patrol.lua`。前两次省略 `luaID`，得到自动分配了不同 ID 的 A 和 B。第三次指定此前不存在的 ID，得到 C。第四次再用同一个 ID，取回 C。入口和依赖未变时，四次请求共用一张文件网，得到三个实例。此时还没有函数运行帧。随后通过 C 调用两次巡逻函数，才会产生两份独立的运行帧。

如果再用 C 的 `luaID` 请求 `ai/guard.lua`，`lua_instance` 先销毁 C，再按新路径创建 D。此后用这个 ID 和 `ai/guard.lua` 取回的是 D。A 和 B 仍可使用 `ai/patrol.lua` 的文件网，其他账号的同名 ID 也不受影响。

## 一个实例与一次调用

- **LuaRef** 是一个脚本运行实例，持有自己的私有状态，以及名下排队、运行中和挂起的帧。共用同一份源码的多个 Ref 各自管理自己的帧。
- **运行帧** 表示对某个 Ref 的一次函数调用。Lua 后端创建帧后，立即把它登记到发起调用的 Ref。后端负责调度和执行，帧在等待、唤醒或切换工作线程时仍归原 Ref。调用结束后，由该 Ref 移除对应的活动帧。
- **账号** 决定 Ref 和运行帧的归属。服务端按账号 UUID 取得原来的 `DataTable`。玩家断线后常驻任务继续运行，切号也不会把原账号的任务转给新账号。

**关服时，数据库还要保存仍在运行的指令帧所需的恢复数据。** 对于由指令发起的 Lua 调用，保存时要能将[指令帧](../三大功能/后端.md#指令帧)的调用上下文、Lua 运行帧和所属 Ref 关联起来。按账号和 `luaID` 找到所属 Ref，再按 `callId` 区分该 Ref 下的各次调用。保存范围和恢复方式见[关服与最后一份快照](#关服与最后一份快照)。

### 自动生成 luaID 的 Ref

**只要外部仍持有这个有效的 Ref，就要在内存中保留它的私有数据。** 最后一帧结束后，调用方可以继续用手里的 Ref 调用函数，读取上一次调用留下的状态。此时若只传同一路径再次申请，Lua 系统会生成另一个 `luaID`，返回独立的新实例。

对创建时由系统自动分配 ID 的 Ref，是否写入世界存档只看它有没有需要跨重启恢复的运行帧。普通保存和关服保存遵循同一规则。

- **有待恢复帧时**，保存这些帧和恢复执行所需的私有状态，即使外部已经放下了这个 Ref。
- **没有待恢复帧时**，不为该 Ref 写入存档。若之前保存过，最后一个待恢复帧结束或取消时移除该 Ref 的恢复记录。清理记录时保留外部仍持有的实例及其私有数据。

## 按 Ref 公平调度

**不同 Ref 可以并行执行。同一个 Ref 可以同时持有多帧，但同一时刻最多只有一帧执行。** 当前帧挂起或用完时间片后，其他就绪帧即可取得该 Ref 的执行权，无需等前一帧的函数返回。

### 执行权与时间分配

1. **按 Ref 轮转。** 每个逻辑端的 Lua 后端使用共享工作线程池。调度器维护就绪 Ref 队列，每个 Ref 维护自己的就绪帧队列。调度器先选 Ref，再从它名下取一帧。每轮给各就绪 Ref 相同的执行额度，一个 Ref 在调度器队列里最多占一个位置，名下所有帧共用这份额度。
2. **同一 Ref 独占执行权。** 工作线程取得 Ref 的执行权后才能运行其中一帧。当前片段退出并解除执行上下文绑定后，才可交还执行权。即使其他线程空闲，也不能同时进入同一个 Ref。
3. **允许换线程续跑。** 每一帧保留自己的协程、调用栈和局部变量。恢复时，取得执行权的工作线程从该帧的暂停位置继续。这个约定适用于同一次游戏运行，跨存档重启时的执行起点见[待定的恢复规则](#待定的恢复规则)。
4. **保留账号隔离。** 账号决定实例归属和存档。当前不按账号限制 Ref 数量，也不按账号划分执行时间。单人游戏同样执行时间片规则。

例如只有一条工作线程，Ref A 有 100 帧就绪，Ref B 只有 1 帧就绪。即使 A 先提交了全部调用，B 也应在 A 用完这一轮的执行额度后获得机会。若有两条空闲工作线程，A 和 B 可以各运行一帧。

后续 HTML 界面中，**每个文件节点各自持有一个 Ref**。一个界面有 100 个文件节点，其中 2 个有就绪帧，其余 98 个空闲或等待回包时，只有这 2 个 Ref 参与调度。

### 运行、挂起与唤醒

```mermaid
flowchart TD
    call["调用 Ref 上的函数"] --> ready["帧进入所属 Ref 的就绪队列"]
    ready --> rotate["Ref 空闲且未入队时，加入就绪 Ref 队列"]
    rotate --> pick["后端轮转到该 Ref，取得执行权"]
    pick --> run["取一帧，执行一个片段"]
    run --> release["退出片段，解除绑定并交还执行权"]
    release -->|时间片耗尽| ready
    release -->|需要等待| wait["原 Ref 保留挂起帧，释放工作线程"]
    wait -->|事件、计时器或异步结果到达| ready
    release -->|完成或失败| done["向调用方交付结果，移除活动帧"]
    release -->|还有其他就绪帧| rotate
```

| 当前帧让出执行权的原因 | 当前帧何时可以再执行 | 同 Ref 的其他帧 |
| --- | --- | --- |
| 时间片耗尽 | 在指令检查点暂停，回到本 Ref 的就绪队尾，下一次轮到它时续跑 | 已就绪的帧可以先运行，长循环不能反复抢占队首 |
| 等待事件、计时器或异步回包 | 进入挂起状态，等待条件满足后重新排队 | 可以继续运行，即使等待一直没有结束 |
| 函数返回、失败或调用取消 | 本次调用结束，不再排队 | 继续参与调度 |
| [销毁整个 Ref](#销毁-ref) | 所属帧全部终止，迟到的唤醒无效 | 一并终止，其他 Ref 不受影响 |

**唤醒只恢复就绪状态。** 如果回包到达时同一 Ref 的另一帧还在执行，被唤醒的帧要等待执行权。如果回包早于当前片段退出，先记录结果，待该片段退出后再入队。一次等待只接受一次有效唤醒，重复回包不能让同一帧执行两遍。

**时间片由执行器检查。** 即使 Lua 函数持续循环且不主动让出，也要在额度耗尽后交还执行权。Lua 指令检查点无法打断已经阻塞的 Java 方法，可能阻塞的宿主调用应异步交付结果，让 Lua 帧挂起等待。

### 同一 Ref 的两帧如何交错

例如同一 HTML 文件节点的帧 A1 等待服务器回包，帧 A2 处理新的点击。两帧各自保留局部变量，共享这个 Ref 的私有数据。

| 时机 | 帧 A1 | 帧 A2 | Ref 中的共享值 |
| --- | --- | --- | --- |
| A1 发出请求 | 局部变量 `saved = 40`，写入共享值后挂起 | 就绪 | 1 |
| A2 处理点击 | 等待回包，不占线程 | 共享值加一，返回 2 | 2 |
| 回包到达 | 重新就绪，轮到后执行 `saved + 共享值`，返回 42 | 已完成 | 2 |

挂起期间，其他帧可能已经改变 Ref 内的数据。恢复后如果操作依赖先前读到的状态，应重新检查条件。不同 Ref 访问同一份可变数据时，还要对共享部分单独做并发控制，例如将同一库存的检查和扣减作为一次不可分割的操作。等待异步结果时不持有共享数据的访问权。

工作线程池大小、时间片长度、积压帧上限及跨 Ref 共享数据的具体保护方式待定。

## 销毁 Ref

**销毁 LuaRef 时，一并销毁它名下所有运行中和挂起的帧。** 同一账号用相同 `luaID` 更换入口路径时，也先对旧 Ref 执行这条规则。

1. **停止执行。** 将该 Ref 移出调度，名下排队的帧不再启动，运行中的帧终止执行，挂起的帧解除等待。后续唤醒信号或迟到的异步结果都不能让这些帧继续运行。
2. **通知调用方。** 每个被销毁的帧都向自己的原调用方返回一次 `luaRef已销毁` 错误。已经完成的调用保留原结果。换路径时，申请新 Ref 的请求仍按新路径处理。
3. **清理恢复记录。** 从待恢复记录中移除这些帧，普通保存和关服保存都不再写入，重开世界后也不恢复。即使新 Ref 复用了同一个 `luaID`，旧帧也不能交给它执行。

例如 C 有一帧正在巡逻，另一帧正在等待指令回包。销毁 C 时，两次调用各收到一次 `luaRef已销毁`。之后即使回包到达，也不会唤醒旧帧。与 C 共用文件网的其他 Ref 继续运行。

## 分工与存档

| 归属 | 运行时持有 | 随世界保存 |
| --- | --- | --- |
| 系统账号的 [StartupPlan](../../../src/main/java/org/blackhuhu/commandsystem/api/database/storage/StartupPlan.java) | 本世界需要主动恢复的存储清单 | 账号 UUID 和分层存储键路径 |
| 数据库内的文件网和代码页 | 从入口取得脚本、依赖和可复用的代码页 | 保留重建所需的逻辑来源。选包身份由控制包存储负责 |
| 每个账号的 Lua 节点 | 节点持有的 `luaID` 与 Ref 的对应关系 | 为各 Ref 分配子节点，由账号表统一保存已提交的快照 |
| 每个 LuaRef | 本实例的私有状态、全部活动帧和最近一次稳定快照 | 在本实例记录下保存需要恢复的帧、进度和关联指令上下文 |
| Lua 后端和调度器 | 就绪 Ref、执行额度和工作线程当前执行的帧 | 重启后按各 Ref 恢复的帧重新调度，无需恢复原工作线程 |

Lua 存储沿用 [DataStorage](../../../src/main/java/org/blackhuhu/commandsystem/api/database/storage/DataStorage.java)。同端只创建一个公共存储实例。账号私有的 Java 运行对象通过 `node.putLocal` 交给本账号节点持有。长期任务使用账号生命周期提供的节点，桥的临时节点在调用完成后失效。持久任务和启动清单通过服务端的[世界存档](../三大功能/数据库.md#世界存档)写入主世界的 `data/commandsystem_accounts.dat`，按账号 UUID 和完整存储路径隔离。客户端缓存不承担世界重开后的任务恢复。

### 保存哪些数据

**持久 Ref 的记录要能回答三个问题。** 重建哪个实例、从哪里取得脚本、还有哪些工作需要继续。下表列出建议内容，字段名和编码格式待定。

| 记录 | 建议内容 | 恢复时的用途 |
| --- | --- | --- |
| 实例身份 | `luaID` 及其来源（自动生成或调用方指定） | 把私有状态和待运行帧关联回同一个实例，区分使用相同脚本的不同 Ref |
| 脚本入口 | 文件逻辑键或控制包身份、功能键及所需的版本信息 | 根据来源重新取得源码和依赖，避免依赖旧机器的绝对路径 |
| 私有状态 | 需要跨次保留的普通值、表和业务进度 | 初始化新 Ref 的私有数据 |
| 未完成调用 | 所属 Ref、调用标识、入口函数、参数，以及恢复所需的进度或等待条件 | 识别要重新调度的工作，避免重复派发已完成任务 |
| 关联的指令帧 | 调用方身份、指令与运行帧的对应关系，以及继续该指令所需的上下文 | 恢复原调用归属，同一 Ref 的多次调用仍能区分 |

同一个账号可以在换路径后复用 `luaID`。保存和恢复时要区分该 ID 先后绑定的实例，避免把旧 Ref 的私有状态或未完成调用交给新 Ref。

以上信息应来自同一个安全暂停点。Lua 模块将可恢复字段提取成独立的 `DataObject`。运行中的 LuaRef、LuaState、函数闭包、协程调用栈、工作线程、网络连接和未完成的 Java 异步对象都不直接写入世界存档。现有 [LuaSnapshot](../../../src/main/java/org/blackhuhu/commandsystem/util/data_object/snapshot/LuaSnapshot.java) 可以复制普通 Lua 数据，[StorageSnapshot](../../../src/main/java/org/blackhuhu/commandsystem/database/table/StorageSnapshot.java) 要求整份世界快照可编码。

## 运行期间与普通保存

1. 创建需要跨世界重启继续运行的任务时，运行帧管理方在系统表的 `commandsystem:startup` 中登记该账号所需的存储。一个账号的多个 Ref 可以共用同一条登记。
2. 取 Ref 的桥在交付 Ref 后结束。之后调用函数时由 Lua 后端接管运行帧，常驻任务不会长期占用取 Ref 的桥，普通保存使用各 Ref 已提交的快照。
3. 后端让帧到达安全暂停点，有待恢复帧的 Ref 将私有状态和这些帧一起整理为稳定快照，调用各自的 `refNode.put(snapshot)`。账号表在普通保存时统一处理[已提交的节点快照](../三大功能/数据库.md#提交与统一保存)，无需重建所有 Ref 的快照，也不触发 `stop()`。
4. 任务完成、明确取消或因[销毁 Ref](#销毁-ref)而终止后，从待恢复记录中移除。对[自动生成 luaID 的 Ref](#自动生成-luaid-的-ref)，最后一个待恢复帧结束时要移除整个存档节点，避免下一次保存沿用旧快照。该账号最后一个依赖某条路径的任务结束时，才撤销该路径的启动登记。

例如某个账号的脚本依赖当前控制包，假设 `lua_instance` 直接登记为顶层存储，启动清单可按下列方式登记。`accountUuid` 是服务端账号 UUID。

```java
plan.require(systemNode, accountUuid, "root_file", "control_pack");
plan.require(systemNode, accountUuid, "lua_instance");
```

各级存储键分别传入。重复登记同一路径只会产生一项目标，清单不为任务计数。最后一个依赖者结束时才调用对应的 `plan.remove(systemNode, accountUuid, ...)`。意外中断或正常关服时暂停的任务仍需要恢复，保留它们的登记。

## 世界重开后的重建顺序

有待恢复任务的账号即使没有玩家登录也要恢复运行。没有待运行任务的账号保留懒加载。例如同一账号的 A 和 B 的 `luaID` 都由系统生成，A 有待恢复帧，B 只有界面持有的私有数据。启动清单为该账号登记一次 Lua 存储。重开后调度器恢复 A 的任务，存档中没有 B 的记录。

```mermaid
flowchart TD
    world["恢复账号表和存储快照"] --> plan["初始化系统表的 commandsystem:startup"]
    plan --> pack["账号甲 · root_file → control_pack"]
    plan --> luaA["账号甲 · Lua 节点"]
    plan --> luaB["账号乙 · Lua 节点"]
    pack --> ready["等待全部目标的 init 结束"]
    luaA --> ready
    luaB --> ready
    ready --> start["初始化成功的账号调用 start(node)"]
    start --> source["按保存的来源准备文件网和代码页"]
    source --> ref["沿用存档中的 luaID 重建 Ref，恢复私有状态"]
    ref --> frame["各 Ref 恢复自己的帧和关联的指令上下文"]
    frame --> run["有就绪帧的 Ref 重新参与公平调度"]
```

1. **找账号。** 世界就绪后只从系统表读取一份启动清单。数据库直接按账号 UUID 找表，包含没有玩家绑定的账号。系统入口负责指定目标，恢复后的任务仍归原账号。
2. **读回记录。** Lua 存储在 [`load(node, initial)`](../三大功能/数据库.md#存储初始化数据) 中取得当前账号节点，通过 `childKeys()` 定位已保存的 Ref 分支。这里先整理需要重建的 Ref 和任务，避免在初始化期间执行脚本或请求尚未就绪的自身实例。
3. **统一启动。** [StorageStartup](../../../src/main/java/org/blackhuhu/commandsystem/database/table/StorageStartup.java) 等所有指定目标完成初始化后，在服务端主线程调用成功账号的 `start(node)`。此时可以使用已经初始化的依赖。Lua 存储将重建工作交给调度器并及时返回。各模块只依赖彼此已完成账号节点加载，不要假定对方的 `start(node)` 已执行。
4. **重建并运行。** 按持久记录定位入口。控制包脚本依据[控制包清单](控制包.md#按逻辑端和功能键查路径)确定包根和内容路径，涉及多文件依赖时衔接[文件网设计](文件系统.md#后续阶段的文件网)。取得并校验代码页后，沿用存档中的 `luaID` 重建 Ref，恢复私有状态和账号内的映射。自动生成的 ID 也保持原值。把同一实例的未完成调用重新关联到这个 Ref，再交给后端继续执行。玩家无需登录。
5. **防止重复。** 普通读取、手动更新、玩家重连、切号和重复加载账号绑定都不再次触发这一轮 `start(node)`。即使清单仍列有某个账号，读回的记录里没有未完成任务时也无需启动脚本。

已删除的账号直接跳过。某个账号的目标初始化失败时，数据库跳过该账号本轮启动，其他账号继续恢复。脚本入口缺失、依赖加载失败或版本不兼容时，建议保留原记录并报告账号、Ref 和失败原因，待重建成功后再交给调度器。

## 关服与最后一份快照

正常关服时，仍有效的 Ref 暂停并保存需要继续的调用。已经因销毁 Ref 而终止的帧不参与这次保存。

1. 数据库停止接受新调用，在独立的虚拟线程上调用已绑定账号节点的 [`stop(node)`](../../../src/main/java/org/blackhuhu/commandsystem/api/database/storage/StorageLifecycle.java)。Lua 调度器停止接收新任务，让运行帧到达安全暂停点，收集最后一份一致快照。涉及游戏世界的操作投递到对应的主线程。
2. 对需要恢复的运行帧，将 Lua 调用进度、关联的指令上下文和 Ref 私有状态组成一份稳定快照，调用 `refNode.put(snapshot)`。ID 由系统生成且没有待恢复帧的 Ref 跳过提交。提交完成后再完成 `stop(node)` 返回的 `CompletionStage<Void>`。账号表统一保存已提交的节点，Lua 模块无需等待写盘。
3. **同一批存储共用 5 秒停止期限。** 表丢弃超时存储尚未保存的变更，沿用上次成功保存的快照。没有旧快照时保持缺失。其他正常存储继续保存。迟到的结果不能覆盖已经完成的存档。

例如世界保存时任务进度为 37，关服时已运行到 42。若调度器及时交付进度 42 的快照，下次重建就能读到 42。若停止超时，本轮仍保留 37。脚本从何处继续执行，取决于后续确定的恢复规则。

## 待定的恢复规则

- **自动生成规则。** 系统生成的 `luaID` 采用什么格式？生成时要避开当前账号的已有 ID，包括尚未加载的存档记录。
- **帧的关系。** 现有 [CommandFrame](../../../src/main/java/org/blackhuhu/commandsystem/api/backend/CommandFrame.java) 提供调用身份和异步子指令入口。Lua 运行帧与指令帧如何关联、直接从 Ref 发起的调用是否也创建通用指令帧、哪些上下文需要随帧持久化，仍需细化。
- **执行起点。** 未完成调用是携带原参数从入口重跑，还是由脚本声明业务进度并从指定步骤继续？需同时约定如何避免重复扣除资源、生成实体等副作用。当前不承诺恢复到原 Lua 指令位置。
- **持久范围。** 由调用方指定 `luaID` 的 Ref 在没有待恢复帧时是否保存私有数据？哪些私有值、排队任务和等待条件需要跨次保留？依赖旧连接或旧回包的任务如何重新建立等待关系？
- **脚本变更。** 世界关闭期间换包、升级或修改源码后，如何判断新代码能否沿用旧状态？重建失败后何时重试？
- **清单与快照的一致性。** 系统启动清单和账号的 Lua 快照分别保存。若一方超时，可能出现清单有目标但任务已结束，或快照里仍有任务但清单已撤销的情况。尤其要防止超时回退到旧快照时重新调度已经销毁的帧。具体校验与补偿方式待定。

## Lua 模块的验收场景

| 场景 | 预期结果 |
| --- | --- |
| 业务方通过数据库句柄取一次 Ref，再通过它连续调用两个函数 | 新建的 Ref 在返回前已交给当前账号的 `lua_instance` 管理。取 Ref 不创建函数运行帧，两次函数调用各自创建一帧 |
| 扩展模块标记一个 Java 方法供 Lua 调用 | 自动扫描完成后方法已登记，扫描期间没有执行该方法。脚本调用对应函数时才执行 Java 方法并取得结果 |
| Java 通过 Ref 调用 Lua，Lua 把 `7, nil, 9, nil` 传给异步 Java 函数并原样返回 | 两个方向都收到四个值，第 2、4 个位置保留显式空值。传入 Java 的 `LuaFrame` 属于本次调用，不混入参数列表 |
| 同一 Ref 分别执行 `return`、`return nil` 和 `return {7, 9}` | 依次得到空列表、只含显式空值的列表、只含一个 Lua 表的列表 |
| 用同一个句柄对同一路径连续两次省略 `luaID` | 复用有效文件网，返回两个独立 Ref，各自的 `getLuaID()` 都有值且互不相同。仅取 Ref 不创建函数运行帧 |
| 用自动生成的 `luaID` 和原入口路径再次申请仍有效的 Ref | 同一账号取回原实例，私有数据保留 |
| 调用方持有由系统生成 `luaID` 的 Ref，第一次调用把计数改为 7，所有帧结束后保存世界，再调用同一 Ref | 第二次调用仍读到 7。存档中没有该 Ref，关服重开后也不重建它 |
| 由系统生成 `luaID` 的 Ref 曾保存待恢复帧，最后一帧完成后调用方仍持有 Ref | 原 Ref 仍可读取私有数据。下一次成功保存移除旧记录，重开世界不再执行该帧 |
| 同一账号用同一路径和指定 ID 首次申请，再次申请 | 首次按指定 ID 创建，再次返回原 Ref 并保留私有状态 |
| 同一账号沿用原 ID 请求新路径 | 先销毁旧 Ref，再用原 ID 创建新 Ref。再次请求新路径时取回新实例，旧状态和旧帧不会转移到它 |
| 销毁同时有运行帧和挂起帧的 Ref，随后收到迟到回包 | 所有相关帧均终止，各自的调用方只收到一次 `luaRef已销毁`。迟到回包无效，其他 Ref 的帧不受影响 |
| 先保存运行中的帧，再销毁所属 Ref，随后保存并重开世界 | 新存档中没有这些帧，重开后不再调度。仍有其他任务依赖同一存储时保留启动登记 |
| 两个账号使用相同 `luaID` | 各自在自己的表中取回实例，私有状态和运行帧互不串用 |
| 同一个 Ref 调用两次函数，关服前一次已完成、另一次仍在运行 | 后端共创建两帧。重开后按原标识重建 Ref，只恢复未完成的调用及其关联指令上下文 |
| 两条空闲工作线程分别执行 Ref A、B 的独立任务，两个任务都要等对方进入后才能继续 | 两个任务可以同时进入执行区并完成 |
| 多条工作线程同时收到同一 Ref 的调用 | 该 Ref 同时执行的帧数峰值为 1。每帧只交付一次结果 |
| 同一 Ref 内 A1 挂起等待，A2 修改共享值 | A2 在回包前完成。A1 恢复时保留局部变量 40，读取共享值 2，返回 42 |
| 同一 Ref 内 A1 持续计算，A2 已就绪 | A1 用完时间片后回到就绪队尾，A2 能在 A1 结束前执行 |
| A1 的回包在 A2 执行期间到达，或同一回包重复到达 | A1 最多重新入队一次，在 A2 交还执行权后才续跑 |
| A1 刚登记等待，回包在 A1 退出当前执行片段之前到达 | 保存回包，片段退出后只恢复一次。既不丢失唤醒，也不在当前调用栈内重复进入 A1 |
| 两个 Ref 并行申请库存中的最后一件物品 | 共用库存只扣减一次，只有一个申请成功 |
| 单线程下 A 提交 100 帧，B 提交 1 帧 | B 在 A 的积压任务清空前获得执行机会，A 无法通过增加帧数扩大执行份额 |
| 同一账号的 HTML 界面有 100 个文件节点，只有 2 个节点有就绪帧 | 每个节点各有一个 Ref，仅这 2 个 Ref 参与调度。其余节点保留状态，不占用工作线程 |
| A 的 Lua 函数持续循环且从不主动让出，B 持续提交短调用 | A 每次用完额度后交还线程，B 的调用能持续完成 |
| A 的所有帧都在等待回包，B 仍有就绪帧 | A 保留挂起帧且不占工作线程，B 继续执行。回包到达后对应帧仍归 A |
| 同一脚本创建两个由系统生成 `luaID` 的 Ref，分别修改私有状态，且各有待恢复帧 | 重建后两个 `luaID` 各自沿用原值，私有状态和运行帧仍归各自的 Ref |
| 常驻任务运行期间连续保存世界 | 不必退出脚本，每次能取得最近发布的稳定状态 |
| 多个账号有任务，其中一项初始化较慢 | 最后一项初始化结束前没有任务开始执行，未登记的存储继续懒加载 |
| 没有玩家在线时重开世界，之后登录、切号、重连 | 任务在原账号下自动恢复一次，后续绑定变化不重复启动 |
| 账号最后一个待恢复任务结束，界面仍持有另一个由系统生成 `luaID` 的空闲 Ref | 撤销不再需要的启动目标，界面仍能通过原 Ref 取得私有数据，空闲 Ref 不写入存档 |
| 正常关服、停止超时、超时后迟到回调 | 分别验证最终快照、上次成功快照、其他节点正常保存及迟到结果失效 |

数据库现有的[离线恢复测试](../../../src/test/java/org/blackhuhu/commandsystem/api/DatabaseStartupCheck.java)、[停止测试](../../../src/test/java/org/blackhuhu/commandsystem/api/DatabaseStopCheck.java)和[超时测试](../../../src/test/java/org/blackhuhu/commandsystem/api/DatabaseStopTimeoutCheck.java)覆盖了底层调用顺序。上述 Lua 场景需要在 Lua 模块接入后用实际脚本验证。
