# 控制包选择与按需加载

> 项目和每个包根各有一份 [build.json](../../../database/command_system/build_config/README.md)。服务端读取公开清单与分区声明，正式访问按本次核验的文件图授权。

## 在游戏中使用

进入世界后按 H。左栏列出服务端发布的控制包。点击列表项，右栏显示该包的信息。左下方的“选择”按钮通过 HTML 的 `onclick` 调用 `control_pack select`，服务端确认后显示“已选择”。首次成功选择时创建账号，之后换包保留该账号。按 H 或 Esc 关闭页面。

以 `config/command_system/custom/demo/build.json` 为例。默认页面按需读取 `manifest` 中的 `name`、`author`、`version` 和 `description`，缺少名称时使用包键。如果包里只有公开清单，可以展示包信息，玩家暂时无法选择。

```json
{
  "manifest": {
    "name": "示例控制包",
    "author": "示例作者",
    "version": "1.0",
    "description": "这个包只提供清单信息。"
  }
}
```

H 键页面使用本地 [GUI 入口](../../../gui_vm/config/README.md) `selector`。未建号或未选包也能打开。页面在首棵渲染树发布后通过 `onload` 订阅清单，普通重绘和排布不会重复订阅。

## 服务端负责发现和读取

每个逻辑服务端维护一份索引，单机由集成服务端负责。启动和数据包重载时只在下面两个根内发现包。客户端不生成或上传选包清单，加入服务器时无需预装同名控制包。

| 来源 | 服务端扫描根 | 根下的有效入口 | 选包键 |
|---|---|---|---|
| 资源控制包 | `data/<命名空间>/control_pack/packs/` | `demo/build.json` | `resource:example:demo`，示例命名空间为 `example` |
| 自定义控制包 | `config/command_system/custom/` | `demo/build.json` 或 `demo.zip` 内的清单 | `custom:demo` |

服务端通过直属包根的 `build.json` 发现包，不递归发现子包。建索引时只解析总配置，并按注册元数据核对各分区指向的包根相对路径。只核对路径和文件类型，不读业务文件正文、不执行 Lua、不遍历 `preview/`。文件内容是否合法由各模块实际加载时判断。资源按命名空间隔离，采用服务端当前生效的数据包优先级。`control_pack/shared/`、旧的 `controlpacks/`、客户端 `assets/` 和展示副本都在扫描范围之外。

Database 初始化 [CommandSystemFiles](../../../database/command_system/CommandSystemFiles.java) 时，由文件系统准备 `config/command_system/` 和胜出注册项的固定子目录，包括 `custom/`、`builtin/`、`shared/`、`common/`、`components/` 以及 `cache/local/`、`cache/client/`、`cache/server/`。客户端另建 `custom_gui_setting/`。进入世界前即可放入自定义包。再次初始化只补齐缺失目录，保留已有内容。账号和存档各自的缓存路径由实际绑定决定。

ZIP 直接读取，接受根清单或单层目录内的唯一清单。同名有效目录优先于 ZIP，确定包根后不混读。忽略越界路径、链接和非法归档，单个坏包不阻塞其他包。

## 注册项与使用资格

由 [RegisterBuild](../../../database/command_system/build_config/RegisterBuild.java) 的 `side`、`required`、`requiredEntry` 和 `suffix` 决定。包作者只指定各个入口的位置。[ServerControlPackCatalog.WithBuild](ServerControlPackCatalog.java) 提供本轮检查所用的声明，普通文件处理模板不参与资格判定。

| 必需入口 | 登记端 | 包根相对路径示例 | 文件网键示例 |
|---|---|---|---|
| `client_build.gui.drone` | CLIENT | `ui/panel.json` | `controlPack:ui/panel.json` |
| `server_build.lua.main` | SERVER | `ui/rules.lua` | `controlPack:ui/rules.lua` |

- 仅统计同一包根、同一版本内已登记且路径合法的入口。该端至少有一个命中，并且全部必需入口都有对应的普通文件才算完整。空目录、未被声明的文件、`manifest` 与 `preview/` 均不计入。
- 必需入口按分区、模块和入口键核对。`client_build.gui.test` 无法代替 `client_build.gui.drone`。一个文件可由同端多个入口共用。两端共用的内容必须明确来自 `common_build`，目录名不参与授权。
- `COMMON` 注册项在两端独立选版。公共入口须同时符合两端声明。仅客户端或仅服务端注册的模块不能借公共分区满足对端资格。独立服核对客户端元数据时不加载客户端工厂。
- 列表只报告结构资格。正式选包时，服务端要在建号或换包提交前核对各端的可分发清单。普通入口只核对文件自身。只有允许导入的声明才按导入语法校验依赖。无法解析依赖或发现私有文件跨端引用时拒绝本次选择，保留原账号和选择。核验不运行 Lua，不创建 GuiVM 或游戏实体。

