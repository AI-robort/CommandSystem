# 控制包选择与按需加载

## 在游戏中使用

进入世界后按 H。左栏列出服务端发布的控制包。点击列表项，右栏显示该包的信息。左下方的“选择”按钮通过 HTML 的 `onclick` 调用 `control_pack select`，服务端确认后显示“已选择”。首次成功选择时创建账号，之后换包保留该账号。按 H 或 Esc 关闭页面。

当前自带“边境前哨”和“云端航线”。玩家使用的包需要根清单 `pack.json`、客户端主页面 `client/drone_selector/pages/main.html` 和服务端入口 `server/rules.lua`。按键表 `client/drone_selector/keybindings.json` 可省略。两个示例包的服务端入口只返回空表 `return {}`，扫描和选包都不会执行规则脚本。

默认页面读取 `name`、`author`、`version` 和 `description`。这些字段仅是页面约定，缺少名称时使用包键。自定义包的清单可放在 `config/command_system/custom/demo/pack.json`，目录变更后通过 `/reload` 或重启服务端重建索引。只有清单的包不具备使用资格。

```json
{
  "name": "示例控制包",
  "author": "示例作者",
  "version": "1.0",
  "description": "这个包只提供清单信息。"
}
```

默认入口 `CustomGuiSetting:main.html` 位于 `config/command_system/custom_gui_setting/main.html`，样式在同目录的 `packs.css`。安装时若识别出旧的文字演示页，保留原件，改用 `CustomGuiSetting:packs.html`。其他自定义入口继续使用现有页面。页面根节点的 `onload` 在首棵渲染树发布后订阅清单，普通重绘和排布不会重复订阅。

## 服务端负责发现和读取

每个逻辑服务端维护一份索引，单机由集成服务端负责。启动和数据包重载时只在下面两个根内发现包。客户端不生成或上传选包清单，加入服务器时无需预装同名控制包。

| 来源 | 服务端扫描根 | 根下的有效入口 | 选包键 |
|---|---|---|---|
| 资源控制包 | `data/<命名空间>/control_pack/packs/` | `demo/pack.json` | `resource:example:demo`，示例命名空间为 `example` |
| 自定义控制包 | `config/command_system/custom/` | `demo/pack.json` 或 `demo.zip` 内的清单 | `custom:demo` |

服务端通过直属包根的 `pack.json` 发现包，不递归发现子包。建索引时读取清单正文，并按注册项检查 `client/` 和 `server/` 中的文件条目。只核对路径和文件类型，不读业务文件正文、不执行 Lua、不遍历 `preview/`。文件内容是否合法由各模块实际加载时判断。资源按命名空间隔离，采用服务端当前生效的数据包优先级。`control_pack/shared/`、旧的 `controlpacks/`、客户端 `assets/` 和展示副本都在扫描范围之外。

Database 初始化 [CommandSystemFiles](../../../database/command_system/CommandSystemFiles.java) 时，由文件系统准备 `config/command_system/` 和胜出注册项的固定子目录，包括 `custom/`、`builtin/`、`shared/`、`common/`、`components/` 以及 `cache/local/`、`cache/client/`、`cache/server/`。客户端另建 `custom_gui_setting/`。进入世界前即可放入自定义包。再次初始化只补齐缺失目录，保留已有内容。账号和存档各自的缓存路径由实际绑定决定。

ZIP 直接读取，接受根清单或单层目录内的唯一清单。同名有效目录优先于 ZIP，确定包根后不混读。忽略越界路径、链接和非法归档，单个坏包不阻塞其他包。

## 注册项与使用资格

[RegisterFileMethod](../../../database/RegisterFileMethod.java) 复用 `side`，增加 `required`，默认为 `false`。服务端通过 [ServerControlPackCatalog](ServerControlPackCatalog.java) 判断资格。包作者无需在 `pack.json` 中重复声明所属端、必需文件或权限。

当前入口由 [ControlPackEntries](../../../../auto_register/control_pack/ControlPackEntries.java) 和 [KeyBindingsFile](../../../../auto_register/control_pack/input/KeyBindingsFile.java) 声明。增加必需文件时，在对应下属注册类中声明即可。

| 下属注册键 | `side` | `required` | 继承后的目录 | 文件模板 `@DataGetter.key()` | 包内路径 |
|---|---|---|---|---|---|
| `dronePage` | `CLIENT` | `true` | `drone_selector/` | `pages/main.html` | `client/drone_selector/pages/main.html` |
| `keybindings` | `CLIENT` | `false` | `drone_selector/` | `keybindings.json` | `client/drone_selector/keybindings.json` |
| `rules` | `SERVER` | `true` | 根内 | `rules.lua` | `server/rules.lua` |

控制包根通过 `parent = CommandSystemFiles.KEY` 注册。主页面和按键表挂到同一目录，独立声明是否必需。注册类按 `@Version` 选版，文件模板取自该端接收 `FileSource.Snapshot` 的 `@DataGetter` 方法。

