# 数据库

[客户端接口](../api/zzz_read_only_interface/database/ClientManager.java) 和 [服务端接口](../api/zzz_read_only_interface/database/ServerAccountManager.java) 定义对外方法。对应的 [客户端实现](ClientManager.java) 和 [服务端实现](ServerAccountManager.java) 各自持有本端唯一实例。`getInstance()` 只在这两个实现类中声明。退出存档后应丢弃旧服务端引用，进入新存档后重新取得管理器。逻辑端未运行时调用 `getInstance()` 会抛出 `IllegalStateException`。内部契约在 [api/database](../api/database/)。

| 目录 | 职责 |
| --- | --- |
| [register_list](../register_list/) | 数据保存工厂和句柄分别按逻辑端、键与版本选出实现 |
| [管理器](AbstractDatabaseManager.java) | 每端持有注册表，`getBake()` 返回本端后端的提交入口。玩家切号只撤销旧绑定 |
| [server](server/) | 将账号、玩家绑定和分层存储快照写入主世界的 `commandsystem_accounts` |
| [文件入口](file/) | 数据库的默认根清单与文件位置。控制包默认文件由独立子模块准备 |
| [registry](registry/) | 本端运行时注册表及按完整路径懒加载的共享实例 |
| [table](table/) | 每张表管理当前账号的节点、运行态、私有快照和下属分支，统一保存 |
| [handle](handle/) | 调用签发方法，筛选获准的返回键并生成句柄 |
| [bridge](bridge/) | 预加载、调用和提交前检查权限，跟踪变化并在交付前复核 |
| [cache](cache/) | 默认文件就绪后按端检查静态数据，用独立线程执行提交的生成函数 |
| [network](network/) | 按真实玩家连接重组分段，隔离账号绑定，配对调用和回包，转发置脏 |

[DatabasePayloadRegister](../register_list/DatabasePayloadRegister.java) 注册载荷。[DatabaseRegistryEvents](../event/data_base/DatabaseRegistryEvents.java) 和 [DatabaseConnections](../event/data_base/DatabaseConnections.java) 分别负责管理器和玩家连接的生命周期。文件读取和监听复用 [FileWatchEvents](../event/FileWatchEvents.java) 创建的本端服务。

## 调用

接口和实现类同名。调用 `getInstance()` 时导入 `database` 下的类，返回值的声明类型是 `api.zzz_read_only_interface.database` 下的接口。使用 `var` 也只能调用接口及其父接口公开的方法。启动、关闭、切换连接和烘焙调度由数据库内部处理。

```java
import org.blackhuhu.commandsystem.database.ClientManager;
import org.blackhuhu.commandsystem.database.ServerAccountManager;
```

```java
var client = ClientManager.getInstance();
DataHandle handle = client.remote().getHandle("test:profile/root", null);
CompletionStage<DataObject> result = handle.get("read", null);
```

示例键来自[游戏检查存储](../../../../../../accountGameCheck/java/org/blackhuhu/commandsystem/database/AccountGameProbe.java)，只在测试世界注册。调用本地存储时使用 `client.call(handleKey, request)`。客户端玩家表和系统表互相独立。服务端登录只恢复已有绑定，登录或查看数据不会创建账号。未建号玩家可以读取已授权的公共数据，私有读取返回空对象。显式建号或换号后要重新申请句柄。切号和断线不删除服务端账号数据。

- 服务端通过 `ServerAccountManager.getInstance().call(identity, handleKey, request)` 选表。无身份入口拒绝申请。系统身份只用于本端。
- 跨端通过 `client.remote().getHandle(handleKey, request)` 申请。双方须声明对应的句柄和返回键。服务端只使用实际连接的玩家身份。
- `handle.key()` 成功时包含 `"200"`，失败时包含 `DataHandle.errorKey`。业务错误读取结果的 `errorCode` 字段。遇到 `REAPPLY` 重新申请。
- `handle.getBridges().get(name).prepare()` 只预加载。每次签发的桥独立持有脏标记，`getDirtyMark().getAsBoolean()` 只查询。读取开始时由桥置净。

