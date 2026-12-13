# 文件网路径与控制包

[FileWeb](FileWeb.java) 统一解析入口和引用。HTML 负责提取 import 声明和 Lua 别名，Lua 负责从脚本剥离 import 语句。文件网用声明原文作为 children 的查询键，用解析后的完整路径读取文件、复用节点并登记监听。

| 写法 | 起点 | 更新方式 |
|---|---|---|
| `./theme.css`、`../lib/math.lua` | 当前声明文件所在的目录，保留该文件的来源、命名空间及控制包绑定 | 跟随目标来源 |
| `command_system:shared/card.html` | `config/command_system/shared/card.html` | 保存文件后自动通知 |
| `controlPack:ui/main.html` | 当前账号已选控制包的根目录 | 磁盘包监听文件，资源包跟随资源重载，固定包读取原件 |
| `resource:example:ui/main.html` | 客户端 `assets/example/ui/main.html` 或服务端 `data/example/ui/main.html` | 使用当前有效资源，服从覆盖优先级 |
| `builtin:example:ui/main.html` | 模组 ID 为 example 的原始文件，同样按端区分 assets 和 data | 不受资源包覆盖。修改原件后重新加载模组 |

## 安装和选择控制包

服务端通过已绑定账号的 `selectControlPack(key)` 选包。以下三种来源使用相同的包内路径 `controlPack:ui/main.html`。

| 选包键 | 客户端的入口位置 |
|---|---|
| `demo` | `config/command_system/controlpacks/demo/ui/main.html` |
| `resource:example:demo` | 当前资源包栈的 `assets/example/controlpacks/demo/ui/main.html` |
| `builtin:example:demo` | example 模组自身的 `assets/example/controlpacks/demo/ui/main.html` |

资源命名空间和路径按 Minecraft 小写资源标识书写。包名为单段，资源包中的 `shared` 保留作公共目录。服务端从相同命名空间的 data 子树读取，不会自动把客户端文件传给服务端。选包仅切换根，文件是否存在由实际读取确认。

- 只有 `controlPack:` 可以访问选中包的私有目录。直接使用 `resource:` 或 `builtin:` 指向 `controlpacks/其他包名/` 会被拒绝。换包时，引用过旧包的文件图也会失效，持有者需要重新取得入口。
- 控制包可以引用 `command_system:shared/`、`command_system:common/`、`command_system:components/` 下的共享文件。资源文件可放在 `assets/<模组ID>/controlpacks/shared/` 或对应的服务端 data 目录。公共文件的间接引用也受约束，私有设置请放在公共目录之外。
- 普通资源文件不能借 import 访问私有配置。文件网拒绝绝对磁盘路径、越界回退、未知来源切换和归档跳转。路径校验之后，数据库仍按当前绑定校验文件权限。
- 固定文件可避免普通资源包覆盖，但安装到玩家机器上的模组仍然可以被解包查看。脚本会执行代码，只引用可信来源。需要防止资源包替换时，使用 `builtin:` 并让依赖也保持固定来源。

## 使用示例

下面的控制包页面导入了一个随模组发布的标题模板。页面初始数据中设置 `title` 字段即可显示标题。示例中的另两个文件由使用者放入本地共享目录。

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
