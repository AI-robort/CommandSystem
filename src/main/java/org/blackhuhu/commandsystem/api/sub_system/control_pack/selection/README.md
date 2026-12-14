# 控制包选择与按需加载

## 在游戏中使用

进入世界后按 H。左栏列出服务端发布的控制包。点击列表项，右栏显示该包的信息。左下方的“选择”按钮通过 HTML 的 `onclick` 调用 `control_pack select`，服务端确认后显示“已选择”。首次成功选择时创建账号，之后换包保留该账号。按 H 或 Esc 关闭页面。

首版自带“边境前哨”和“云端航线”。每个包只有一个 `pack.json`，可用于验证浏览、选包和存档。默认页面读取 `name`、`author`、`version` 和 `description`。这些字段仅是默认页面的约定，缺少名称时页面使用包键。创建自定义包时，可以在服务端写入 `config/command_system/custom/demo/pack.json`，然后执行 `/reload` 或重启服务端。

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

扫描只识别直属包根的 `pack.json`，不递归发现子包。扫描时不执行 Lua，也不要求包已经提供无人机页面。资源按命名空间隔离，采用服务端当前生效的数据包优先级。`control_pack/shared/`、旧的 `controlpacks/`、客户端 `assets/` 和展示副本都在扫描范围之外。

Database 初始化时准备 `config/command_system/` 和胜出注册项的固定子目录，包括 `custom/`、`builtin/`、`shared/`、`common/`、`components/` 以及 `cache/local/`、`cache/client/`、`cache/server/`。客户端另建 `custom_gui_setting/`。进入世界前即可放入自定义包。再次初始化只补齐缺失目录，保留已有内容。账号和存档各自的缓存路径由实际绑定决定。

ZIP 直接读取，接受根清单或单层目录内的唯一清单。同名有效目录优先于 ZIP，确定包根后不混读。忽略越界路径、链接和非法归档，单个坏包不阻塞其他包。

## 从列表到详情

1. **浏览列表**时，服务端只读包根的 `pack.json`，将解析结果放在条目的 `manifest` 中。列表刷新、滚动和监听回执均不探测预览目录、读取图片或触发烘焙。
2. **查看详情**时，HTML 页面显式发出 `control_pack detail <pack>`。后端调用 [openPreview](ControlPackCatalog.java)，服务端只为这个包授权 `preview/`。由页面决定使用哪些字段和文件，客户端只加载指定文件及其实际依赖。
3. **正式选包**时，页面另行发出 `control_pack select <pack>`。可以跳过预览直接选包，查看详情不会代替确认。

## 清单按需取值

`pack.json` 是普通 JSON 对象，最小清单为 `{}`。解析结果是不可变的 [DataObject](../../../DataObject.java)。保留原始键名、对象层级、列表顺序、值类型及显式空值。解析器不预设业务字段，不填默认值，不将字符串自动当作文件路径。字段缺失或类型与页面预期不符时，由读取方决定如何处理。

服务端独立提供 `key`、`source` 和 `selectable`。清单中即使有同名字段也只存在于 `manifest` 内，不影响选包、权限或文件路径边界。**获准查看条目的玩家能读取整份清单**，私有配置应保存在 `server/` 中。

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

目录包、ZIP 包和资源控制包沿用同一布局。以下为带可选文件的扩展示例，首版示例包只需要清单。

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
│       │   └── drone_selector/pages/main.html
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

服务端只发布当前连接允许查看的条目，未建号也能查看。空目录同步完成后 `ready` 为 true。列表和选包指令不携带文件正文。服务端按真实连接复核玩家、账号绑定、当前目录和选择权限，不接受客户端指定目标账号。新玩家尚无账号时，仅在首次合法选择时由服务端创建并绑定账号。已有账号沿用 [selectControlPack](../../../database/data_base_server/ServerDatabaseRegistry.java)，选择随账号存档。

重复选择同一包不重建文件根。拒绝、过期或缺包时不切换到其他包。客户端不预先切换根，超时后以服务端最新绑定为准。切号和断连清空旧目录。权限撤销、换包或实际包根被替换时，旧文件请求、订阅和文件图失效，切回同名包也不能接收旧响应。

## 展示文件按需传输和烘焙

页面和文件网沿用 [DatabaseRegistry](../../../database/DatabaseRegistry.java) 的 `readFile`、`bakeFile` 和 `unwatchFile`。数据库通过 [ControlPackTransfer](../transfer/ControlPackTransfer.java) 复用现有连接、请求和订阅机制。

1. 读取单个文件直接用 `describe` 核对授权与版本，按需登记监听。仅目录枚举或预热需要 `files()`。
2. 客户端按服务器或存档、调用者、包键、正式或预览范围及路径隔离缓存。源文件、依赖指纹及烘焙参数都匹配时，复用本地成品，跳过正文传输和烘焙。
3. 确需原文且本地没有有效副本时，按路径和版本调用 `read`。客户端核验长度、指纹和绑定后才交给本地文件网及烘焙器。同版并发请求共享一次传输。
4. 服务端文件变化时只通知受影响的订阅。客户端使旧版本失效并置脏原 `DirtyMarkTransfer`。调用方刷新并应用整组依赖后通过 `markCleanIfCurrent` 确认。末次退订取消远端监听。

## 开发检查

使用项目的 JDK 21 和 Gradle 8.8。运行 `gradlew.bat cacheCheck packSelectionCheck` 验证父目录缺失、重复初始化、ZIP、权限、传输和监听。

运行 `gradlew.bat --no-configuration-cache -I src/test/gradle/database-client-check.gradle -PcontrolPackCheck=true runDatabaseClientCheck` 在隔离的开发客户端中验证按键、左右栏、选包和服务端账号。加上 `-PlegacyPackPage=true` 可验证保留旧示例页的安装流程。使用 `-PcustomPackCheck=true` 可在标题画面核对目录后放入三个自定义包，验证五个包的清单、滚动和切换。加上 `-PmirrorRestart=true` 可预置上次生成的旧副本，验证标题页前还原、清理和保留自建文件。资源包选包测试会改写隔离目录中的副本，验证页面、读取和枚举仍来自资源。报告位于 `build/database-client-check/<本轮编号>/result.txt`。
