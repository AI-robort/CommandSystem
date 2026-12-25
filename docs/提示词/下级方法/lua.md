# Lua 方法与 LuaRef

**业务方通过数据库句柄取得 Ref，之后所有 Lua 函数调用都从这个 Ref 发起。** 扩展作者可以把 Java 方法注册成 Lua 函数，供脚本调用。

**`ref.call()` 已可异步执行 Lua 函数。** [Lua 代码库](../../../src/main/java/org/blackhuhu/commandsystem/subsystem/lua/LuaCodeLibrary.java)通过 [`file_web`](文件系统.md#文件网) 取得源码和依赖，交给本端 [Lua 核心](../../../src/main/java/org/blackhuhu/commandsystem/subsystem/lua/LuaKernelImpl.java)编译。[帧调度器](../../../src/main/java/org/blackhuhu/commandsystem/subsystem/lua/LuaScheduler.java)负责排队、时间片、异步唤醒和结果交付。调用方直接组合返回的 `CompletionStage<List<ValueContainer>>`，请勿在游戏主线程同步等待。

## 对外接口与内部分工

`luaRef` 和 `LuaFunction` 沿用 `api.zzz_read_only_interface.subsystem.lua` 下的对外接口。私有函数表、帧视图和注册注解位于 `api.subsystem.lua`。

框架内部的 [LuaKernel](../../../src/main/java/org/blackhuhu/commandsystem/api/subsystem/lua/LuaKernel.java) 负责绑定本端宿主、编译源码和装配账号内页面。[LuaSlice](../../../src/main/java/org/blackhuhu/commandsystem/api/subsystem/lua/LuaSlice.java) 负责推进一次调用、请求中断、取消和查询状态。[LuaThreadAccess](../../../src/main/java/org/blackhuhu/commandsystem/api/subsystem/lua/LuaThreadAccess.java) 只供 Mixin 路由当前协程。这些接口都不随 `ref` 或 `getFrames()` 交付。

| 使用者 | 接口 | 对外职责 |
| --- | --- | --- |
| 调用 Lua 的业务方 | [`luaRef`](../../../src/main/java/org/blackhuhu/commandsystem/api/zzz_read_only_interface/subsystem/lua/luaRef.java) | 代表一个已经取得的 Lua 实例。业务方持有它，直接通过它调用该实例的函数并取得结果 |
| 向 Lua 提供 Java 函数的扩展作者 | [`LuaFunction`](../../../src/main/java/org/blackhuhu/commandsystem/api/zzz_read_only_interface/subsystem/lua/LuaFunction.java) | 只接收脚本传入的位置参数，异步交付返回值。接口不接收 `LuaFrame` 或 `CommandFrame` |
| 需要绑定实例能力的业务方 | [`LuaPrivateFunctionTable`](../../../src/main/java/org/blackhuhu/commandsystem/api/subsystem/lua/LuaPrivateFunctionTable.java) | 管理同一次签发返回的 Ref 的私有 Java 函数，支持按完整函数键登记、查询和移除 |

**Java 调用 Lua。** 业务方沿用现有的数据库句柄和数据桥，向当前账号的 `lua_instance` 请求 Ref。取得 Ref 后，后续函数调用无需再次提交文件路径，也无需直接操作 Lua 注册表、后端或调度器。

### Java 函数注册

1. 在有无参构造器的宿主类上同时声明 [`@RegisterLuaHost("组名")`](../../../src/main/java/org/blackhuhu/commandsystem/api/subsystem/lua/RegisterLuaHost.java) 和 [`@Version`](../../../src/main/java/org/blackhuhu/commandsystem/api/zzz_read_only_interface/util/version/Version.java)。[注册处理器](../../../src/main/java/org/blackhuhu/commandsystem/register_list/LuaFunctionRegister.java)按逻辑端和组名选版。缺少有效版本时跳过整个类，落选类的方法不会补入胜出组。
2. 在胜出类直接声明的每个可调用实例方法上标 [`@RegisterLuaFunction`](../../../src/main/java/org/blackhuhu/commandsystem/api/subsystem/lua/RegisterLuaFunction.java)。方法签名遵循 `LuaFunction.function`，取注解别名或 Java 方法名，登记为 `组名.方法名`。方法随类选版。即使类实现了 `LuaFunction`，它的 `function` 方法也要显式标注。
3. 两级注解的 `side` 默认均为 `COMMON`。下级只能收窄所属组的端别。[本端函数表](../../../src/main/java/org/blackhuhu/commandsystem/subsystem/lua/LuaFunctions.java)首次解析函数时才创建宿主，同组所有方法共用该实例。

组名对应只读表，脚本只能调用表内的函数。以测试专用的 [`isolation` 宿主](../../../src/defaultFileGameCheck/java/org/blackhuhu/commandsystem/subsystem/lua/LuaKernelChecks.java) 为例，普通方法写成 `isolation.pause(...)`。注册键 `isolation.function` 在 Lua 中写成 `isolation["function"](...)`，因为 `function` 是保留字。也可为该方法标注 `@RegisterLuaFunction("run")`，改用 `isolation.run(...)`。

### Ref 私有函数

`lua_instance` 的 `read` 成功时同时返回 `ref` 和 `functions`。原有调用只需取 `ref`。需要绑定私有函数时，从同一份结果取得函数表。下面的 `data` 是成功回包，`sender` 是渲染层在接收[邮箱帧](../三大功能/GuiVM.md#邮箱帧与-lua)时取得的发送函数。

```java
var ref = data.get("ref").orElseThrow().toJava(luaRef.class);
var functions = data.get("functions").orElseThrow().toJava(LuaPrivateFunctionTable.class);
functions.put("mail.send", sender);
```

- 函数键沿用 `组名.方法名`，支持嵌套组。私有表的 `get` 和 `remove` 只操作本表。函数与分组不能占用同一路径。
- 脚本仍先解析导入别名、页内函数和私有值。访问 Java 宿主时按完整键优先使用本 Ref 的私有绑定，同组未覆盖的方法仍可用。移除私有覆盖后恢复原公共方法，公共宿主保持按端选版和懒加载。
- 同一个 Ref 的所有帧共享一张实时表。导入页、直接按别名调用和挂起恢复都沿用发起调用的 Ref。脚本局部变量保存的是按名查找的宿主入口。替换或移除会影响之后的调用，已发出的异步调用仍接收原结果。
- 页面顶层初始化由账号内的多个实例共享。需要私有宿主时，在脚本函数体内查找。代码页热更新保留原 Ref 的绑定。销毁、换入口或原授权失效后，旧表停止服务。
- 绑定只在本端运行期间有效，不写入世界。重开世界后需要由持有方重新登记。两个界面要向不同邮箱投递时，各自申请独立 Ref，可以共用同一份脚本和依赖页。

### 独立的 LuaFrame

[LuaFrame](../../../src/main/java/org/blackhuhu/commandsystem/api/subsystem/lua/LuaFrame.java) 由所属 Ref 保存。每次有效调用单独登记一帧。`getFrames()` 返回按登记顺序排列的只读列表，`cancel(callId)` 只取消本实例的指定帧。成功返回 `true`，原调用以 `CancellationException` 结束。重复取消或找不到帧返回 `false`。Java 函数的输入只包含脚本实参。

`getCallId()` 标识一次 Lua 函数调用。同一个 Ref 调用两次函数，`luaID` 相同，两个 `callId` 各自独立。玩家取得的帧视图只含调用 ID 和所属 Ref，不能传入或取回后端指令帧。后端在调用时绑定来源，脚本无须接触指令帧。

```java
public interface LuaFrame {
    UUID getCallId();
    luaRef getRef();
}
```

### 从 Lua 查询数据库

[LuaDatabaseHost](../../../src/main/java/org/blackhuhu/commandsystem/subsystem/lua/LuaDatabaseHost.java) 用现有的 `@RegisterLuaHost("db")` 与 `@RegisterLuaFunction` 登记公共函数。普通脚本和 [HTML 模板的 onload](../三大功能/GuiVM.md#模板加载与查询) 都可调用。

| 调用 | 作用 |
| --- | --- |
| `db.read(handle, bridge, request, input)` | 通过签发当前 Ref 的本端权限申请句柄，再执行对应桥 |
| `db.remote(handle, bridge, request, input)` | 仅客户端提供，沿当前玩家的真实连接向服务端申请并调用。系统身份不能跨端 |

前两个参数是句柄键和桥键。第三个参数是申请句柄时的表，第四个参数是调用桥时的表。两者都可以省略或传 `nil`。例如只给调用桥传参数时使用 `db.remote("control_pack", "detail", nil, { key = key })`。玩家身份、账号和逻辑端均由框架确定。脚本拿到一张结果表，空对象对应空表，业务错误保留 `errorCode`，不能传输的结果返回 `NOT_TRANSFERABLE`。

宿主返回异步结果，当前帧挂起等待，其他帧仍可执行。模板加载期间，查询依赖随当前 Lua 调用帧穿过等待、换线程和子页调用，结束后只交给发起本次加载的页面。普通调用不会把依赖登记到其他页面。

### 从 Lua 调用指令

[内置宿主](../../../src/main/java/org/blackhuhu/commandsystem/subsystem/lua/LuaCommandHost.java)只提供 `command.exec(text)`。传一条完整的指令字符串，沿用[后端指令树](../三大功能/后端.md#指令树)的注册、参数解析、调用方向和权限检查。它只匹配项目登记的后端指令。脚本不能另传玩家、目标端或帧。

```lua
function request(text)
    local reply = command.exec(text)
    if reply.errorCode then
        return nil, reply.errorCode
    end
    return reply
end
```

脚本在调用处等待，调度器可以继续推进其他帧。回包后得到一张表，字段来自指令的 `DataObject`。空结果对应空表。业务失败保留 `errorCode` 和其余可转换的业务字段。参数缺失、多传参数、传入非字符串或空白文本会得到 `INVALID_ARGUMENT`。未匹配指令返回 `UNKNOWN_COMMAND`。结果含帧、句柄、没有 Lua 解码器的字段或无法精确表示的整数时，整张表替换为 `{errorCode = "NOT_TRANSFERABLE"}`。宿主异常可用 `pcall` 处理。

| 脚本从哪里启动 | 执行指令时使用的身份 |
| --- | --- |
| 界面等业务直接调用玩家的 Ref | 用签发该视图的原玩家连接发起根指令。可按指令声明在本端执行或向对端转发 |
| 系统直接调用系统 Ref | 用本端系统身份执行，跨端返回 `FORBIDDEN` |
| 指令方法通过 Ref 调用 Lua | 每次 `command.exec` 都是[原帧的子调用](../三大功能/后端.md#指令通过-lua-发起子调用)。换线程或切端继续共用深度和次数。换玩家或借用系统 Ref 返回 `FORBIDDEN`，父帧结束后返回 `FRAME_CLOSED` |
| 世界重开后恢复的待执行帧 | 不沿用旧身份，调用指令返回 `FORBIDDEN` |

调用来源跟随每一帧。玩家退出、切换账号或原连接失效后，旧授权不能交付指令数据。等待中的调用可能收到 `REAPPLY` 或 `DISCONNECTED`。取消 Lua 帧或等待超时不会撤销已执行的指令，框架不会自动重发。

### 多参数与多返回值

Java 调用 Lua 和 Lua 调用 Java 都按位置传递 `List<ValueContainer>`，异步返回 `CompletionStage<List<ValueContainer>>`。数据库句柄仍通过 `DataObject` 交付 Ref，后端指令仍按原协议返回 `DataObject`。接口中的调用部分如下。

```java
// luaRef
CompletionStage<List<ValueContainer>> call(String function, List<ValueContainer> args);
CompletionStage<List<ValueContainer>> call(List<String> imports, String function, List<ValueContainer> args);

// LuaFunction
CompletionStage<List<ValueContainer>> function(List<ValueContainer> args);
```

外层列表的长度就是实参或返回值的实际个数。按 Lua 实际交付的数量逐项转换，保留中间和末尾的 `nil`。每个位置都有一个 [ValueContainer](../../../src/main/java/org/blackhuhu/commandsystem/api/zzz_read_only_interface/data/ValueContainer.java)，其中 `value.current().isNull()` 表示显式 `nil`。禁止用 Java `null` 占位。缺少转换器时应报告对应位置的转换错误，不能跳过元素或替换成 `nil`。

| Lua 返回语句 | 列表长度 | 各位置的内容 |
| --- | --- | --- |
| `return` | 0 | 空列表 |
| `return nil` | 1 | 一个显式空值 |
| `return 7, nil, 9, nil` | 4 | 第 2、4 个容器都是显式空值 |
| `return {7, 9}` | 1 | 一个容器承载整张 Lua 表 |

## 从文件路径取得 Ref

**每个 Ref 都有一个 `luaID`。** 调用方可以指定，省略时由 Lua 系统生成当前账号未占用的 UUID 字符串。`getLuaID()` 始终返回实际标识。ID 用于账号内的实例定位，不决定创建来源、回收方式或持久化。

[`lua_instance`](../../../src/main/java/org/blackhuhu/commandsystem/database/lua/LuaStorage.java) 在两端分别签发本地句柄。申请时传 `path`，可选 `luaID` 和 `creation`。`creation` 接受 `luaRef.Creation.MANUAL` 或 `AUTOMATIC`，也接受同名字符串，默认 `MANUAL`。重取不会改变最初的来源，`getCreation()` 返回字符串 `"MANUAL"` 或 `"AUTOMATIC"`。

```java
var input = new org.blackhuhu.commandsystem.util.data_object.DataObject(
        Map.of("path", "scripts/main.lua", "luaID", "screen", "creation", "MANUAL"));
var handle = ClientManager.getInstance().call("lua_instance", input);
CompletionStage<List<ValueContainer>> result = handle.get("read", null).thenCompose(data -> {
    if (data.get("errorCode").isPresent()) {
        var code = data.get("errorCode").orElseThrow().toJava(String.class);
        return CompletableFuture.failedStage(new IllegalStateException(code));
    }
    var ref = data.get("ref").orElseThrow().toJava(luaRef.class);
    return ref.call("main", List.of());
});
```

检查 `errorCode` 后，从 `data.get("ref").orElseThrow().toJava(luaRef.class)` 取得本端实例。服务端用本端管理器和已核验的身份申请。客户端不能通过玩家连接取得服务端的 Java 引用。

如果入口脚本定义了 `function main() return 7, nil, 9, nil end`，上面的 `result` 会交付四个容器。函数缺失、运行错误、参数转换失败等情况让调用异常完成。应先处理申请句柄时的业务错误，再单独处理函数调用的异步异常。

| 本次请求 | `lua_instance` 的处理 | 调用方取得 |
| --- | --- | --- |
| 只给文件路径 | 每次都生成一个当前账号下未被占用的 `luaID`，再新建实例 | 新 Ref，私有状态独立 |
| 当前账号已有该 `luaID`，入口路径相同 | 取回已有实例，保留其私有状态 | 原 Ref |
| 当前账号已有该 `luaID`，入口路径不同 | 先销毁旧路径的 Ref，再按新路径创建实例并绑定原 `luaID` | 新 Ref，私有状态独立 |
| 给出路径和 `luaID`，当前账号没有对应实例 | 用指定的 `luaID` 创建并登记实例 | 新 Ref，后续可按该 ID 取回 |

### 文件网和代码页

客户端和服务端的 `lua_instance` 都接受 `.lua` 或 `.html` 入口。例如传入 `{"path":"ui/main.html"}`，通过 `get("read", null)` 取得 `ref`，就能调用文件内具名的 Lua 函数。这个操作只申请脚本实例，无需创建界面。模板使用的实例由 [HTML 层](../三大功能/GuiVM.md#虚拟节点的-lua-嵌入和触发)独立申请。

1. Lua 自己申请 `file_web` 并持有本次授权的读取句柄。按本端选中的文件解析器确认入口具备脚本能力。用 [LuaFile](../../../src/main/java/org/blackhuhu/commandsystem/api/subsystem/lua/LuaFile.java) 的 `getLuaSource()` 编译源码，只沿 `getLuaImports()` 返回的别名连接子页。一个文件可以有多个别名，两个分支也能引用同一页。HTML 样式和仅用于模板展开的导入不产生代码依赖。
2. 同一逻辑端的代码库保留公共文件网版本和编译原型。每个入口版本有完整的代码页关系。解析过程先准备子页，公共依赖只编译一次。遇到循环导入返回 `LUA_IMPORT_CYCLE`，语法错误返回 `LUA_COMPILE_ERROR`，取实例时不执行脚本。
3. 账号在授权提交成功后登记实例。换入口时先验证新代码，再于提交时销毁旧 Ref 及其帧，防止失败申请破坏原数据。省略 ID 时，同一句柄连续读取也会创建独立实例。

**文件网置脏后，下一帧需要代码时才刷新。** 入口或任意依赖变化时，公共监听只标记旧版本失效。读写私有值、查看帧、以同一授权重取同 ID 同路径的 Ref 都不会触发刷新。业务方直接调用 `ref.call(...)`，无需保留申请句柄、检查脏标记或自行比较代码页。

- 新帧先检查所持文件网版本。版本有效时直接解析别名。版本失效时，首帧用原账号绑定异步重读 `file_web`，同一视图的其他新帧一起等待。多个 Ref 可复用本端同一版本的解析和编译结果，每个绑定分别复核来源权限。
- 等待期间可用 `getFrames()` 查看和取消调用。刷新成功后按新别名逐帧绑定，已经绑定的帧继续使用原代码页。只有通过校验的帧才能进入恢复记录。已取消的调用和已销毁的 Ref 不会因刷新完成而复活。
- 刷新途中版本又失效时，仍有有效授权的调用自动重试一次。持续变化、读取失败或编译失败时，等待该版本的调用以异常结束。别名失效只影响用到该别名的新调用。旧帧和私有值保留，修复文件后用原 Ref 再次调用即可。
- `lua_instance` 的 `read` 桥还接收私有值和帧变化通知。其脏标记独立于代码版本，重取仍待刷新的 Ref 时保持为脏。代码更新完成后，可通过句柄重读确认当前状态。

```mermaid
flowchart TD
    request["lua_instance 申请"] --> web["Lua 调用 file_web 读取入口及依赖"]
    web --> library["本端代码库复用文件网版本和编译原型"]
    library --> account["当前账号按 luaID 和入口选择 Ref"]
    account --> ref["ref 字段交付本端授权视图"]
    ref --> call["call 登记新帧"]
    call --> current{"文件网版本有效？"}
    current -->|是| bind["按别名绑定代码页"]
    current -->|否| refresh["原授权重读文件网，按需编译变化的源码"]
    refresh -->|成功| bind
    refresh -->|失败| fail["结束等待中的调用，保留旧帧"]
    bind --> active["所属 Ref 保存帧和私有状态"]
    active --> save["有待恢复帧时提交账号子节点"]
    active --> cancel["按 callId 取消，或销毁整个 Ref"]
    active --> backend["Lua 后端调度和执行"]
    backend --> result["提交字段变化，移除已结束帧并交付结果"]
```

例如，同一账号连续四次请求 `ai/patrol.lua`。前两次省略 `luaID`，得到自动分配了不同 ID 的 A 和 B。第三次指定此前不存在的 ID，得到 C。第四次再用同一个 ID，取回 C。入口和依赖未变时，四次请求共用一张文件网，得到三个实例。此时还没有函数运行帧。随后通过 C 调用两次巡逻函数，才会产生两份独立的运行帧。

如果再用 C 的 `luaID` 请求 `ai/guard.lua`，`lua_instance` 先销毁 C，再按新路径创建 D。此后用这个 ID 和 `ai/guard.lua` 取回的是 D。A 和 B 仍可使用 `ai/patrol.lua` 的文件网，其他账号的同名 ID 也不受影响。

## 一个实例与一次调用

- **LuaRef** 是一个脚本运行实例，持有自己的私有状态，以及名下排队、运行中和挂起的帧。共用同一份源码的多个 Ref 各自管理自己的帧。
- **运行帧** 表示对某个 Ref 的一次函数调用。Ref 保存调用 ID、函数、别名路径和位置参数。由本端后端取出就绪帧，挂起和唤醒不改变帧的归属。
- **账号** 决定 Ref 和运行帧的归属。玩家下线或切换绑定时，旧视图失效，服务端账号和活动帧保留。重新取得有效授权后可以取回同一账号的实例。

关服时按账号和 `luaID` 找到所属 Ref，再按 `callId` 区分该 Ref 下的各次调用。已有存档中的来源信息仅在内部保留，不向 Lua 调用方授予执行指令的权限。保存范围和恢复方式见[关服与最后一份快照](#关服与最后一份快照)。

### 创建来源和回收

| 创建来源 | 有帧时 | 空闲时 |
| --- | --- | --- |
| `MANUAL` | 账号强持有 | 账号继续持有，直到用户调用 `destroy()`、同 ID 换入口或账号运行期结束 |
| `AUTOMATIC` | 账号强持有，外部放下也不丢帧 | 账号只保留弱引用，外部仍持有时可继续使用，最后一个外部引用释放后允许垃圾回收 |

两种来源都只在有待恢复帧时保存。取消最后一帧会撤销恢复记录，内存中仍有效的实例保留私有数据。`put(key, value)` 保存独立数据，`get(key, dirty)` 可按键订阅变化，销毁会通知仍有效的读取者。

## 单核心与执行片段

每个逻辑端的后端注册表各登记一个 `lua` 模块。首次初始化 `lua_instance` 时，数据库取得本端模块句柄并持续占用到代码库释放。内置服务端与逻辑客户端使用不同的 Cobalt 0.9.9 `LuaState`，世界重开后服务端重新装配核心。

| 范围 | 保存什么 |
| --- | --- |
| 逻辑端 | 一个 `LuaState`、受限标准库、懒加载 Java 函数入口、共享的编译原型和代码页引用 |
| [代码页](../../../src/main/java/org/blackhuhu/commandsystem/subsystem/lua/LuaCodeLibrary.java) | 规范化的文件路径、`Prototype`、别名指向的依赖页。同一文件的源码与依赖版本都一致时，多个入口复用同一页 |
| [账号环境](../../../src/main/java/org/blackhuhu/commandsystem/subsystem/lua/LuaEnvironment.java) | 每版页面首次实际使用时依次初始化依赖和本页，整组成功后发布[闭包和默认值](../../../src/main/java/org/blackhuhu/commandsystem/subsystem/lua/LuaImage.java)。同一账号共用该版本的顶层 `local`，不同账号分别初始化 |
| [执行片段](../../../src/main/java/org/blackhuhu/commandsystem/subsystem/lua/LuaSlice.java) | 绑定调用的协程栈、局部变量、参数、私有字段工作副本、待交付的宿主结果和中断标志。退出片段时解除工作线程绑定 |

顶层初始化不允许调用 Java 宿主或挂起。运行时宿主仍只接收 `List<ValueContainer>`。异步结果未就绪时让出原协程，回包线程只交付数据，恢复时由取得执行权的线程转换返回值。空返回列表和显式 `nil` 必须区分。取消或销毁后，已取得的片段也拒绝继续运行。

[三个 Mixin](../../../src/main/resources/commandsystem.mixins.json)分别处理 `LuaState` 的当前协程和中断标志、`LuaThread` 的协程切换，以及解释器对共享上值的实际读写。线程只在运行片段时绑定现场，换线程后从同一个协程栈继续。访问受保护的共享单元前，先中断当前指令。再次进入时由本端核心串行执行这段共享操作，禁止中途等待宿主。未捕获异常或超出共享段的 50,000 次检查上限时，恢复该段备份的上值和表。回滚范围不包含此前已经完成的操作。

## 按 Ref 公平调度

**不同 Ref 可以并行执行。同一个 Ref 可以同时持有多帧，但同一时刻最多只有一帧执行。** 当前帧挂起或用完时间片后，其他就绪帧即可取得该 Ref 的执行权，无需等前一帧的函数返回。

### 执行权与时间分配

1. **按 Ref 轮转。** 每个逻辑端的 Lua 后端使用共享工作线程池。调度器维护就绪 Ref 队列，每个 Ref 维护自己的就绪帧队列。调度器先选 Ref，再从它名下取一帧。每轮给各就绪 Ref 相同的执行额度，一个 Ref 在调度器队列里最多占一个位置，名下所有帧共用这份额度。
2. **同一 Ref 独占执行权。** 工作线程取得 Ref 的执行权后才能运行其中一帧。当前片段退出并解除执行上下文绑定后，才可交还执行权。即使其他线程空闲，也不能同时进入同一个 Ref。
3. **允许换线程续跑。** 每一帧保留自己的协程、调用栈和局部变量。恢复时，取得执行权的工作线程从该帧的暂停位置继续。这个约定适用于同一次游戏运行，跨存档重启时的执行起点见[重启恢复规则](#重启恢复规则)。
4. **保留账号隔离。** 账号决定实例归属和存档。当前不按账号限制 Ref 数量，也不按账号划分执行时间。单人游戏同样执行时间片规则。

例如只有一条工作线程，Ref A 有 100 帧就绪，Ref B 只有 1 帧就绪。即使 A 先提交了全部调用，B 也应在 A 用完这一轮的执行额度后获得机会。若有两条空闲工作线程，A 和 B 可以各运行一帧。

HTML 文件实例按需取得 Ref。同文件实例中的普通标签共用一个 Ref，重复导入同一模板的各次展开独立持有 Ref。一个界面有 100 个脚本实例，其中 2 个有就绪帧，其余 98 个空闲或等待回包时，只有这 2 个 Ref 参与调度。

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

每端的普通工作线程数取可用处理器数减一，最少 2 条、最多 8 条。每次轮转给一帧 16,000 次 VM 检查额度，共享上值操作移交本端专用串行线程。沿用单次调用累计检查上限 16,384,000，时间片切换和挂起都不重置。异步宿主可通过自己的完成阶段表达事件、计时器或回包。若一直不完成，帧保留在 Ref 中，直至取消、销毁或停止。

[私有字段](../../../src/main/java/org/blackhuhu/commandsystem/subsystem/lua/LuaFields.java)在让出执行权和正常返回时写回，包含 Lua 表内部的修改。读取者按键收到变更通知。恢复时保留局部变量，重新读取已由其他帧或 Java 替换的字段。如果 Java 在当前片段运行期间替换了同一个待写字段，旧片段以冲突异常结束，保留 Java 的新值。失败只丢弃本段未提交的改动。

入口和各依赖页在同一个 Ref 中分别保存私有字段，根字段仍可用 `ref.get` 和 `ref.put` 访问。两个别名指向同一文件时共享该页的私有字段，不同文件的同名字段彼此独立。跨 Ref 的顶层 `local` 共享规则见[单核心与执行片段](#单核心与执行片段)。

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
| Lua 内部代码库 | 通过文件网取得脚本、依赖和可复用的代码页 | 仅在 Ref 的记录中保留重建所需的入口路径 |
| 每个账号的 Lua 节点 | 节点持有的 `luaID` 与 Ref 的对应关系 | 为各 Ref 分配子节点，由账号表统一保存已提交的快照 |
| 每个 LuaRef | 本实例的私有状态、全部活动帧和最近一次稳定快照 | 在本实例记录下保存需要恢复的帧及私有状态 |
| Lua 后端和调度器 | 就绪 Ref、执行额度和工作线程当前执行的帧 | 重启后按执行标记决定哪些帧可以重新调度 |

Lua 存储沿用 [DataStorage](../../../src/main/java/org/blackhuhu/commandsystem/api/database/storage/DataStorage.java)。同端只创建一个公共存储实例。账号私有的 Java 运行对象通过 `node.putLocal` 交给本账号节点持有。长期任务使用账号生命周期提供的节点，桥的临时节点在调用完成后失效。持久任务和启动清单通过服务端的[世界存档](../三大功能/数据库.md#世界存档)写入主世界的 `data/commandsystem_accounts.dat`，按账号 UUID 和完整存储路径隔离。客户端缓存不承担世界重开后的任务恢复。

### 保存哪些数据

**持久 Ref 的记录回答三个问题。** 重建哪个实例、从哪里取得脚本、还有哪些调用需要处理。

| 记录 | 保存内容 | 恢复时的用途 |
| --- | --- | --- |
| 实例身份 | `luaID` 和 `creation` | 在原账号下重建实例，并保留最初的创建来源 |
| 脚本入口 | `path` 规范化逻辑路径 | 经本端文件网重新取得源码和依赖 |
| 私有状态 | `values` 保存入口字段，`pages` 按规范化路径保存有变更的子页字段 | 恢复时兼容只有 `values` 的旧记录 |
| 未完成调用 | 调用 ID、函数名、别名路径、位置参数和 `started` | 仅 `started=false` 的调用可自动从入口启动，保留全部显式空值 |
| 旧版来源信息 | 兼容读取并保留已有的 `origin` 字段 | 仅作内部记录，不能据此恢复指令权限 |

同一个账号可以在换路径后复用 `luaID`。保存和恢复时要区分该 ID 先后绑定的实例，避免把旧 Ref 的私有状态或未完成调用交给新 Ref。

以上信息应来自同一个安全暂停点。Lua 模块将可恢复字段提取成独立的 `DataObject`。运行中的 LuaRef、LuaState、函数闭包、协程调用栈、工作线程、网络连接和未完成的 Java 异步对象都不直接写入世界存档。现有 [LuaSnapshot](../../../src/main/java/org/blackhuhu/commandsystem/util/data_object/snapshot/LuaSnapshot.java) 可以复制普通 Lua 数据，[SnapshotCodec](../../../src/main/java/org/blackhuhu/commandsystem/util/data_object/codec/SnapshotCodec.java) 要求整份世界快照可编码。

## 运行期间与普通保存

1. 创建需要跨世界重启继续运行的任务时，运行帧管理方在系统表的 `commandsystem:startup` 中登记该账号所需的存储。一个账号的多个 Ref 可以共用同一条登记。
2. 取 Ref 的桥在交付后结束。之后由 [LuaInstance](../../../src/main/java/org/blackhuhu/commandsystem/database/lua/LuaInstance.java) 在账号下管理每次调用。
3. 登记、首次取帧、私有值变化或调用结束时，[LuaAccount](../../../src/main/java/org/blackhuhu/commandsystem/database/lua/LuaAccount.java) 在本 Ref 的子节点一起提交私有数据和待恢复调用，普通保存使用已提交快照。
4. 任何来源的 Ref 失去最后一个待恢复帧时移除该 Ref 的恢复记录。该账号所有 Ref 均无待恢复帧时，撤销该账号的 Lua 启动目标。

以下示例展示后续支持控制包任务时的多路径登记。当前 Lua 数据层只登记自身的 `lua_instance`。

```java
plan.require(systemNode, accountUuid, "root_file", "control_pack");
plan.require(systemNode, accountUuid, "lua_instance");
```

各级存储键分别传入。重复登记同一路径只会产生一项目标，清单不为任务计数。最后一个依赖者结束时才调用对应的 `plan.remove(systemNode, accountUuid, ...)`。意外中断或正常关服时暂停的任务仍需要恢复，保留它们的登记。

## 世界重开后的重建顺序

服务端依据启动清单准备待恢复的账号，无需等玩家登录。没有任务的账号保持懒加载。重建保留原有 ID、私有值和待执行帧，确认未执行的调用才进入本次运行的就绪队列。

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
    ref --> frame["各 Ref 恢复自己的待执行帧"]
    frame --> replay{"明确记录尚未开始？"}
    replay -->|是| run["就绪帧参与公平调度"]
    replay -->|否| hold["保留记录，可查看或取消"]
```

1. **找账号。** 世界就绪后只从系统表读取一份启动清单。数据库直接按账号 UUID 找表，包含没有玩家绑定的账号。系统入口负责指定目标，恢复后的任务仍归原账号。
2. **读回记录。** Lua 存储在 [`load(node, initial)`](../三大功能/数据库.md#存储初始化数据) 中取得当前账号节点，通过 `childKeys()` 定位已保存的 Ref 分支。这里先整理需要重建的 Ref 和任务，避免在初始化期间执行脚本或请求尚未就绪的自身实例。
3. **统一启动。** [服务端管理器](../../../src/main/java/org/blackhuhu/commandsystem/database/ServerAccountManager.java) 等待本轮目标完成初始化，在主线程调用已就绪目标的 `start(node)`，Lua 模块异步重建代码页。
4. **重建待执行帧。** 用原账号权限按持久入口申请文件网，只为明确未执行的帧校验导入路径、绑定代码页并按原顺序入队。已开始的调用不自动重放。
5. **防止重复。** 普通读取、手动更新、玩家重连、切号和重复加载账号绑定都不再次触发这一轮 `start(node)`。即使清单仍列有某个账号，读回的记录里没有未完成任务时也无需启动脚本。

已删除的账号直接跳过。某个目标初始化失败时跳过该目标，其他目标继续恢复。脚本入口缺失或编译失败时保留恢复记录，修复来源后可再次申请。

## 关服与最后一份快照

每次变更提交一份稳定快照。关服结束旧运行期的等待，保留已经提交的恢复记录。

1. 数据库停止接受新调用，在独立的虚拟线程上调用已绑定账号节点的 [`stop(node)`](../../../src/main/java/org/blackhuhu/commandsystem/api/database/storage/StorageLifecycle.java)。Lua 调度器停止接收新任务，让运行帧到达安全暂停点，收集最后一份一致快照。涉及游戏世界的操作投递到对应的主线程。
2. 同一个账号在停止接收调用时冻结所有 Ref 的队列。仅等待正在执行的片段到达安全点，提交本段私有值和未完成调用。等待外部回包的帧沿用上次快照。账号表完成提交后即可结束 `stop(node)` 的异步阶段，Lua 不另行写盘。
3. **同一批存储共用 5 秒停止期限。** 表丢弃超时存储尚未保存的变更，沿用上次成功保存的快照。没有旧快照时保持缺失。其他正常存储继续保存。迟到的结果不能覆盖已经完成的存档。

例如世界保存时任务进度为 37，关服时已运行到 42。若调度器及时交付进度 42 的快照，下次重建就能读到 42。若停止超时，本轮仍保留 37。已保存的业务进度可由后续调用读取。

## 重启恢复规则

- **标识。** 自动 ID 已采用 UUID 字符串。当前账号的手动实例、自动实例和待恢复记录共同参与去重。
- **帧的关系。** 当前运行中的调用按帧保留指令来源。存档不携带连接或指令授权。重建后，业务方可以用当前有效身份取得 Ref 发起新的调用。
- **执行起点。** 已绑定代码页的新请求先保存 `started=false`，首次进入执行准备前先提交 `started=true`。重开时只自动启动明确标记为 `false` 的帧。已开始、等待宿主或缺少标记的旧记录保留原 ID 和私有值，可用 `getFrames()` 查看并用 `cancel(callId)` 清理。不会按原参数盲目重放，也不尝试恢复旧协程栈或网络请求。
- **持久范围。** 两类 Ref 均只保存有待恢复记录的实例。`started` 是账号快照的一部分。若进程崩溃或保存超时回退到较早快照，外部副作用仍需由业务按调用 ID 等信息去重。
- **脚本变更。** 世界关闭期间换包、升级或修改源码后，如何判断新代码能否沿用旧状态？重建失败后何时重试？
- **清单与快照的一致性。** 系统启动清单和账号的 Lua 快照分别保存。若一方超时，可能出现清单有目标但任务已结束，或快照里仍有任务但清单已撤销的情况。尤其要防止超时回退到旧快照时重新调度已经销毁的帧。具体校验与补偿方式待定。

## Lua 模块的验收场景

| 场景 | 预期结果 |
| --- | --- |
| 业务方通过数据库句柄取一次 Ref，再通过它连续调用两个函数 | 新建的 Ref 在返回前已交给当前账号的 `lua_instance` 管理。取 Ref 不创建函数运行帧，两次函数调用各自创建一帧 |
| 脚本从客户端发指令，服务端指令异步调用 Lua，再发回客户端 | 只有原玩家收到调用。通过 `toCompletableFuture()` 和异步执行器继续调用时仍受原指令深度、总次数和父帧生存期约束 |
| 玩家指令借用系统 Ref，或玩家离线后原指令才返回 | 前者被拒绝，后者无法交付旧连接的业务结果 |
| 回包嵌套了 `BlockPos` 或整数 `9007199254740993` | 返回 `NOT_TRANSFERABLE`。脚本不会拿到缺字段或整数被舍入的成功结果 |
| 多个 Ref 共用的依赖更换别名 | 置脏时不重读。首个新帧触发刷新，并发调用共用一份文件读取结果。旧帧保留原版本，新调用只认新别名 |
| 依赖出现语法错误，随后修复 | 原 Ref 的新调用收到编译异常。修复后直接通过同一个 Ref 调用成功登记，原帧和私有值保留 |
| 刷新中取消一帧或销毁实例 | 调用只结束一次。刷新结束不重新登记已结束的调用，其他有效实例正常取新版本 |
| 刷新时再次编辑入口或退出账号 | 再次编辑时复核文件网版本并重试一次。退出账号后旧授权的读取结果不能挂回实例 |
| 用更新后的别名调用，保存后重新打开世界 | 成功绑定新别名的帧保留调用 ID 和私有数据。失效别名对应的调用不进入恢复记录 |
| 扩展模块标记一个 Java 方法供 Lua 调用 | 自动扫描完成后方法已登记，扫描期间没有执行该方法。脚本调用对应函数时才执行 Java 方法并取得结果 |
| Java 通过 Ref 调用 Lua，Lua 把 `7, nil, 9, nil` 传给异步 Java 函数并原样返回 | 两个方向均收到四个值，第 2、4 个位置保留显式空值。`LuaFunction` 的唯一参数是实参列表 |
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
| 同一个 Ref 调用两次函数，关服前一次已完成、另一次仍在运行 | 按原标识重建 Ref，只恢复未完成的调用。帧视图只能查询调用 ID 和所属 Ref |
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
| 没有玩家在线时重开世界，之后登录、切号、重连 | 确认未运行的帧在原账号下自动启动一次，已经开始的帧保留记录，后续绑定变化不重复启动 |
| 账号最后一个待恢复任务结束，界面仍持有另一个由系统生成 `luaID` 的空闲 Ref | 撤销不再需要的启动目标，界面仍能通过原 Ref 取得私有数据，空闲 Ref 不写入存档 |
| 正常关服、停止超时、超时后迟到回调 | 分别验证最终快照、上次成功快照、其他节点正常保存及迟到结果失效 |

[玩家句柄验收](../../../src/defaultFileGameCheck/java/org/blackhuhu/commandsystem/database/LuaHandleScenario.java)从 `lua_instance` 的 `read` 桥取得 Ref，再通过 `ref.call()` 验证真实返回值。测试包括 8 个 Ref 的 1,024 次异步等待、同 Ref 交错返回 42、单个可用工作线程下的 100 对 1 轮转、共享更新与回滚、热刷新、迟到回包、中文诊断和两次世界重开。测试宿主只提供可控的等待和信号，正式代码负责推进全部调用。