| 客户端完整 | 服务端完整 | 玩家 | AI |
|---|---|---|---|
| 否 | 否 | 不可选 | 不可用 |
| 是 | 否 | 不可选 | 不可用 |
| 否 | 是 | 不可选 | 仅限明确获准的 AI |
| 是 | 是 | 仍须通过玩家权限检查 | 仅限明确获准的 AI |

`eligibility(packKey)` 提供两端文件命中情况、缺失必需入口的模块键和结构资格。只有 `client_build.gui.test` 指向有效文件时 `hasClient` 可以为 true，`missingClient` 仍包含 `gui`。是否使用 HTML、引用是否有效以及按键表是否正确由客户端校验。

`canSelectForPlayer(playerId, packKey)` 按真实连接判断玩家权限，首次建号前也能查询。`canUseForAi(aiKey, packKey)` 由服务端按可信 AI 标识单独授权。没有匹配授权时拒绝。AI 不通过玩家指令选包，也不占用玩家账号。

服务端宿主可为某个 AI 替换整组授权。以下示例在服务端线程执行，`worker` 来自宿主确认的身份。授权只保存在本次服务端运行的内存中。传入 `Set.of()` 撤销全部授权。每次使用前都要再检查当前资格，查询本身不会加载或执行 AI。

```java
var database = DatabaseNetwork.server(server);
database.setAiControlPacks("worker", Set.of("custom:demo"));
boolean allowed = database.controlPacks().canUseForAi("worker", "custom:demo");
```

## 从列表到详情

1. **浏览列表**时，服务端使用已发布的索引。只传递公开的 `manifest` 对象，列表刷新、滚动和监听回执不再扫描业务目录或触发烘焙。
2. **查看详情**时，HTML 页面显式发出 `control_pack detail <pack>`。后端调用 [openPreview](ControlPackCatalog.java)，服务端复核当前玩家的可见性和预览权限后，只为这个包授权 `preview/`。仅服务端有数据的包默认对玩家隐藏，直接提交隐藏包的键也不能查看详情。
3. **正式选包**时，页面另行发出 `control_pack select <pack>`。可以跳过预览直接选包。所有获准展示但不符合玩家选择条件的条目均返回 `selectable = false`，默认页显示“不可选择”并禁用按钮。

## 清单按需取值

`build.json` 的 `manifest` 是普通 JSON 对象，最小包根配置为 `{"manifest": {}}`。解析结果按只读 [DataObject](../../../DataObject.java) 发布，字段和嵌套值均不允许外部提交变更。保留原始键名、对象层级、列表顺序、值类型及显式空值。解析器不预设业务字段，不填默认值，不将字符串自动当作文件路径。字段缺失或类型与页面预期不符时，由读取方决定如何处理。

服务端独立提供 `key`、`source` 和 `selectable`。只下发当前玩家的结果，服务端文件路径、缺项列表和 AI 授权信息留在服务端。清单中即使有同名字段也只存在于 `manifest` 内，不影响选包、权限或文件路径边界。**获准查看条目的玩家能读取整份清单**，私有配置只从 `server_build` 入口及其私有依赖取得。

下面只展示 `manifest` 字段值。字段名和文件名都由页面约定。

```json
{
  "display": {
    "title": "地面指挥系统",
    "cover": "icon.png",
    "details": "description.html"
  },
  "tags": ["地面", "指挥"]
}
```

对于这份清单，列表可以用 `entry.manifest().getString("display.title")` 读取标题，用 `entry.manifest().getList("tags")` 读取标签。可选字段可先用 `get(path)` 检查是否存在。打开详情后，`preview.fileKey(preview.manifest().getString("display.details"))` 返回完整预览键，实际持有该文件网入口才会请求正文。

## 包内目录

目录、ZIP 和资源包共用同一套路径规则。下面的 `ui/` 同时存放客户端页面和服务端脚本。`preview/` 仍是独立的可选预览根。

```text
data/example/control_pack/packs/demo/
├── build.json
├── preview/
│   ├── description.html
│   └── icon.png
└── ui/
    ├── panel.json
    ├── pages/main.html
    ├── pages/theme.css
    └── rules.lua
```

