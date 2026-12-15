# 数据句柄与桥协议

一次申请由数据库键定位签发方法。签发方法返回一个句柄，句柄包含多条按键调用的桥。每条桥接收一个 `DataObject`，也返回一个 `DataObject`。

## 注册和使用

| 层级 | 示例 | 含义 |
|---|---|---|
| [存储键](../RegisterDatabase.java) | `entity` | 存储类通过 `@RegisterDatabase` 声明键和逻辑端 |
| [签发方法键](RegisterDataHandle.java) | `selection` | 存储实例方法标注 `@RegisterDataHandle(key = "selection")`，完整申请键为 `entity:selection` |
| [桥键](DataBridge.java) | `entity:movement` | 用于查找当前句柄内的一条桥，只在本次授权范围内有效 |

签发方法的签名为 `DataHandle selection(CommandFrame frame, DataObject request)`。自动登记和 [registerDataHandle](../DatabaseRegistry.java) 手工登记遵循相同规则。方法键只在所属存储内登记一次。注册不实例化模块，静态方法、错误签名、重复键与未登记的存储均拒绝。

例如 `EntityStore` 已作为 `entity` 存储登记，扫描其 `selection` 方法与手工登记下列方法引用二选一。

```java
registry.registerDataHandle("entity:selection", EntityStore::selection);
```

注册表按完整键保存未绑定的方法。首次命中时按当前端和账号选取存储实例。同一账号的后续请求可以复用存储实例，每次申请都根据本次来源和请求单独生成句柄。两名玩家访问同一个键不会共用目标列表或可调用的桥。

调用方只传完整键和申请数据。宿主把[当前帧](../../backend/command/CommandFrame.java)作为第一个参数传给签发方法。签发方法按业务协议解释请求，核实代理关系和目标归属。通过 [frame.database().handle()](../command/CommandDataFrame.java) 获得本次构建器，为各桥分别绑定键、授权范围和处理方法，最后返回 `build()` 的结果。

下面是调用方式示例。假设 `database` 是绑定当前来源的 [DataHandle.Access](DataHandle.java)，`request` 已包含候选实体，`plan` 是业务提供的计算方法。

```java
try (DataHandle handle = database.open("entity:selection", request)) {
    DataObject allowed = handle.scope("entity:movement");
    DataObject order = plan(allowed);
    DataObject result = handle.call("entity:movement", order);
}
```

[DataHandle](DataHandle.java) 内部的 `Map<String, DataBridge>` 按桥键索引。调用 `handle.bridges().get(key).call(data)` 和 `handle.call(key, data)` 经过同一层校验。调用方不能增删映射、替换桥或取得绕开校验的原方法。桥的返回值直接供业务使用，只有指令对外返回时才包装为 `code / message / data`。

## 监听与关闭

需要持续观察时，由页面或脚本会话在整个监听期间持有句柄和 [DirtyMarkTransfer](../DirtyMarkTransfer.java)。例如页面打开后订阅位置桥，`scheduleRefresh` 只安排后续刷新。

```java
DataHandle handle = database.open("entity:selection", request);
DirtyMarkTransfer dirty = new DirtyMarkTransfer(this::scheduleRefresh);
DataObject positions = handle.call("entity:position", query, dirty);
```

- 首次调用立即返回业务数据。变更提交后，标记从净变脏时通知一次。刷新时由调用方先用 `dirty.markClean()` 取出脏状态，再用原句柄、请求和标记重新调用。刷新期间的新变更保留到下一轮。
- 两参数调用和第三个参数传 `null` 都只执行一次，不改变已有监听。对普通桥传非空标记会在调用前抛出 `UnsupportedOperationException`，避免重放移动订单。
- 页面或会话关闭时调用 `handle.close()`，自动解除此句柄所有桥的监听，包括仍在登记的项。迟到的通知和结果不能恢复订阅。关闭不影响其他句柄，也不会替调用方置净。

## 已接入的 HTML 页面桥

[HtmlLayerStore](../../../auto_register/database/HtmlLayerStore.java) 注册 `html:page`，申请数据是空对象。只有已绑定 HTML 层的原 GuiVM 能取得句柄。调用者不能通过 `guiVmId` 等业务字段选择其他页面。

| 桥键 | 请求 | 结果 | 监听 |
|---|---|---|---|
| `data` | 空对象 | 本页面当前数据 | 支持。页面提交新数据或已发布字段显式变更后通知 |
| `submit` | 本页完整的新数据 | 本次接受的页面数据 | 不支持。提交成功后才发布 |

