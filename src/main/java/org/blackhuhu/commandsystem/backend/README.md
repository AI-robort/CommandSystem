# 后端指令

每端一个后端注册表，一棵指令树。入口是 [ClientBackend](ClientBackend.java) 和 [ServerBackend](ServerBackend.java)，`getInstance()` 分别返回[客户端接口](../api/zzz_read_only_interface/backend/ClientBackend.java)和[服务端接口](../api/zzz_read_only_interface/backend/ServerBackend.java)。注册表实现位于 [BackendRegistryImpl](BackendRegistryImpl.java)，[注册桥](../register_list/BackendMethodRegister.java)负责选版并传递声明。

## 调用

`@RegisterCommand` 的 `caller` 默认是 `RegisterCommand.Caller.BOTH`。`PLAYER` 只接受真实玩家，`SYSTEM` 只接受本端系统。调用端和执行端各自按指令声明核验原始身份，拒绝时返回 `FORBIDDEN`。

[烘焙后端](bake/BakeBackendImpl.java)在两端分别登记两条系统指令。启动事件用 `bake` 检查全部声明。`bake {"request":"preview#bake"}` 检查单个入口。客户端可用 `bake {"request":["control_pack:gui","control_pack:script"]}` 一次准备当前选包的两个入口。动态文件和结果函数通过 [BakeService](../api/database/cache/BakeService.java) 走定向指令。

下面的命令来自[游戏测试](../../../../../../backendGameCheck/java/org/blackhuhu/commandsystem/backend/)。实际可用的命令由业务模块登记。

[`lua` 后端模块](../subsystem/lua/LuaKernelImpl.java)由本端 `lua_instance` 代码库按需取得，复用一个 Cobalt VM。它不注册玩家指令。三个 [Mixin](../../../../../resources/commandsystem.mixins.json) 将协程和中断定位到当前片段，并在共享上值读写前让出控制权。详见 [Lua 单核心与执行片段](../../../../../../../docs/提示词/下级方法/lua.md#单核心与执行片段)。

[帧调度器](../subsystem/lua/LuaScheduler.java)由本端代码库持有。`ref.call()` 自动提交就绪帧，普通执行按 Ref 使用工作池，共享上值操作移交串行线程。宿主异步返回时，只有原调用仍有效才能唤醒它。脚本与结果处理见[按 Ref 公平调度](../../../../../../../docs/提示词/下级方法/lua.md#按-ref-公平调度)。

[Lua 脚本通过 `command.exec(text)` 调用指令](../../../../../../../docs/提示词/下级方法/lua.md#从-lua-调用指令)。界面脚本使用原玩家连接，系统脚本只能调用本端，指令启动的脚本沿用原指令链。指令方法应返回包含 `ref.call(...)` 的异步阶段，使脚本发起子调用时父帧仍然有效。

```java
import org.blackhuhu.commandsystem.backend.ClientBackend;
import org.blackhuhu.commandsystem.backend.ServerBackend;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;
```

```java
// 在客户端，player 是当前本地玩家。
CallIdentity.PlayerIdentity who = player::getUUID;
var result = ClientBackend.getInstance().function(who, "probe local");

// 在服务端，本端内部服务可以不依赖在线玩家。
var system = new CallIdentity.SystemIdentity() {};
var local = ServerBackend.getInstance().function(system, "probe system");
```

调用返回 `CompletionStage<DataObject>`。通过 `thenCompose` 串接异步操作，游戏主线程不要阻塞等待。可预期的失败通过 `errorCode` 字段返回。业务执行异常会使阶段异常完成。跨端等待上限为 30 秒，超时不意味着对端没有执行。

## 登记

在实现 [BackendMethod](../api/zzz_read_only_interface/backend/BackendMethod.java) 的类上声明 `@Version` 和 `@RegisterBackend(key = "test:server", side = Side.SERVER)`。类提供无参构造器，按 `Module` 契约实现初始化和保存。每个具体指令方法标注 `@RegisterCommand`。类的端别决定在哪执行，方法的端别决定从哪一端发起。

下例是类内的方法片段。完整示例见[服务端模块](../../../../../../backendGameCheck/java/org/blackhuhu/commandsystem/backend/BackendProbe.java)和[客户端模块](../../../../../../backendGameCheck/java/org/blackhuhu/commandsystem/backend/BackendClientMethods.java)。

```java
@RegisterCommand(template = "probe inspect <slot:long>", side = Side.CLIENT)
CompletionStage<DataObject> inspect(CommandFrame frame, DataObject input) {
    long slot = input.get("slot").orElseThrow().toJava(Long.class);
    return frame.call("probe focus " + slot);
}
```

- 指令签名与 [CommandFunction](../api/zzz_read_only_interface/backend/CommandFunction.java) 一致。也可省略帧参数。输入和返回值中的 `DataObject` 使用 [API 接口](../api/zzz_read_only_interface/DataObject.java)。
- 子调用通过 [CommandFrame](../api/backend/CommandFrame.java) 的 `call` 发起，通过 `getIdentity()` 取得原身份。玩家可以调用对应端允许的跨端指令，系统只能在本端调用。两端共用深度 32 和每根 1024 次子调用上限。
- 手动注册限本端。先调用 `registerBackend(key, MyBackend.class)`，再用 `registerCommand(template, key, method)` 传入该类直接声明的 `java.lang.reflect.Method`。注册时无需构造实例。按键调用 `update` 更新初值，`release` 只释放空闲实例。
- 指令树只保存声明，首次实际调用才执行 `init`。同一端、同一后端键下的所有调用共用模块实例。不要在实例字段里保存当前玩家或帧。
- 路径优先匹配固定词，走不通才退回参数分支。命中终点后绑定类型，转换失败不会改投其他方法。详见[后端设计与测试](../../../../../../../docs/提示词/三大功能/后端.md)。

## 复测

从项目根目录使用 JDK 21 和 Gradle 8.8。游戏检查只使用本轮创建的目录和世界。报告位于 `build/backend-game-check/<编号>/result.txt` 和 `server-result.txt`。

```text
gradle --offline backendCheck
gradle --offline build
gradle --offline --no-configuration-cache -I src/test/gradle/backend-game-check.gradle runBackendClientCheck runBackendServerCheck
```
