# 数据库

[客户端接口](../api/zzz_read_only_interface/database/ClientManager.java) 和 [服务端接口](../api/zzz_read_only_interface/database/ServerAccountManager.java) 定义对外方法。对应的 [客户端实现](ClientManager.java) 和 [服务端实现](ServerAccountManager.java) 各自持有本端唯一实例。`getInstance()` 只在这两个实现类中声明。退出存档后应丢弃旧服务端引用，进入新存档后重新取得管理器。逻辑端未运行时调用 `getInstance()` 会抛出 `IllegalStateException`。内部契约在 [api/database](../api/database/)。

| 目录 | 职责 |
| --- | --- |
| [register_list](../register_list/) | 数据保存工厂和句柄分别按逻辑端、键与版本选出实现 |
| [account](account/) | 管理单端的系统账号、注册表和队列，切号时撤销旧授权 |
| [server](server/) | 将账号、玩家绑定和分层存储快照写入主世界的 `commandsystem_accounts` |
| [subsystem/DataBase](../subsystem/DataBase/) | 提供客户端手势解析 |
| [table](table/) | 每张表按存储键管理加载任务、实例、下属工厂、更新与释放 |
| [handle](handle/) | 调用签发方法，筛选获准的返回键并生成句柄 |
| [bridge](bridge/) | 预加载、调用和提交前检查权限，跟踪变化并在交付前复核 |
| [cache](cache/) | 通过系统账号预热，按账号和返回键去重，验证并保存成品 |
| [network/database](../network/database/) | 按连接重组分段，绑定玩家入口，配对调用和回包，转发置脏与成品 |

[DatabaseEvents](../event/data_base/DatabaseEvents.java) 注册网络协议并按方向转交分段。[ClientDatabaseEvents](../event/data_base/ClientDatabaseEvents.java) 和 [ServerDatabaseEvents](../event/data_base/ServerDatabaseEvents.java) 各自负责本端生命周期和会话。文件读取和监听复用 [FileWatchEvents](../event/FileWatchEvents.java) 创建的本端服务。

## 调用

接口和实现类同名。调用 `getInstance()` 时导入 `database` 下的类，返回值的声明类型是 `api.zzz_read_only_interface.database` 下的接口。使用 `var` 也只能调用接口及其父接口公开的方法。启动、关闭、切换连接和烘焙调度由数据库内部处理。

```java
import org.blackhuhu.commandsystem.database.ClientManager;
import org.blackhuhu.commandsystem.database.ServerAccountManager;
```

```java
var client = ClientManager.getInstance();
DataHandle handle = client.call("commandsystem:gestures", null);
CompletionStage<DataObject> result = handle.get("resolve", input);
```

[手势存储](../subsystem/DataBase/GestureStorage.java) 接收组合键到手势键的映射。用 `client.getPlayerAccount().update("commandsystem:gestures", mapping)` 设置映射，完成后传入含字符串字段 `keys` 的调用参数，例如 `Ctrl+F`。返回字段为 `gesture`。

- 服务端通过 `ServerAccountManager.getInstance().call(identity, handleKey, request)` 选表。无身份入口拒绝申请。系统身份只用于本端。
- 跨端通过 `client.remote().getHandle(handleKey, request)` 申请。双方须声明对应的句柄和返回键。服务端只使用实际连接的玩家身份。
- `handle.key()` 成功时包含 `"200"`，失败时包含 `DataHandle.errorKey`。业务错误读取结果的 `errorCode` 字段。遇到 `REAPPLY` 重新申请。
- `handle.getBridges().get(name).prepare()` 只预加载。每次签发的桥独立持有脏标记，`getDirtyMark().getAsBoolean()` 只查询。读取开始时由桥置净。

## 注册和实现

[自动注册清单](../register_list/AutoRegistryHandler.java) 中有两条并列规则。两个类各自直接声明 `@Version`，按逻辑端独立选版。工厂键和句柄键可以同名。同类同键时高版本胜出，等价版本记录冲突并保留先登记者。

- [手势存储](../subsystem/DataBase/GestureStorage.java) 用 `@RegisterDatabase` 登记无参工厂。存储类实现 `DataStorage`，由数据表管理实例。
- [手势句柄](../subsystem/DataBase/GestureHandle.java) 用 `@RegisterDataHandle` 登记静态签发入口。每个句柄类只声明一个静态 `getHandle`，需要原句柄键时可在参数中间加上 `String key`。旧的写法需将方法上的注册注解移到独立的句柄类上，`@Bake` 仍标在签发方法上。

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

`wrap` 接收未绑定的实例方法和权限条件。写操作用 `write`，异步准备只生成提交动作，真正的修改放到返回的 `Supplier<DataObject>` 中。参见 [测试存储](../../../../../../databaseGameCheck/java/org/blackhuhu/commandsystem/database/TestCounter.java) 和 [测试句柄](../../../../../../databaseGameCheck/java/org/blackhuhu/commandsystem/database/TestCounterHandle.java)。

