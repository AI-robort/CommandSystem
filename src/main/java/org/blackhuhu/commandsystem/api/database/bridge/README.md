# 数据句柄与桥协议

申请句柄时传入[数据库身份证](../identity/DatabaseIdentity.java)、完整键和申请数据。数据库核验身份证后，在本人存储中按键定位签发方法。句柄包含多条按键调用的桥。每条桥接收一个 `DataObject`，也返回一个 `DataObject`。

## 身份从哪里来

宿主提供已绑定的 [DatabaseRegistry](../DatabaseRegistry.java)。调用方通过 `database.identity()` 取得本端身份证。服务端依据真实玩家和原账号绑定签发，客户端本地证只在原本地范围内有效。玩家 UUID 和账号 UUID 分开记录，未绑定账号时不能访问账号存储。服务端主表和按 UUID 查询的管理入口不能代玩家领证。

数据库验证签发者、原会话、绑定代次和访问范围。业务参数中的 UUID 不能改变访问者。断线重连、切号后再切回、原界面关闭或数据库释放都会使相应旧证失效。跨端调用由接收端重新确认身份，不传输身份证或句柄。

## 注册和使用

| 层级 | 示例 | 含义 |
|---|---|---|
| [存储键](../RegisterDatabase.java) | `entity` | 存储类通过 `@RegisterDatabase` 声明键和逻辑端 |
| [签发方法键](RegisterDataHandle.java) | `selection` | 存储实例方法标注 `@RegisterDataHandle(key = "selection")`，完整申请键为 `entity:selection` |
| [桥键](DataBridge.java) | `entity:movement` | 用于查找当前句柄内的一条桥，只在本次授权范围内有效 |

签发方法的签名为 `DataHandle selection(DatabaseIdentity identity, DataObject request, DataHandle.Builder builder)`。自动登记和 [registerDataHandle](../DatabaseRegistry.java) 手工登记遵循相同规则。方法键只在所属存储内登记一次。注册不实例化模块，静态方法、错误签名、重复键与未登记的存储均拒绝。

例如 `EntityStore` 已作为 `entity` 存储登记，扫描其 `selection` 方法与手工登记下列方法引用二选一。

```java
registry.registerDataHandle("entity:selection", EntityStore::selection);
```

注册表按完整键保存未绑定的方法。首次命中时按当前端和账号选取存储实例。同一账号的后续请求可以复用存储实例，每次申请都根据本次来源和请求单独生成句柄。两名玩家访问同一个键不会共用目标列表或可调用的桥。

数据库向签发方法传入已核验的身份证、隔离的请求和一次性构建器。存储在本人数据中筛选各桥的可用目标，用 `builder.bind(...)` 绑定桥并返回 `builder.build()`。数据库返回句柄前再次核对原绑定，只接受本次构建器产生的结果。方法结束后构建器失效。

独立读取只需要已绑定的数据库入口。下面的 `request` 包含候选实体，`query` 是位置查询参数。

```java
DatabaseIdentity identity = database.identity();
try (DataHandle handle = database.open(identity, "entity:selection", request)) {
    DataObject positions = handle.call("entity:position", query);
}
```

[DataHandle](DataHandle.java) 内部的 `Map<String, DataBridge>` 按桥键索引。调用 `handle.bridges().get(key).call(data)` 和 `handle.call(key, data)` 经过同一层校验。调用方不能增删映射、替换桥或取得绕开校验的原方法。桥的返回值直接供业务使用，只有指令对外返回时才包装为 `code / message / data`。

## 监听与关闭

**读取结果不保证始终有效。** 读取桥负责在读取目标数据时登记监听，数据源确认变更已提交并释放写锁后置脏。桥应将登记和首次读取放在同一读临界区，避免漏掉首次交付期间的变化。使用 [DirtyListeners](../../../database/DirtyListeners.java) 时，在读取桥中调用 `listeners.add(dirty)`，在对应数据源的发布回调中调用 `listeners.markDirty()`。只把字段放进 `DataObject` 不会触发通知。

调用方在整个监听期间持有句柄、原请求和 [DirtyMarkTransfer](../DirtyMarkTransfer.java)。例如页面打开后订阅位置桥，`scheduleRefresh` 只安排后续刷新。

```java
DataHandle handle = database.open(identity, "entity:selection", request);
DirtyMarkTransfer dirty = new DirtyMarkTransfer(this::scheduleRefresh);
DataObject positions = handle.call("entity:position", query, dirty);
```

刷新时重新调用桥。丢弃旧字段引用和已经解码的值，从新结果读出需要的字段。

```java
if (dirty.markClean()) {
    positions = handle.call("entity:position", query, dirty);
    // 用新结果更新界面及其缓存。
}
```

- 标记从净变脏时通知一次。先置净再取数据，刷新期间的新通知留给下一轮。刷新失败时不要把旧值当作最新结果。权限失效时停止使用旧结果，临时失败时按需重新安排刷新。
- 两参数调用和第三个参数传 `null` 都只执行一次，不改变已有监听。对普通桥传非空标记会在调用前抛出 `UnsupportedOperationException`，避免重放移动订单。
- 页面或会话关闭时调用 `handle.close()`，自动解除此句柄所有桥的监听，包括仍在登记的项。迟到的通知和结果不能恢复订阅。关闭不影响其他句柄，也不会替调用方置净。