```json
{
  "manifest": { "name": "示例控制包" },
  "client_build": { "gui": { "drone": "ui/panel.json" } },
  "server_build": { "lua": { "main": "ui/rules.lua" } }
}
```

假设 `panel.json` 导入 `pages/main.html`，页面再导入 `theme.css`。客户端获准的包内清单恰好包含这三个文件。`ui/rules.lua` 只在服务端使用，即使客户端知道路径也不能枚举、查版本、订阅、读取或从缓存恢复。

正式选包后，[ControlPackTransfer.Selected](../transfer/ControlPackTransfer.java) 一次返回公共入口、客户端入口和去重后的包内文件版本表。没有公共分区时传空对象。服务端分区、总配置原文和原文指纹均不公开。文件图归属、公开范围冲突与重载规则见[Build 分区协议](../../../database/command_system/build_config/README.md#visibility)。

正式入口不能访问 `preview/`。外部引用继续由[文件网](../../file_web/README.md)逐跳检查，服务端不把玩家本机的共享资源作为包内文件分发。

## 预览的生命周期

打开详情无需已选包或已建号。服务端按实际连接复核目标包是否可见、是否允许预览，选择权限独立判断。没有预览目录也能读取清单。缺少某个文件时，仅该文件读取失败，不改写清单。越权、目标下架或请求过期时返回失败，不尝试其他包。

后端为页面持有 [ControlPackPreview](../preview/ControlPackPreview.java)。只有它的 `files()` 视图能使用本次预览键。示例包的详情页为 `controlPackPreview:resource:example:demo/description.html`。预览只允许静态 HTML、CSS 和图片，禁止 Lua、组件事件脚本和指令。外层选包页继续负责点击和确认。

切换详情、退出详情或关闭页面时，后端关闭原预览，取消其在途请求，释放文件网持有和监听。迟到的结果不能覆盖新页面。不同页面的预览互不覆盖。预览过期后，原有的键和缓存不能继续授予访问权限。

例如，账号已选 A，用户连续点击 B、C 的详情。即使 B 最后才返回，也只能展示 C。A 的 `currentKey`、文件根版本、缓存、订阅、LuaRef 和无人机页面均保持原状。

## 玩家能查看哪些文件

每次启动游戏，客户端在标题页出现前导出本机模组默认数据包中的控制包。进入世界后，服务端在启动和数据包重载时按当前生效的数据包刷新。单机的两次导出使用同一展示目录。多人客户端只导出本机模组自带的内容，不会下载整份服务端控制包。

例如资源文件 `data/commandsystem/control_pack/packs/skyline/build.json` 对应磁盘上的 `config/command_system/builtin/commandsystem/skyline/build.json`。仅按已核验的公开范围重新生成 `build.json`，包含 `manifest`、`common_build` 和 `client_build`。其余文件按分发清单逐个导出并保留包根相对路径。不会复制服务端分区、未引用文件或预览。重新分类为私有时撤下原受管副本，不覆盖用户另建的文件。

展示副本仅供查看。刷新时根据 `.commandsystem-files` 记录替换已生成文件、补全缺失文件并清理过期文件，保留玩家另外放入的文件。玩家修改磁盘副本不会改变选包页、包内文件、import、监听或烘焙。即使副本里存在同名文件，缺失的资源也不会从副本回退读取。`builtin:` 仍直接读模组原件。

## 页面决定何时选包

任意 HTML 页面都可以通过现有的 Lua 入口 `command.exec` 提交选包指令。页面可以点击即选，也可以先预览、再确认。已知包键的页面可以直接提交，无需先执行列表查询。

例如，选包页可以把预览和确认放在两个独立的按钮上。

```html
<template>
    <button text="查看详情" onclick="command.exec('control_pack detail resource:example:demo')"/>
    <button text="确认选择" onclick="command.exec('control_pack select resource:example:demo')"/>
</template>
```

H 键只负责开关页面，Screen 和 GuiVM 负责页面生命周期与输入分发。框架不会在打开页面、渲染、重载文件或收到清单更新时自动选包。是否显示结果、关闭页面或继续其他操作也由页面决定。

## 后端指令

控制包后端模块通过 [BackendMethod](../../../backend/BackendMethod.java) 和 [Command](../../../backend/Command.java) 注册指令，沿用 [BackendRegistry](../../../backend/BackendRegistry.java) 的统一回执。后端读取 [ControlPackCatalog](ControlPackCatalog.java) 并负责选包校验、持久化和同步。页面只提供包键，无需访问数据库、指定账号或传入界面键。

| 指令 | 成功回执中的 `data` | 监听 |
|---|---|---|
| `control_pack list` | `ready`、`entries` 和已确认的 `currentKey`。未选时省略 `currentKey`。每个条目包含 `key`、`source`、`selectable` 和 `manifest`，来源为 `RESOURCE` 或 `CUSTOM` | 支持 `DirtyMarkTransfer` |
| `control_pack detail <pack:string>` | `key`、同版本的 `manifest` 和逻辑预览根 `root`（如 `controlPackPreview:resource:example:demo/`）。回执不含预览文件正文或会话对象 | 每次请求回执一次，已展示文件由文件网监听 |
| `control_pack select <pack:string>` | `currentKey` 为服务端确认并同步到客户端的包键。带空格的键用双引号包裹 | 单次写入，每次提交只回执一次 |

服务端只发布当前连接允许查看的条目，未建号也能查看。空目录同步完成后 `ready` 为 true。列表和选包指令不携带文件正文。服务端在建号前和提交时均按真实连接复核账号绑定、目录版本、结构资格和选择权限，不接受客户端指定目标账号、AI 标识或资格。新玩家尚无账号时，仅在首次合法选择时由服务端创建并绑定账号。已有账号沿用 [selectControlPack](../../../database/data_base_server/ServerDatabaseRegistry.java)，选择随账号存档。

重复选择同一包也要复核资格，仍然有效时不重建文件根。拒绝或过期的请求不能创建账号，也不能覆盖已有选择。目录重载或存档恢复时，已选包缺失或失去资格会停用正式访问，保留服务端历史记录，客户端的 `currentKey` 为空，不自动切换到其他包。客户端不预先切换根，超时后以服务端最新绑定为准。切号和断连清空旧目录。权限撤销、换包或实际包根被替换时，旧文件请求、订阅和文件图失效，切回同名包也不能接收旧响应。

## 展示文件按需传输和烘焙

页面和文件网沿用 [DatabaseRegistry](../../../database/DatabaseRegistry.java) 的 `readFile`、`bakeFile` 和 `unwatchFile`。数据库通过 [ControlPackTransfer](../transfer/ControlPackTransfer.java) 复用现有连接、请求和订阅机制。

1. 正式绑定成功后，传输层用 `build(dirty)` 取得一致的公开版本表。后端在自己的 `build(Build, Cache)` 中选择键和读取方式。只有主动使用文件网时才展开 import，不扫描业务目录。单文件订阅仍用 `describe` 复核权限和版本。
2. 客户端按服务器或存档、调用者、包键、正式或预览范围及路径隔离缓存。源文件、依赖指纹及烘焙参数都匹配时，复用本地成品，跳过正文传输和烘焙。
3. 确需原文且本地没有有效副本时，按路径和版本调用 `read`。客户端核验长度、指纹和绑定后才交给本地文件网及烘焙器。同版并发请求共享一次传输。
4. 服务端文件变化时只通知受影响的订阅。客户端使旧版本失效并置脏原 `DirtyMarkTransfer`。调用方刷新并应用整组依赖后通过 `markCleanIfCurrent` 确认。末次退订取消远端监听。

## 开发检查

以下是现有检查入口。用例覆盖自定义入口文件名、同名键隔离、删改入口、私有分区过滤和导入变更。

使用 JDK 21 和 Gradle 8.8。执行 `gradle databaseBridgeCheck packSelectionCheck` 检查目录包、ZIP、资源包、父子注册、版本替换、模板优先级、双端资格、AI 授权、伪造选择和重载撤权。执行 `gradle check` 运行完整的非游戏检查。

运行 `gradle --no-configuration-cache -I src/test/gradle/drone-network-check.gradle runDroneNetworkCheck`，在本机独立服验证客户端注册声明、AI 专用包隐藏、授权隔离和完整包选用。加上 `-PdroneClients=2` 同时连接两个客户端。

运行 `gradle --no-configuration-cache -I src/test/gradle/database-client-check.gradle -PcontrolPackCheck=true runDatabaseClientCheck` 在隔离的开发客户端中验证按键、左右栏、选包和服务端账号。加上 `-PlegacyPackPage=true` 可验证保留旧示例页的安装流程。使用 `-PcustomPackCheck=true` 可在标题画面核对目录后放入两个完整自定义包和一个仅客户端包，验证清单、滚动、切换和禁用按钮不会建号。加上 `-PmirrorRestart=true` 可预置上次生成的旧副本，验证标题页前还原、清理和保留自建文件。资源包选包测试会改写隔离目录中的副本，验证页面、读取和枚举仍来自资源。报告位于 `build/database-client-check/<本轮编号>/result.txt`。
