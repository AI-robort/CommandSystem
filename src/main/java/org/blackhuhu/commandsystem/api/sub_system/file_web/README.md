# 文件网路径与控制包

[FileWeb](FileWeb.java) 统一解析入口和引用。HTML 负责提取 import 声明和 Lua 别名，Lua 负责从脚本剥离 import 语句。文件网用声明原文作为 children 的查询键，用解析后的完整路径读取文件、复用节点并登记监听。

| 写法 | 起点 | 更新方式 |
|---|---|---|
| `./theme.css`、`../lib/math.lua` | 当前声明文件所在的目录，保留该文件的来源、命名空间及控制包绑定 | 跟随目标来源 |
| `command_system:shared/card.html` | `config/command_system/shared/card.html` | 保存文件后自动通知 |
| `controlPackPreview:resource:example:demo/description.html` | 本次详情授权的 `resource:example:demo` 包的 `preview/description.html` | 仅在预览打开期间监听已使用的文件 |
| `controlPack:ui/main.html` | 服务端当前选包中的 `client/ui/main.html`（客户端展示）或 `server/ui/main.html`（服务端业务） | 服务端监听文件和数据包重载，客户端按订阅失效并重新读取 |
| `resource:example:ui/main.html` | 客户端 `assets/example/ui/main.html` 或服务端 `data/example/ui/main.html` | 使用当前有效资源，服从覆盖优先级 |
| `builtin:example:ui/main.html` | 模组 ID 为 example 的原始文件，同样按端区分 assets 和 data | 不受资源包覆盖。修改原件后重新加载模组 |

## 详情预览

`control_pack list` 只将 `pack.json` 解析为 [DataObject](../../DataObject.java)，由页面按需读取 `manifest` 中的字段。任何字段都不会自动产生文件依赖。页面请求 `control_pack detail <pack>` 成功后，通过 [ControlPackPreview](../control_pack/preview/ControlPackPreview.java) 的 `fileKey(relativePath)` 解析自行选定的相对路径，再用 `files()` 取得受限的文件网视图。未选包时也能独立打开详情。

预览键的第一个斜杠之前是前缀和完整包键。例如 `controlPackPreview:custom:demo/description.html` 只在本次已授权的 `custom:demo` 预览中有效。相对引用 `theme.css` 解析为 `controlPackPreview:custom:demo/theme.css`。目录回退不得越过该包的 `preview/` 根。

预览仅支持静态 HTML、CSS 和图片。每一级依赖及热更新都拒绝显式来源切换、其他包、Lua 脚本、事件代码和指令。普通文件网不能通过 import 打开详情。预览和正式包分别持有文件图、缓存及监听，预览关闭不影响 `controlPack:`。

## 安装和选择控制包

[控制包选择与按需加载](../control_pack/selection/README.md) 说明了服务端的发现和授权流程。页面自行决定何时执行 `control_pack select <pack>`，由后端通过已绑定账号的 `selectControlPack(key)` 切换根。客户端不扫描磁盘或资源包寻找同名控制包。

| 选包键 | 客户端请求 `controlPack:ui/main.html` 时由服务端读取的位置 |
|---|---|
| `custom:demo` | `config/command_system/custom/demo/client/ui/main.html` 或对应 ZIP 包根内的 `client/ui/main.html` |
| `resource:example:demo` | 当前数据包栈的 `data/example/control_pack/packs/demo/client/ui/main.html` |

选包键和文件键用途不同。`resource:example:demo` 作为选包参数时指定服务端资源控制包。选中后文件网始终使用 `controlPack:` 路径。目录查询和选包不下载整包。客户端数据库通过 [ControlPackTransfer](../control_pack/transfer/ControlPackTransfer.java) 核对权限和版本，仅在需要时下载公开文件原文，使用客户端缓存和烘焙器。服务端本地业务的同名路径只在该包的 `server/` 内解析。

- 客户端相对引用始终留在选中包的 `client/` 内。请求 `controlPack:server/rules.lua`、越过根的 `../` 和通过公共文件绕行的间接引用都要拒绝。换包或撤权后，引用过旧包的文件图失效，持有者需要重新取得入口。
- `resource:` 和 `builtin:` 不能直接访问 `control_pack/packs/` 或旧的私有包目录。`command_system:` 不可读写或枚举磁盘上的 `custom/`、`builtin/`、`controlpacks/` 和 `cache/`。展示副本从不参与解析。
- 显式跨来源引用仍由本端数据库解析。正式控制包只能按本端授权引用 `command_system:shared/`、`command_system:common/`、`command_system:components/` 和资源的 `control_pack/shared/`（兼容 `controlpacks/shared/`）。服务端不代读这些独立来源，远端脚本不会因导入本地组件而获得更多权限。
- 普通资源文件不能借 import 访问私有配置。文件网拒绝绝对磁盘路径、越界回退、未知来源切换和归档跳转。路径校验之后，数据库仍按当前绑定校验文件权限。
- 固定文件可避免普通资源包覆盖，但安装到玩家机器上的模组仍然可以被解包查看。脚本会执行代码，只引用可信来源。需要防止资源包替换时，使用 `builtin:` 并让依赖也保持固定来源。

## 使用示例

若控制包要独立发布，把页面和依赖都放入服务端包的 `client/`，用相对路径导入。例如 `client/ui/main.html` 的 `<import path="theme.css"/>` 会读取该包的 `client/ui/theme.css`。

下面的页面显式依赖客户端已授权的共享文件。标题模板随模组发布，页面初始数据中设置 `title` 字段即可显示标题。另两个文件由使用者放入客户端本地共享目录。

```html
<import path="builtin:commandsystem:controlpacks/shared/title.html" as="heading"/>
<import path="command_system:shared/theme.css"/>
<lua>
  import "command_system:shared/lib/math.lua" as helper
  function calculate(x) return helper.calc(x) end
</lua>
<template>
  <heading style="height: 20px"/>
</template>
```

标题模板里的 `title.css` 继承标题模板自己的来源。将标题的前缀换为 `resource:` 后，客户端可以通过资源包覆盖模板及样式并用 F3 + T 重新加载。服务端的数据包通过 /reload 重载。

直接调用 `database.readFile("resource:neoforge:textures/white.png", dirty)` 可取得原始字节。文件网对 resource 与 builtin 优先使用已注册的后缀工厂，没有工厂的资源按 `byte[]` 叶节点处理。HTML 与 Lua 的 import 仍遵守各自语法允许的文件类型。
