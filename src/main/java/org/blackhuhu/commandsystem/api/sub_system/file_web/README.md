# 文件网路径与控制包

> 控制包按包根相对路径和 [Build 分区](../../database/command_system/build_config/README.md) 授权，目录名不决定可见性。

[FileWeb](FileWeb.java) 统一解析入口和引用。HTML 负责提取 import 声明和 Lua 别名，Lua 负责从脚本剥离 import 语句。文件网用声明原文作为 children 的查询键，用解析后的完整路径读取文件、复用节点并登记监听。

| 写法 | 起点 | 更新方式 |
|---|---|---|
| `./theme.css`、`../lib/math.lua` | 当前声明文件所在的目录，保留该文件的来源、命名空间及控制包绑定 | 跟随目标来源 |
| `CustomGuiSetting:main.html` | `config/command_system/custom_gui_setting/main.html` | 保存文件后自动通知，仅限客户端本地 |
| `shared:card.html` | `config/command_system/shared/card.html` | 保存文件后自动通知 |
| `common:theme.css` | `config/command_system/common/theme.css` | 保存文件后自动通知 |
| `components:button.html` | `config/command_system/components/button.html` | 保存文件后自动通知 |
| `controlPackPreview:resource:example:demo/description.html` | 本次详情授权的 `resource:example:demo` 包的 `preview/description.html` | 仅在预览打开期间监听已使用的文件 |
| `controlPack:ui/main.html` | 已选包根的 `ui/main.html`，由分区和导入关系决定哪一端可见 | 服务端监听文件和数据包重载，客户端按订阅失效并重新读取 |
| `resource:example:ui/main.html` | 客户端 `assets/example/ui/main.html` 或服务端 `data/example/ui/main.html` | 使用当前有效资源，服从覆盖优先级 |
| `builtin:example:ui/main.html` | 模组 ID 为 example 的原始文件，同样按端区分 assets 和 data | 不受资源包覆盖。修改原件后重新加载模组 |

普通入口使用[所属文件系统的注册键](../../database/README.md)作为前缀，区分大小写。相对 import 继承声明文件的来源和所在目录。例如 `CustomGuiSetting:pages/detail.html` 引用 `theme.css` 时，文件网向数据库请求 `CustomGuiSetting:pages/theme.css`。独立入口不能省略前缀，也不会自动补上项目目录名。

## Build 与 JSON 导入

[Build 入口](../../database/command_system/build_config/README.md) 按键返回入口路径与参数。后端可直接读取普通文件，或主动持有文件网根。只有走文件网的文件才根据内部 import 声明展开依赖。文件网的 JSON 节点用 [JsonFile](JsonFile.java) 保存只读正文和别名表。根目录的总配置由文件系统单独处理。

例如 `"import": { "main": "pages/main.html" }`。节点工厂交给文件网的是 `pages/main.html`，`children()` 仍使用这一原始引用作为键。模块从同一版快照用 `main` 找到子节点。普通字符串、层参数及清单字段不会触发文件读取。不同模块可复用同一文件节点，沿用原始入口的权限和各自独立的订阅。共享依赖及循环只按实际节点展开一次。

## 详情预览

`control_pack list` 只将 `build.json` 的 `manifest` 对象作为 [DataObject](../../DataObject.java)，由页面按需读取 `manifest` 中的字段。任何字段都不会自动产生文件依赖。页面请求 `control_pack detail <pack>` 成功后，通过 [ControlPackPreview](../control_pack/preview/ControlPackPreview.java) 的 `fileKey(relativePath)` 解析自行选定的相对路径，再用 `files()` 取得受限的文件网视图。未选包时也能独立打开详情。

预览键的第一个斜杠之前是前缀和完整包键。例如 `controlPackPreview:custom:demo/description.html` 只在本次已授权的 `custom:demo` 预览中有效。相对引用 `theme.css` 解析为 `controlPackPreview:custom:demo/theme.css`。目录回退不得越过该包的 `preview/` 根。

预览仅支持静态 HTML、CSS 和图片。每一级依赖及热更新都拒绝显式来源切换、其他包、Lua 脚本、事件代码和指令。普通文件网不能通过 import 打开详情。预览和正式包分别持有文件图、缓存及监听，预览关闭不影响 `controlPack:`。

## 安装和选择控制包

[控制包选择与按需加载](../control_pack/selection/README.md) 说明了服务端的发现和授权流程。页面自行决定何时执行 `control_pack select <pack>`，由后端通过已绑定账号的 `selectControlPack(key)` 切换根。客户端不扫描磁盘或资源包寻找同名控制包。