监听指令由后端持有本次签发的句柄，在成功刷新、关闭界面或退订时主动释放。

## 快照与写入

调用方可以用 `put` 写入已交付的 `DataObject`，持有同一实例的其他代码会看到变化。桥独立保存授权范围和事务基线，`put` 不会自动提交业务更新或触发置脏。调用方通过原句柄调用获授权的写桥，桥检查权限、字段和业务约束。下面的 `cell` 是桥已获准操作的 `BridgeValue`，`codec` 是共享编解码器，`speed` 已通过校验。

```java
var next = cell.get();
next.put("speed", codec.fromJava(speed));
cell.set(next);
```

`get` 返回当前视图的独立数据，`set` 暂存调用时的内容。事务提交成功后才发布并置脏，失败则保留原值。监听者通过句柄重新读取。独立读取和监听桥均不能暂存修改。

## 存储开发注意事项

- 签发方法会在调用及提交时再次执行以复核归属，须保持轻量、无业务副作用。绑定时只捕获获准范围内的数据和必要引用。范围收窄后由新绑定替换旧处理方法，无法确认是原范围子集时撤销该桥。
- 独立读取通过 [BridgeValue](../../../database/bridge/BridgeValue.java) 的 `get()` 访问已发布值。参与宿主事务时，`get()` 读取当前视图，`set(next)` 只在可写事务内暂存修改。安装回调只更新可恢复的状态，失败时会收到原值以恢复。通知和外部动作放到发布回调里。直接修改外部 Java 对象或 Minecraft 世界不受回滚保护。
- 业务输入无效可抛出 `IllegalArgumentException`，越过授权范围时抛出 `SecurityException`。桥执行期间出错会阻止本次事务发布，即使上层捕获异常也不能提交部分结果。

## 示例协议 · entity:selection

以下键名和字段只用于说明协议。每个签发方法自行约定请求结构，数据库框架不要求存在 `entities` 或 `action` 字段。

申请数据为 `{"entities":["A","B","C","D"]}`。A、B、C 属于本人，其中 B 暂时不可指挥。D 属于其他玩家。假设本例只开放以下两条桥。

| 桥键 | scope 返回的范围 | 调用数据 | 返回数据 |
|---|---|---|---|
| `entity:position` | `{"entities":["A","B","C"]}` | `{}` | `{"positions":[{"id":"A","x":2,"z":4},{"id":"B","x":8,"z":1},{"id":"C","x":5,"z":6}]}` |
| `entity:movement` | `{"entities":["A","C"]}` | `{"destination":{"x":12,"z":24}}` | `{"accepted":["A","C"]}` |

- 位置桥只返回此刻可见的位置，不返回其他单位的目的地、规划路线或未公开状态。目标离开视野时撤下对应数据，刷新监听时不再传递其后续动向。
- 移动桥只对获准单位处理订单。桥根据服务端可信的位置、经过的时间、移动方式和能力限制校验请求。例如普通单位要求一秒移动一百米，超过该单位允许范围时由移动桥拒绝，不能信任请求提供的能力上限。合法的远距离目的地本身并不意味着超速。
- 写入结果表示订单已经受理。桥暂存订单，只有事务提交后才对外生效。任何无效数据都不得遗留部分修改。

## 权限与生命周期

1. 身份证确定本人数据范围，申请数据只能列出候选目标，不能覆盖玩家、账号或所属端。每条桥都筛选自己的目标。没有可用目标的桥不放进映射，仍有可用桥就返回句柄。全部不可用时返回权限错误，不区分隐藏目标和不存在的目标。
2. `scope(key)` 只展示对应桥的获准范围。执行昂贵计算前，应先检查所需的桥并按它的范围计算。申请后修改原始请求、把另一条桥的范围塞进数据或直接构造业务字段，都不能扩大权限。
3. 取范围、调用桥、交付监听结果和事务提交时都要复核原身份证及目标归属。已签发范围只能缩小，新获准的目标须重新申请。若变化影响已暂存的结果，终止本次提交，禁止悄悄更换目标。
4. 独立读取成功时激活新增监听。参与事务时，新增监听在提交后激活，事务失败只撤销本次新增的监听。异步交付根据原证复核，不能临时改用当前登录者的身份。
5. 关闭句柄、来源失效、模块释放或入口被替换时，撤销对应访问和监听。关闭句柄不撤销已暂存的结果，事务仍保留独立复核依据。只有显式绑定 `DataBridge.Watch` 的桥允许自动刷新，刷新时重验授权，防止重复执行有副作用的操作。

## 新增协议时要写明的内容

在所属功能的文档和签发方法注释中写明完整申请键、请求字段及类型、来源和目标筛选规则。逐桥列出键、授权范围、输入输出示例、业务校验、失败处理、可能的状态变化与监听约定。若同一条桥支持多种操作，必须对每个操作执行对应授权，不能仅凭获得该桥就放行全部操作。