```java
@Version("1.0.0")
@RegisterFileMethod(parent = ControlPack.KEY, key = "dronePage", side = Side.CLIENT, required = true)
public static final class DronePage extends ControlPackEntries {
    public static final class Layout implements FileRegistration {
        public RegistrationPath directory(RegistrationPath parent) {
            return new RegistrationPath(parent, "drone_selector");
        }
    }
    // 省略模板为 pages/main.html 的读取方法
}
```

- 只计算同一来源、同一包根、同一版本内的文件。对应端至少有一个合法文件命中注册项，并且该端所有必需项都满足，才算该端完整。没有必需项时也不能由空目录、无关文件、`pack.json` 或 `preview/` 补足。
- 每个注册键单独检查。一个注册项包含多个本端文件模板时，至少命中其中一个即可。需要两个文件同时存在时，将它们分成两个必需注册项。模板重叠时按数据库的实际分派结果归属，不能用同一个文件重复满足不同项。
- 子项的 `parent` 决定归属，[FileRegistration](../../../database/command_system/FileRegistration.java) 声明相对目录。上级可选时，下级仍可必需。只挂子项的目录节点保持可选。必需项若没有本端的文件处理模板，注册时报告错误，不能静默忽略。
- `COMMON` 按端分别选版和检查。例如共用类的 CLIENT 文件方法与 SERVER 文件方法各自匹配对应根。某一侧缺失只影响该侧。普通业务方法、跨端查询和其他文件根不参与。
- 独立服和集成服务端使用相同的声明。独立服从已安装模组的扫描元数据获取 CLIENT 文件模板和父路径，不运行客户端处理类。必需的客户端声明应随模组提供给服务端。自定义目录声明也须能在独立服安全解析，解析失败时拒绝发布不完整的注册规则。

| 客户端完整 | 服务端完整 | 玩家 | AI |
|---|---|---|---|
| 否 | 否 | 不可选 | 不可用 |
| 是 | 否 | 不可选 | 不可用 |
| 否 | 是 | 不可选 | 仅限明确获准的 AI |
| 是 | 是 | 仍须通过玩家权限检查 | 仅限明确获准的 AI |

`eligibility(packKey)` 提供两端文件命中情况、缺失的必需注册键和结构资格。`hasClient`、`hasServer` 表示该端有文件命中，缺项集合用于解释为什么数据仍不完整。例如仅有 `keybindings.json` 和 `rules.lua` 时，两端均有文件，但缺少 `dronePage`，玩家仍不可选。

`canSelectForPlayer(playerId, packKey)` 按真实连接判断玩家权限，首次建号前也能查询。`canUseForAi(aiKey, packKey)` 由服务端按可信 AI 标识单独授权。没有匹配授权时拒绝。AI 不通过玩家指令选包，也不占用玩家账号。

服务端宿主可为某个 AI 替换整组授权。以下示例在服务端线程执行，`worker` 来自宿主确认的身份。授权只保存在本次服务端运行的内存中。传入 `Set.of()` 撤销全部授权。每次使用前都要再检查当前资格，查询本身不会加载或执行 AI。

```java
var database = DatabaseNetwork.server(server);
database.setAiControlPacks("worker", Set.of("custom:demo"));
boolean allowed = database.controlPacks().canUseForAi("worker", "custom:demo");
```

## 从列表到详情

1. **浏览列表**时，服务端使用已发布的索引。只有清单正文进入 `manifest`，列表刷新、滚动和监听回执不再扫描业务目录或触发烘焙。
2. **查看详情**时，HTML 页面显式发出 `control_pack detail <pack>`。后端调用 [openPreview](ControlPackCatalog.java)，服务端复核当前玩家的可见性和预览权限后，只为这个包授权 `preview/`。仅服务端有数据的包默认对玩家隐藏，直接提交隐藏包的键也不能查看详情。
3. **正式选包**时，页面另行发出 `control_pack select <pack>`。可以跳过预览直接选包。所有获准展示但不符合玩家选择条件的条目均返回 `selectable = false`，默认页显示“不可选择”并禁用按钮。

## 清单按需取值

`pack.json` 是普通 JSON 对象，最小清单为 `{}`。解析结果按只读 [DataObject](../../../DataObject.java) 发布，字段和嵌套值均不允许外部提交变更。保留原始键名、对象层级、列表顺序、值类型及显式空值。解析器不预设业务字段，不填默认值，不将字符串自动当作文件路径。字段缺失或类型与页面预期不符时，由读取方决定如何处理。

服务端独立提供 `key`、`source` 和 `selectable`。只下发当前玩家的结果，服务端文件路径、缺项列表和 AI 授权信息留在服务端。清单中即使有同名字段也只存在于 `manifest` 内，不影响选包、权限或文件路径边界。**获准查看条目的玩家能读取整份清单**，私有配置应保存在 `server/` 中。

下面是一个页面自定义的清单。字段名和文件名都由这个页面约定。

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

目录包、ZIP 包和资源控制包沿用同一布局。按上面的三个注册示例，双端包的结构如下。`preview/` 和 `keybindings.json` 可省略。