## 注册和实现

[自动注册清单](../register_list/AutoRegistryHandler.java) 中有两条并列规则。两个类各自直接声明 `@Version`，按逻辑端独立选版。工厂键和句柄键可以同名。同类同键时高版本胜出，等价版本记录冲突并保留先登记者。

- 存储类实现 `DataStorage`，通过 `@RegisterDatabase` 选版，本端注册表管理该路径的唯一实例。对账号的更新写入当前表对应的节点。
- 句柄类通过 `@RegisterDataHandle` 独立选版。每个句柄类只声明一个静态 `getHandle`，需要原句柄键时可在参数中间加上 `String key`。`localOnly = true` 拒绝网络申请。

同一个句柄可以选择多个存储。下面的 `summary` 和 `items` 各绑定一个存储的一项操作，分别检查权限、加载和置脏。

```java
@Version("2.0")
@RegisterDataHandle("overview")
final class OverviewHandle {
    static DataHandle getHandle(DataTable table, DataObject request) {
        var profiles = table.bridges("profiles", ProfileStorage.class);
        var inventory = table.bridges("inventory", InventoryStorage.class);
        return table.handle(Map.of(
                "summary", profiles.wrap(ProfileStorage::read, () -> true),
                "items", inventory.wrap(InventoryStorage::read, () -> true)));
    }
}
```

`wrap` 接收未绑定的实例方法和权限条件。也可以用 `profiles.wrap("value", allowed)` 选择 `@RegisterDataBridge("value")` 登记的私有方法。两类调用均自动注入授权范围内的 `DataTable`。写操作可用 `write`，异步准备只生成提交动作，真正的修改放到返回的 `Function<DataNode, DataObject>` 中。参见[账号与桥检查](../../../../../../test/java/org/blackhuhu/commandsystem/api/AccountBridgeCheck.java)。

版本比较用于自动注册。手动 `registerFactory` 可替换尚未使用的声明。已经开始装配或成功发布的存储不能再替换，以免多个账号看到不同实例。`registerHandle` 可以更新本端后续的签发入口。

通过 `source(path)` 声明文件依赖。需要自行监听时，在桥签名的 `DataObject` 后接收本次签发的 `DirtyMarkTransfer`，交给公共监听服务。签发和预加载都不执行业务。读取前置净，读取过程中到达的新通知保持有效。

`table.markDirty(key)` 通知当前账号。`table.markSharedDirty(key)` 在本次桥调用成功提交后通知本端所有依赖者。两者都不代替节点快照保存。直接修改公共字段时，需要由存储调用 `changes.markDirty()`。

## 模块选择存储位置

同端相同路径只有一个 [DataStorage](../api/database/storage/DataStorage.java)。[运行时注册表](registry/DatabaseRegistryImpl.java) 合并并发创建请求，首次使用时调用一次 `init(DataObject shared)`，只交付公共依赖。账号首次绑定或释放重建调用 `load(node, initial)`。业务初值由 `table.update(key, data)` 提供，已加载时调用 `update(node, data)`。两个账号可以同时进入同一对象的方法。

下面的计数器没有实例字段。用 `target.wrap(Counter::read, allowed)` 读当前表，用 `target.write(Counter::add, allowed, accepts)` 异步准备并在授权复核后取得可写的 [DataNode](../api/database/table/DataNode.java)。

```java
@RegisterDataBridge
CompletionStage<DataObject> read(DataTable table, DataObject args) {
    return table.getDataNode("counter").thenApply(node -> value(count(node)));
}

CompletionStage<Function<DataNode, DataObject>> add(DataNode view, DataObject args) {
    return CompletableFuture.completedFuture(node -> {
        DataObject next = value(count(node) + 1);
        node.put(next);
        return next;
    });
}

private long count(DataNode node) {
    return node.get().map(d -> d.get("number").orElseThrow().toJava(Long.class)).orElse(0L);
}

private DataObject value(long n) {
    return new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("number", n));
}
```