[HtmlCommands](../../../auto_register/html/HtmlCommands.java) 继续接受 `html data` 和 `html data {fields}`。监听指令由后端持有本次签发的句柄，在成功刷新、关闭界面或退订时主动释放。

## 存储开发注意事项

- 签发方法会在调用及提交时再次执行以复核授权，须保持轻量、无业务副作用，不能在桥中捕获活动帧。绑定时只捕获授权范围内的数据和必要引用。权限列表收窄后由新绑定替换旧处理方法，无法确认是原范围子集时撤销该桥。
- 需要参与整帧提交的状态使用 [BridgeValue](../../../subsystem/database/bridge/BridgeValue.java)。在桥内用 `get()` 查看本帧值，`set(next)` 暂存隔离数据。安装回调只更新可恢复的状态，失败时会收到原值以恢复。通知和外部动作放到发布回调里。直接修改外部 Java 对象或 Minecraft 世界不受回滚保护。
- 业务输入无效可抛出 `IllegalArgumentException`，越过授权范围时抛出 `SecurityException`。桥执行期间出错会阻止当前帧发布，即使上层捕获异常也不能提交部分结果。

## 示例协议 · entity:selection

以下键名和字段只用于说明协议。每个签发方法自行约定请求结构，数据库框架不要求存在 `entities` 或 `action` 字段。

申请数据为 `{"entities":["A","B","C","D"]}`。A、C 是己方单位，B 为视野内可见但不可指挥的单位，D 在视野外。假设本例只开放以下两条桥。

| 桥键 | scope 返回的范围 | 调用数据 | 返回数据 |
|---|---|---|---|
| `entity:position` | `{"entities":["A","B","C"]}` | `{}` | `{"positions":[{"id":"A","x":2,"z":4},{"id":"B","x":8,"z":1},{"id":"C","x":5,"z":6}]}` |
| `entity:movement` | `{"entities":["A","C"]}` | `{"destination":{"x":12,"z":24}}` | `{"accepted":["A","C"]}` |

- 位置桥只返回此刻可见的位置，不返回其他单位的目的地、规划路线或未公开状态。目标离开视野时撤下对应数据，刷新监听时不再传递其后续动向。
- 移动桥只对获准单位处理订单。桥根据服务端可信的位置、经过的时间、移动方式和能力限制校验请求。例如普通单位要求一秒移动一百米，超过该单位允许范围时由移动桥拒绝，不能信任请求提供的能力上限。合法的远距离目的地本身并不意味着超速。
- 写入结果表示订单已经受理。桥在当前帧暂存订单，只有根帧提交后才对外生效。任何无效数据都不得遗留部分修改。

## 权限与生命周期

1. 来源由宿主确定，申请数据可以列出候选目标和代理对象，不能覆盖调用者、账号或所属端。每条桥都筛选自己的目标。没有可用目标的桥不放进映射，仍有可用桥就返回句柄。全部不可用时返回权限错误，不区分隐藏目标和不存在的目标。
2. `scope(key)` 只展示对应桥的获准范围。执行昂贵计算前，应先检查所需的桥并按它的范围计算。申请后修改原始请求、把另一条桥的范围塞进数据或直接构造业务字段，都不能扩大权限。
3. 宿主在取范围、调用、监听交付和根帧提交时核对原绑定及授权版本。权限变化后由对应存储重新筛选，只能移除目标。撤销后新获准的目标须重新申请。无法安全缩小范围时撤销对应桥。若变化影响已暂存的结果，丢弃相关帧，禁止悄悄更换目标。
4. 句柄不持有跨线程的活动帧。跨 Lua 挂起时只保留原来源绑定和获准范围，恢复时由宿主验证来源并建立本次操作的活动帧。子指令不能借用父帧的桥绕过授权。跨端不得传输真实句柄、Java 方法或帧。
5. 关闭句柄、来源失效、模块释放或入口被替换时，撤销对应访问和监听。关闭不撤销已经交给当前帧的暂存结果，帧仍保留独立复核依据。只有显式绑定 `DataBridge.Watch` 的桥允许自动刷新，刷新时重验授权，防止重复执行有副作用的操作。

## 新增协议时要写明的内容

在所属功能的文档和签发方法注释中写明完整申请键、请求字段及类型、来源和目标筛选规则。逐桥列出键、授权范围、输入输出示例、业务校验、失败处理、可能的状态变化与监听约定。若同一条桥支持多种操作，必须对每个操作执行对应授权，不能仅凭获得该桥就放行全部操作。