```text
data/example/control_pack/
├── packs/
│   └── demo/
│       ├── pack.json
│       ├── preview/
│       │   ├── description.html
│       │   ├── theme.css
│       │   └── icon.png
│       ├── client/
│       │   └── drone_selector/
│       │       ├── pages/main.html
│       │       └── keybindings.json
│       └── server/
│           └── rules.lua
└── shared/
```

客户端的 `controlPack:drone_selector/pages/main.html` 读取服务端当前包的 `client/drone_selector/pages/main.html`。服务端本地业务的 `controlPack:rules.lua` 读取 `server/rules.lua`。调用方只提供各自根下的相对路径。文件缺失时不向另一端目录、其他包或本地磁盘回退。

预览和正式选包对应两个独立的授权范围。预览只允许目标包的 `preview/`，正式选包只下发当前包的 `client/` 文件。`server/` 下的文件名、内容和指纹均不下发。直接读取、目录枚举、间接 import 和缓存命中遵守相同的边界。

正式包页面可将依赖放在 `client/` 下并使用相对 import。跨来源引用由[文件网](../../file_web/README.md)统一检查，本端还须具备相应的文件或模组。预览页面的资源全部放在 `preview/`，只支持同一目录树内的相对引用。

## 预览的生命周期

打开详情无需已选包或已建号。服务端按实际连接复核目标包是否可见、是否允许预览，选择权限独立判断。没有预览目录也能读取清单。缺少某个文件时，仅该文件读取失败，不改写清单。越权、目标下架或请求过期时返回失败，不尝试其他包。

后端为页面持有 [ControlPackPreview](../preview/ControlPackPreview.java)。只有它的 `files()` 视图能使用本次预览键。示例包的详情页为 `controlPackPreview:resource:example:demo/description.html`。预览只允许静态 HTML、CSS 和图片，禁止 Lua、组件事件脚本和指令。外层选包页继续负责点击和确认。

切换详情、退出详情或关闭页面时，后端关闭原预览，取消其在途请求，释放文件网持有和监听。迟到的结果不能覆盖新页面。不同页面的预览互不覆盖。预览过期后，原有的键和缓存不能继续授予访问权限。

例如，账号已选 A，用户连续点击 B、C 的详情。即使 B 最后才返回，也只能展示 C。A 的 `currentKey`、文件根版本、缓存、订阅、LuaRef 和无人机页面均保持原状。

## 玩家能查看哪些文件

每次启动游戏，客户端在标题页出现前导出本机模组默认数据包中的控制包。进入世界后，服务端在启动和数据包重载时按当前生效的数据包刷新。单机的两次导出使用同一展示目录。多人客户端只导出本机模组自带的内容，不会下载整份服务端控制包。

例如资源文件 `data/commandsystem/control_pack/packs/skyline/pack.json` 对应磁盘上的 `config/command_system/builtin/commandsystem/skyline/pack.json`。只导出包根的 `pack.json` 和 `client/` 公开文件。不会导出 `server/`，也不会提前读取 `preview/`。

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

1. 读取单个文件直接用 `describe` 核对授权与版本，按需登记监听。仅目录枚举或预热需要 `files()`。
2. 客户端按服务器或存档、调用者、包键、正式或预览范围及路径隔离缓存。源文件、依赖指纹及烘焙参数都匹配时，复用本地成品，跳过正文传输和烘焙。
3. 确需原文且本地没有有效副本时，按路径和版本调用 `read`。客户端核验长度、指纹和绑定后才交给本地文件网及烘焙器。同版并发请求共享一次传输。
4. 服务端文件变化时只通知受影响的订阅。客户端使旧版本失效并置脏原 `DirtyMarkTransfer`。调用方刷新并应用整组依赖后通过 `markCleanIfCurrent` 确认。末次退订取消远端监听。

## 开发检查

使用 JDK 21 和 Gradle 8.8。执行 `gradle databaseBridgeCheck packSelectionCheck` 检查目录包、ZIP、资源包、父子注册、版本替换、模板优先级、双端资格、AI 授权、伪造选择和重载撤权。执行 `gradle check` 运行完整的非游戏检查。

运行 `gradle --no-configuration-cache -I src/test/gradle/drone-network-check.gradle runDroneNetworkCheck`，在本机独立服验证客户端注册声明、AI 专用包隐藏、授权隔离和完整包选用。加上 `-PdroneClients=2` 同时连接两个客户端。

运行 `gradle --no-configuration-cache -I src/test/gradle/database-client-check.gradle -PcontrolPackCheck=true runDatabaseClientCheck` 在隔离的开发客户端中验证按键、左右栏、选包和服务端账号。加上 `-PlegacyPackPage=true` 可验证保留旧示例页的安装流程。使用 `-PcustomPackCheck=true` 可在标题画面核对目录后放入两个完整自定义包和一个仅客户端包，验证清单、滚动、切换和禁用按钮不会建号。加上 `-PmirrorRestart=true` 可预置上次生成的旧副本，验证标题页前还原、清理和保留自建文件。资源包选包测试会改写隔离目录中的副本，验证页面、读取和枚举仍来自资源。报告位于 `build/database-client-check/<本轮编号>/result.txt`。