准备阶段只读 `view`。提交时应使用回调参数 `node`，不能捕获此前的只读入口。子节点继承调用的权限和有效期。可在账号加载或更新时用 `node.putLocal("name", object)` 保存运行时 Java 引用，再通过 `node.local("name")` 取出。它们在解除绑定时丢弃。世界快照只保存明确提交的可编码数据。

参见[存储登记检查](../../../../../../test/java/org/blackhuhu/commandsystem/api/DatabaseRegistrationCheck.java)和[跨端会话检查](../../../../../../test/java/org/blackhuhu/commandsystem/api/DatabaseChannelCheck.java)。

| 提交方式 | 实际位置 |
| --- | --- |
| 服务端 `node.put(data)` | 主世界 `data/commandsystem_accounts.dat`，按账号 UUID 和完整存储键路径隔离 |
| 服务端 `node.putConfig("ui/counter.json", data)` | 本节点的配置快照，随账号进入主世界存档 |
| 客户端 `node.putConfig("ui/counter.json", data)` | 本地玩家表或系统表内存，释放整张表时丢弃 |

玩家只保存动态数据。配置名使用相对键，禁止绝对路径或上级目录。不单独生成账号目录。默认公共文件走 `ConfigWriter`，静态烘焙文件走 `build.BAKE`。

- **读档。** 绑定时可在 `load(node, initial)` 中使用 `node.get()` 或 `node.getConfig(file)`。快照缺失时返回 `Optional.empty()`，手动更新不会再次触发读档。
- **普通保存。** [AccountTable](table/AccountTable.java) 保留已编码的快照，由 [WorldAccounts](server/WorldAccounts.java) 随主世界保存。保存不唤醒未加载的存储，保存时新发生的变更留到下一轮。
- **释放和退出。** `table.release("root_file", "control_pack")` 只撤销本账号对应分支的运行态和旧节点。分支正在使用时返回 `false`。共享实例只在本端管理器关闭时释放。

参见[账号生命周期检查](../../../../../../test/java/org/blackhuhu/commandsystem/api/AccountLifecycleCheck.java)。

## Lua 实例与待执行帧

[LuaStorage](lua/LuaStorage.java) 在两端注册本地句柄 `lua_instance`。申请示例为 `{"path":"scripts/main.lua","luaID":"panel","creation":"MANUAL"}`。调用 `get("read", null)` 后检查 `errorCode`，成功时从 `ref` 取得 [luaRef](../api/zzz_read_only_interface/subsystem/lua/luaRef.java)。省略 `luaID` 时每次读取分配新标识。省略 `creation` 时默认手动创建。`getCreation()` 返回创建来源的名称。