版本比较用于自动注册。运行时显式调用 `registerFactory` 和 `registerHandle` 直接替换本端对应的登记项，不参与自动选版。

`@Bake` 只对获准的读取桥生效。默认按账号隔离，仅无参读取命中。声明 `shared = true` 才跨账号共享。文件读取用 `source(path)` 声明依赖。无法完整编码的结果可在本地使用，跨端烘焙读取返回 `NOT_TRANSFERABLE`。

## 模块选择存储位置

每个 [DataStorage](../api/database/storage/DataStorage.java) 在 `init` 里决定是否读档，在 `load` 和 `save` 里决定读写位置和字段。下属存储也能单独选择。注册工厂和签发句柄的方式保持不变。

下面的模块在服务端使用世界存档，在客户端使用本地 JSON。初值里的 `restore` 是示例自行约定的开关。`count` 是模块自己的 `long` 字段。

```java
@Override public void init(DataObject data, Runnable load) {
    if (data.get("restore").map(v -> v.toJava(Boolean.class)).orElse(true)) {
        load.run();
    }
}

@Override public void load(DataStorage.Reader input) {
    var saved = input.hasWorld() ? input.world() : input.config("ui/counter.json");
    saved.ifPresent(data -> count = data.get("count").orElseThrow().toJava(Long.class));
}

@Override public void save(DataStorage.Writer output) {
    DataObject data = new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("count", count));
    if (output.hasWorld()) output.world(data);
    else output.config("ui/counter.json", data);
}
```

只使用文件的模块可以在两端直接调用 `input.config("ui/counter.json")` 和 `output.config("ui/counter.json", data)`。同一模块也可以分别把不同字段写入两个位置。没有调用写入方法的目标保留原值。旧模块的 `load(DataObject)` 和 `save()` 继续由默认实现接入服务端世界存档，原来的 `null` 仍表示保留旧值。

| 选择 | 实际位置 |
| --- | --- |
| 服务端 `world()` | 主世界 `data/commandsystem_accounts.dat`，按账号 UUID 和完整存储键路径隔离 |
| 服务端 `config("ui/counter.json")` | `config/command_system/storage/server/<账号 UUID>/ui/counter.json`，系统账号使用自己的 UUID |
| 客户端 `config("ui/counter.json")` | `config/command_system/storage/client/player/ui/counter.json` 或 `client/system/ui/counter.json` |

客户端玩家表只存本机设置，同一客户端换号后共用这些设置。依赖服务端账号的数据应由服务端保存。配置文件名由模块指定，同一张表内应分配不同的相对路径。路径以 `/` 分隔，不能使用绝对路径、上级目录或符号链接。文件格式由本端[文件读写器](../api/database/file/DataFileReader.java)按后缀选择，内置 JSON 是 UTF-8 对象。

- 首次创建和释放后重建时，`load.run()` 只在本次同步 `init` 中有效，最多进入一次 `load(Reader)`。手动更新已加载的实例不重新读档。文件或快照缺失时返回 `Optional.empty()`，损坏时报告读取失败。只接收初值的模块仍可用单参数 `init`。
- 读写入口只在对应回调内有效。服务端普通保存只采集空闲树。释放和正常退出时，按子到父依次调用 `save(Writer)` 和 `saveOnRelease()`。两端都会等待已受理的操作完成。切换客户端连接时，旧授权立即失效，新表首次读取等待旧表写完。
- [StorageSlot](table/StorageSlot.java) 管理生命周期。[StorageIO](table/StorageIO.java) 收集一棵树的写入，[ConfigFiles](table/ConfigFiles.java) 负责配置目录和文件操作。模块回调失败时不发布本轮收集的数据。内置 JSON 逐文件替换，多个文件和世界存档之间没有跨文件事务。

参见[注册存储和配置测试](../../../../../../test/java/org/blackhuhu/commandsystem/api/DatabaseConfigCheck.java)及[世界存档与关闭测试](../../../../../../test/java/org/blackhuhu/commandsystem/api/DatabaseStorageCheck.java)。

## 烘焙成品目录

客户端用 `config/command_system/cache/client/`，内置服务端和独立服务端用 `config/command_system/cache/server/`。目录在首次写入时创建，下面按账号或共享范围存放 `.csb` 文件。待写快照达到 8 MiB、每隔 30 秒或正常关闭时批量写盘。只有通过完整性检查且仍有效的成品会写入。

## 复测

在仓库根目录使用 JDK 21 和 Gradle 8.8。游戏检查使用独立源集和新世界，报告位于 `build/database-game-check/<本轮编号>/`。

```text
gradle --offline databaseCheck
gradle --offline databaseCheck --args=timeout
gradle --offline build
gradle --offline --no-configuration-cache -I src/test/gradle/database-game-check.gradle runDatabaseClientCheck runDatabaseServerCheck
```
