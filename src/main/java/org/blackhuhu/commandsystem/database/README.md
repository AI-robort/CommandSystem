# 数据库

[客户端接口](../api/zzz_read_only_interface/database/ClientManager.java) 和 [服务端接口](../api/zzz_read_only_interface/database/ServerAccountManager.java) 定义对外方法。对应的 [客户端实现](client/ClientManager.java) 和 [服务端实现](server/ServerAccountManager.java) 各自持有本端唯一实例。`getInstance()` 只在这两个实现类中声明。退出存档后应丢弃旧服务端引用，进入新存档后重新取得管理器。逻辑端未运行时调用 `getInstance()` 会抛出 `IllegalStateException`。内部契约在 [api/database](../api/database/)。

| 目录 | 职责 |
| --- | --- |
| [registry](registry/) | 按逻辑端和版本选类，登记工厂及静态签发方法 |
| [account](account/) | 管理单端的系统账号、注册表和队列，切号时撤销旧授权 |
| [server](server/) | 管理玩家绑定和账号表，将 UUID 映射写入主世界的 `commandsystem_accounts` |
| [client](client/) | 管理本地玩家表、跨端入口和手势解析 |
| [table](table/) | 每张表按存储键管理加载任务、实例、下属工厂、更新与释放 |
| [handle](handle/) | 调用签发方法，筛选获准的返回键并生成句柄 |
| [bridge](bridge/) | 预加载、调用和提交前检查权限，跟踪变化并在交付前复核 |
| [cache](cache/) | 通过系统账号预热，按账号和返回键去重，验证并保存成品 |
| [network](network/) | 按连接重组分段，绑定玩家入口，配对调用和回包，转发置脏与成品 |

[DatabaseEvents](DatabaseEvents.java) 注册网络协议并按方向转交分段。[ClientDatabaseEvents](client/ClientDatabaseEvents.java) 和 [ServerDatabaseEvents](server/ServerDatabaseEvents.java) 各自负责本端生命周期和会话。文件读取和监听复用 [FileWatchEvents](../event/FileWatchEvents.java) 创建的本端服务。

## 调用

接口和实现类同名。调用 `getInstance()` 时导入 `database` 下的类，返回值的声明类型是 `api.zzz_read_only_interface.database` 下的接口。使用 `var` 也只能调用接口及其父接口公开的方法。启动、关闭、切换连接和烘焙调度由数据库内部处理。

```java
import org.blackhuhu.commandsystem.database.client.ClientManager;
import org.blackhuhu.commandsystem.database.server.ServerAccountManager;
```

```java
var client = ClientManager.getInstance();
DataHandle handle = client.call("commandsystem:gestures", null);
CompletionStage<DataObject> result = handle.get("resolve", input);
```

[手势存储](client/GestureStorage.java) 接收组合键到手势键的映射。用 `client.getPlayerAccount().update("commandsystem:gestures", mapping)` 设置映射，完成后传入含字符串字段 `keys` 的调用参数，例如 `Ctrl+F`。返回字段为 `gesture`。

- 服务端通过 `ServerAccountManager.getInstance().call(identity, handleKey, request)` 选表。无身份入口拒绝申请。系统身份只用于本端。
- 跨端通过 `client.remote().getHandle(handleKey, request)` 申请。双方须声明对应的句柄和返回键。服务端只使用实际连接的玩家身份。
- `handle.key()` 成功时包含 `"200"`，失败时包含 `DataHandle.errorKey`。业务错误读取结果的 `errorCode` 字段。遇到 `REAPPLY` 重新申请。
- `handle.getBridges().get(name).prepare()` 只预加载。每次签发的桥独立持有脏标记，`getDirtyMark().getAsBoolean()` 只查询。读取开始时由桥置净。

## 注册和实现

[自动注册清单](../register_list/AutoRegistryHandler.java) 将 `@RegisterDatabase` 与 `@RegisterDataHandle` 接到两阶段扫描。上级类直接声明 `@Version`。实现 `DataStorage` 的类需要无参构造器，纯静态句柄组也可独立登记。签发方法可以省略中间的注册键参数。

```java
@RegisterDataHandle("profile")
static DataHandle issue(DataTable table, String key, DataObject request) {
    var storage = table.bridges("profiles", ProfileStorage.class);
    return table.handle(Map.of("summary", storage.wrap(ProfileStorage::read, () -> true)));
}
```

`wrap` 接收未绑定的实例方法和权限条件。写操作用 `write`，异步准备只生成提交动作，真正的修改放到返回的 `Supplier<DataObject>` 中。参见 [测试存储](../../../../../../databaseGameCheck/java/org/blackhuhu/commandsystem/database/TestCounter.java)。

`@Bake` 只对获准的读取桥生效。默认按账号隔离，仅无参读取命中。声明 `shared = true` 才跨账号共享。文件读取用 `source(path)` 声明依赖。无法完整编码的结果可在本地使用，跨端烘焙读取返回 `NOT_TRANSFERABLE`。

## 复测

在仓库根目录使用 JDK 21 和 Gradle 8.8。游戏检查使用独立源集和新世界，报告位于 `build/database-game-check/<本轮编号>/`。

```text
gradle --offline databaseCheck
gradle --offline databaseCheck --args=timeout
gradle --offline build
gradle --offline --no-configuration-cache -I src/test/gradle/database-game-check.gradle runDatabaseClientCheck runDatabaseServerCheck
```