同一份成功回包中的 `functions` 是该 Ref 的 [LuaPrivateFunctionTable](../api/subsystem/lua/LuaPrivateFunctionTable.java)。需要实例专属的 Java 方法时，按完整键 `put`、`get` 或 `remove`。所有帧共用当前绑定，函数不写入存档。详见 [Ref 私有函数](../../../../../../../docs/提示词/下级方法/lua.md#ref-私有函数)。

- [代码库](../subsystem/lua/LuaCodeLibrary.java)按申请者权限读取 `file_web`，复用公共文件网版本、编译原型和别名引用。玩家断线后旧视图失效，其他账号的实例仍可使用同一份代码。
- 入口或依赖置脏后，继续调用原来的 `ref.call(...)` 即可。新帧按需刷新代码页，旧帧保留原版本。等待刷新期间可以取消，只有绑定成功的帧才进入存档。读取或编译失败时保留实例和私有值，文件修好后再调用即可。
- [账号](lua/LuaAccount.java)强持有手动实例和有帧的自动实例。自动实例空闲时由外部持有者决定其内存寿命。两种来源均只在有待恢复帧时保存，最后一帧取消时清掉恢复记录。
- [实例](lua/LuaInstance.java)拥有私有值和待执行帧。用 `getFrames()` 查看只读列表，`cancel(callId)` 取消一帧，`destroy()` 销毁整个实例。[核心](../subsystem/lua/LuaKernelImpl.java)按端复用，闭包归[账号环境](../subsystem/lua/LuaEnvironment.java)。`ref.call()` 由[调度器](../subsystem/lua/LuaScheduler.java)按实例轮转并异步返回位置列表，请勿阻塞游戏主线程。
- 每次片段交接都提交已修改的私有值。服务器重开时只调度明确尚未开始的帧，已执行和旧格式记录保留原编号供查看与取消。详见[重启恢复规则](../../../../../../../docs/提示词/下级方法/lua.md#重启恢复规则)。
- [Java 函数声明](../register_list/LuaFunctionRegister.java)按端选版和懒加载。`LuaFunction` 只接收位置参数列表。详见 [Lua 提示词](../../../../../../../docs/提示词/下级方法/lua.md)。

## 恢复需要继续运行的存储

服务端启动时只从系统表取得一个 [StartupPlan](../api/database/storage/StartupPlan.java)。默认实现 [StartupStorage](server/StartupStorage.java) 通过现有的工厂注册线登记，清单随系统账号写入世界存档。登记或撤销目标时，清单直接向系统表提交新值。各业务模块在运行过程中向各自的节点提交可恢复的数据。

运行帧管理方可以按下例登记一个账号下的任务。`"lua_instance"` 是已注册的脚本存储键，`accountUuid` 为服务端的账号 UUID。以下同时登记控制包的示例适用于依赖它的业务。

```java
var system = ServerAccountManager.getInstance().getSystemAccount();
var scheduled = system.getDataStorage(StartupPlan.KEY)
        .thenApply(StartupPlan.class::cast)
        .thenCombine(system.getDataNode(StartupPlan.KEY), (plan, node) -> {
            plan.require(node, accountUuid, "root_file", "control_pack");
            return plan.require(node, accountUuid, "lua_instance");
        });
```

等待 `scheduled` 完成后，本次登记已进入系统表。一个路径可以被多个运行帧共用，登记会去重。最后一个依赖它的任务结束时，用同样的参数调用 `plan.remove(node, accountUuid, ...)`。每层存储键单独传入，`"tree", "leaf"` 与单个键 `"tree/leaf"` 对应不同目标。

重开世界时，[服务端管理器](ServerAccountManager.java)先准备全部目标，再在服务端主线程各调用一次 `DataStorage.start(node)`。长任务由业务模块调度。没有登记的存储保留懒加载行为。参见[离线恢复检查](../../../../../../accountGameCheck/java/org/blackhuhu/commandsystem/database/AccountClientCheck.java)。

## 停止运行任务

[StorageLifecycle](../api/database/storage/StorageLifecycle.java) 提供 `start(DataNode node)` 和 `CompletionStage<Void> stop(DataNode node)`。任务和最后一次稳定快照都属于该账号节点。以下假设模块提供了 `Runner`，由账号绑定持有它。

```java
@Override public void load(DataNode node, DataObject initial) {
    node.putLocal("runner", new Runner(node.get(), node::put));
}

@Override public void start(DataNode node) {
    node.local("runner").orElseThrow().toJava(Runner.class).start();
}

@Override public CompletionStage<Void> stop(DataNode node) {
    return node.local("runner").orElseThrow().toJava(Runner.class).stopAndWait();
}
```

运行中按稳定进度提交快照。普通保存不暂停调度器。退出时，数据库在虚拟线程上通知每个已绑定的节点停止。需要访问游戏世界时将操作投递给逻辑端主线程。所有写入完成后再结束停止阶段，不要在回调中等待数据库关闭或申请新桥。

[停止等待](table/TableShutdown.java)的期限是同批共用的 **5 秒**，包括停止通知、返回的异步结果和在途操作。超时或失败分支保留上次世界快照，未保存过则保持缺失。其他正常分支继续保存。超时后模块应自行退出，迟到的提交无效。

## 根清单与文件句柄

两端共用 [assets/commandsystem/defaults/build.json](../../../../../resources/assets/commandsystem/defaults/build.json)。客户端只拿到 `client`，服务端只拿到 `server`。根清单不复制到配置目录，旧文件留在原处且不参与读取。控制包自己的清单单独管理。

- 通过 [get_build](file/GetBuildHandle.java) 传入 `{"key":"starter"}`，使用 `handle.get("read", null)` 取得本端入口。文件网结果的 `root` 直接保存 [FileWebImport](../api/zzz_read_only_interface/subsystem/file_web/FileWebImport.java) 节点，普通文件直接返回原数据。跨端键返回 `KEY_NOT_FOUND`。清单和依赖的更新通知均可从这次签发的 `read` 桥查询。
- 在默认文件回调中，`writer.get("starter")` 直接返回当前端的文件内容。查询仅另一端有的键时返回 `KEY_NOT_FOUND`。该同步入口每次最多等待 5 秒。
- 在烘焙方法中，从 `init` 参数取出 [BuildReader](../api/database/file/BuildReader.java)。`manifest()` 返回本端分区副本，`read(reference)` 将清单引用转换为只有 `request` 字段的申请，以系统身份调用注册句柄的 `read` 操作。保持 `BakePort` 只负责提交。
- 玩家读本机文件时传 `{"request":"custom_gui_setting/gui.json"}` 申请 [command_system](file/CommandSystemFiles.java)，再用 `handle.get("read", null)` 取得内容。读资源使用 [resource](file/DefaultBuild.java) 和完整的 `命名空间:路径`。两类句柄只在本端签发。

## 文件网

[FileWebStorage](file_web/FileWebStorage.java) 通过 `file_web` 句柄交付只读的 [FileWebHandle](../api/zzz_read_only_interface/subsystem/file_web/FileWebHandle.java)。申请参数为 `{"root":"scripts/main.lua"}`，本地路径默认指向 `command_system`，包内资源使用 `resource:命名空间:路径`。使用 `get("read", null)` 异步读取，成功后从返回对象的 `root` 字段取出本端引用。

`root().getNickname("dep")` 只查根文件声明的直接别名。`get("lib/dep.lua")` 按相对入口目录的路径取数据副本。通过获准的 `read` 桥查询脏标记，重新读取可取得新版本。旧版本在授权有效期间仍可查阅。详细示例见[文件网说明](../../../../../../../docs/提示词/下级方法/文件系统.md#文件网)。

## 在数据桥中选择读取方式

同一个存储可以同时提供原文、公共成品和叠加了账号数据的结果。各方法照常用 `@RegisterDataBridge` 登记，由句柄决定向玩家开放哪些操作。

| 需要的数据 | 桥内的调用 |
| --- | --- |
| 原文、资源或账号数据 | 使用现有文件读取器、`BuildReader` 或 `table.getDataNode(...)` |
| 一次性读取成品 | `changes.readBaked("buildSummary")` |
| 读取成品并订阅变更 | `changes.readBaked("buildSummary", dirty)` |
| 公共成品加账号字段 | 成品读取成功后，使用本次 `DataTable` 取得私有值，合入本次返回的副本 |

存储在 `init` 里从 `shared` 取得 [StorageChanges](../api/database/storage/StorageChanges.java)。用 [@Bake](../api/zzz_read_only_interface/database/annotation/Bake.java) 的 `value` 指定烘焙键，`product` 指定成品相对 `cache` 的路径。下面的 Java 方法可以改名，只要保留 `value = "buildSummary"`，两个 `readBaked` 重载和定向指令都能继续使用原键。

```java
@Bake(value = "buildSummary", product = "summary.json")
private DataObject assembleSummary(BakePort port) {
    return calculateSummary();
}

@RegisterDataBridge("summary")
private CompletionStage<DataObject> summary(DataTable table, DataObject input, DirtyMarkTransfer dirty) {
    return changes.readBaked("buildSummary", dirty);
}
```

省略 `value` 或传入空字符串时使用方法名。每个方法只登记一个键，显式指定后只认该键。纯空白、多个值或同一存储内重复的烘焙键会导致注册失败。实现 `BakeFunction` 的存储已经占用 `bake` 键。不同存储可使用同名键，烘焙键与数据桥键各自独立。

传入未知键返回 `UNKNOWN_BAKE`，接口入口未声明唯一目标时返回 `NO_BAKE_PRODUCT`。文件系统按最后一个后缀匹配 [@RegisterFileCodec](../api/database/file/RegisterFileCodec.java) 的读取器，忽略大小写。没有后缀、无匹配或仅注册写入器时，读取直接返回 `NO_READER`，不触发缺省生成。玩家仍只调用句柄开放的操作。

启动扫描、定向指令和桥读取共用已登记的成品。文件有效时直接复用，即使只有读取器也能读取。缺失、为空或失效时才重新生成。读写器独立选版、按端复用，首次实际写盘时才构造写入器。需要生成但没有对应写入器时返回 `NO_WRITER`，不会执行注解方法。读取器发现格式错误可抛出 `IOException`，本次读取会尝试一次重建。

`@Bake` 方法必须同步返回 `DataObject`。返回 `null`、包含 `errorCode`、生成抛出异常或写入失败时保留先前成品，读取桥返回 `BAKE_FAILED`。生成后仍无法读取返回 `READ_FAILED`。每个桥拿到独立副本，可在成功后追加账号字段。无需订阅时省略脏标记。

参见[三种读取方式的句柄测试](../../../../../../test/java/org/blackhuhu/commandsystem/api/BakedReadCheck.java)和[游戏中的成品读取桥](../../../../../../defaultFileGameCheck/java/org/blackhuhu/commandsystem/database/BuildProbe.java)。

## 烘焙成品目录

数据库登记通用生成函数。启动事件与 `getBake().bake()` 通过无参系统指令 `bake` 发起全表检查。文件通知和动态提交通过定向指令 `bake {file}` 交给[烘焙后端](../subsystem/bake/BakeBackendImpl.java)。`submit` 与 `submitAsync` 接收普通函数和结果函数。成品只允许直接放在 `config/command_system/cache/` 或本端一级目录 `client/`、`server/`。登录、切号和账号创建不触发全表检查。控制包文件的读取和传输不写入烘焙目录。

底层 `BakeFunction.bake(BakePort)` 保持 `void`，不要给这个接口方法加 `@Bake`。需要自定义来源和业务校验时，继续使用 `getSources()`、`isValid()` 或 `watchBake`。同一个存储也可以另用独立的方法名声明返回数据的 `@Bake` 方法。

```java
private StorageChanges changes;

@Override public void init(DataObject shared) {
    changes = shared.get(DataStorage.CHANGES).orElseThrow().toJava(StorageChanges.class);
}

@Override public void bake(BakePort port) {
    changes.watchBake(port, source, product, this::generate);
}
```

`product` 位于 `build.BAKE` 定位的目录。可以在生成函数后追加依赖路径。框架在输入或成品被外部修改后重新检查，自己发布的成品只通知读取者。`generate(BakePort port)` 返回前必须完成写入。详见[文件监听游戏检查](../../../../../../defaultFileGameCheck/java/org/blackhuhu/commandsystem/database/WatchedBakeGameCheck.java)。

## 复测

### 玩家句柄验收

使用[玩家验收脚本](../../../../../../test/gradle/player-handle-check.gradle)启动隔离游戏。该脚本只装入验收所需的存储、注册句柄和场景，不会调用框架内部测试。

```text
gradle --offline --no-configuration-cache -I src/test/gradle/player-handle-check.gradle runPlayerHandleServerCheck runPlayerHandleClientCheck
```

[客户端](../../../../../../playerHandleCheck/java/org/blackhuhu/commandsystem/database/PlayerHandleClientCheck.java)通过 `client.call` 或 `client.remote().getHandle` 申请句柄，独立服用模拟玩家身份申请。业务操作统一调用 `handle.get(key, data)`，只从 `handle.getBridges()` 返回的获准桥查询脏标记。外部文件编辑用于模拟输入，成品内容和生成次数通过句柄读取。

| 测试注册键 | 验收内容 |
| --- | --- |
| `test:profile/root` | 本地与跨端数据隔离、只读授权、玩家写入、公共名称更新、断线重进与存档恢复 |
| `test:local-note` | 本地文件监听、刷新置净、拒绝跨端申请 |
| `test:watched-model` | 原文件创建与修改、外部改写及删除成品、自写防循环、重进复用 |
| `test:build-result` / `test:build-request` | 查看默认回调和烘焙结果，验证系统身份、完整路径、缺键和失败传递 |
| `get_build` | [根清单查键验收](../../../../../../defaultFileGameCheck/java/org/blackhuhu/commandsystem/database/BuildKeyScenario.java)覆盖同名键分端读取、普通文件、根节点、重载切换、脏标记和身份失效 |
| `file_web` / `test:web-gate` | [文件网验收](../../../../../../defaultFileGameCheck/java/org/blackhuhu/commandsystem/database/FileWebScenario.java)覆盖按后缀选版、双玩家依赖共享、别名、循环、脏标记、失败恢复、跨包限制与建网中途断线 |
| `lua_instance` / `test:lua-value` / `test:lua-functions` | [Lua 验收](../../../../../../defaultFileGameCheck/java/org/blackhuhu/commandsystem/database/LuaHandleScenario.java)覆盖真实编译、按帧刷新、并发复用、别名变化、编译失败恢复、实例归属、按键监听、取消与销毁、重开两次核对恢复与清理 |
| `test:lua-worker` | [轮转验收](../../../../../../defaultFileGameCheck/java/org/blackhuhu/commandsystem/database/LuaHandleScenario.java)通过测试宿主控制可用线程数，验证 A 积压 100 帧时 B 在第二轮执行。脚本都从 `lua_instance` 返回的 Ref 发起 |

`test:` 开头的注册项仅随测试运行加载。[文件验收](../../../../../../defaultFileGameCheck/java/org/blackhuhu/commandsystem/database/BuildHandleScenario.java)还调用正式的 `command_system` 和 `resource` 句柄，覆盖同一根清单、资源包重载、文件补缺和 Lua 原文刷新。报告位于 `build/player-handle-check/<本轮编号>/client/player-handles.txt` 和 `server/bake-watch-check.txt`。

### 框架内部回归

在仓库根目录使用 JDK 21 和 Gradle 8.8。账号游戏检查使用独立源集和新世界，报告位于 `build/account-game-check/<本轮编号>/`。烘焙和默认文件检查复用后端的隔离游戏目录。

```text
gradle --offline accountBridgeCheck databaseChannelCheck accountLifecycleCheck
gradle --offline databaseRegistrationCheck moduleChildrenCheck defaultFileCheck bakeQueueCheck dirtyDataCheck
gradle --offline build
gradle --offline --no-configuration-cache -I src/test/gradle/account-game-check.gradle runAccountClientCheck runAccountServerCheck
gradle --offline --no-configuration-cache -I src/test/gradle/backend-game-check.gradle -I src/test/gradle/default-file-game-check.gradle runBackendClientCheck runBackendServerCheck
```