| 选包键 | 客户端请求 `controlPack:ui/main.html` 时由服务端读取的位置 |
|---|---|
| `custom:demo` | `config/command_system/custom/demo/ui/main.html` 或对应 ZIP 包根内的 `ui/main.html` |
| `resource:example:demo` | 当前数据包栈的 `data/example/control_pack/packs/demo/ui/main.html` |

选包键和文件键用途不同。`resource:example:demo` 作为选包参数时指定服务端资源控制包。选中后文件网始终使用 `controlPack:` 路径。目录查询和选包不下载整包。正式绑定就绪后，客户端后端自行选择要读的入口，只有需要解析依赖时才调用文件网。客户端数据库通过 [ControlPackTransfer](../control_pack/transfer/ControlPackTransfer.java) 核对权限和版本，仅在需要时下载公开文件原文，使用客户端缓存和烘焙器。两端都相对于包根解析，分别只能读取本端和公共文件图。

## 文件网的引用规则

**只有 import 需要判断两个文件之间能否引用。** 宿主可以直接打开 `CustomGuiSetting:main.html`。控制包页面写下 `<import path="CustomGuiSetting:main.html"/>` 时，文件网会拒绝这条引用。入口本身能直接读取，也不会让它的依赖免于检查。

文件网把每条 import 解析为完整文件键，按本次入口、声明引用的文件和目标文件判断能否引用。只有允许的引用才能继续读取或复用目标节点。直接读取过目标文件、注册新来源或命中缓存都不会扩大引用范围。首次加载和热更新遵循相同规则。

- 相对引用从声明文件的目录出发，不能越过包根。[Build 分区协议](../../database/command_system/build_config/README.md#visibility)规定客户端、服务端和公共入口的可见范围。客户端直接或间接引用服务端私有文件都要拒绝。换包或撤权后，引用过旧包的文件图失效，持有者需要重新取得入口。
- `resource:` 和 `builtin:` 不能用于导入 `control_pack/packs/` 或旧的私有包目录。控制包不能通过 import 直接访问本机的 `custom/`、`builtin/`、`controlpacks/` 和 `cache/`。目录本身不会产生读取前缀。
- 文件网只允许正式控制包引用 `shared:`、`common:` 和 `components:` 三个本地磁盘来源。引用模组资源时只允许 `control_pack/shared/`（兼容 `controlpacks/shared/`）。服务端不代读这些独立来源。
- 每一跳都检查权限。即使 `shared:card.html` 已被本地页面使用，控制包也不能借它导入 `CustomGuiSetting:main.html`。相对路径不能退到项目根。
- 普通资源文件不能借 import 访问私有配置。文件网拒绝绝对磁盘路径、越界回退、未知来源切换和归档跳转。相对 import 从声明文件所在目录解析，失败时不会改从项目根查找。
- 固定文件可避免普通资源包覆盖，但安装到玩家机器上的模组仍然可以被解包查看。脚本会执行代码，只引用可信来源。需要防止资源包替换时，使用 `builtin:` 并让依赖也保持固定来源。

## 使用示例

若控制包要独立发布，把页面和依赖都放在包内，用相对路径导入。例如 `ui/main.html` 的 `<import path="theme.css"/>` 会读取该包的 `ui/theme.css`。同目录的服务端规则文件不会因此下发。

下面的页面显式依赖文件网允许引用的共享文件。标题模板随模组发布，页面初始数据中设置 `title` 字段即可显示标题。另两个文件由使用者放入客户端本地共享目录。

```html
<import path="builtin:commandsystem:controlpacks/shared/title.html" as="heading"/>
<import path="shared:theme.css"/>
<lua>
  import "shared:lib/math.lua" as helper
  function calculate(x) return helper.calc(x) end
</lua>
<template>
  <heading style="height: 20px"/>
</template>
```

标题模板里的 `title.css` 继承标题模板自己的来源。将标题的前缀换为 `resource:` 后，客户端可以通过资源包覆盖模板及样式并用 F3 + T 重新加载。服务端的数据包通过 /reload 重载。

直接调用 `database.readFile("resource:neoforge:textures/white.png", dirty)` 可取得原始字节。文件网对 resource 与 builtin 优先使用已注册的后缀工厂，没有工厂的资源按 `byte[]` 叶节点处理。HTML 与 Lua 的 import 仍遵守各自语法允许的文件类型。
