# Build 入口与后端构建

[ProjectBuild](../../../../auto_register/command_system/ProjectBuild.java) 和 [ControlPackBuild](../../../../auto_register/control_pack/ControlPackBuild.java) 已能在初始化时把两处原始配置载入只读 [DataObject](../../../DataObject.java)。[BuildRuntime](../../../../subsystem/backend/build_config/BuildRuntime.java) 按逻辑端和来源创建构建会话。[GuiBuild](../../../../auto_register/html/GuiBuild.java) 从中读取 GUI 入口。[Lua 后端](../../../../subsystem/backend/lua/LuaModuleImpl.java) 读取本端 `lua/main`，只准备脚本及依赖，不自动执行脚本。

## 谁做什么

| 参与方 | 职责 |
|---|---|
| 已有文件系统 | 保持原有的项目根、当前包绑定和原始配置加载。项目和每个包各有一份 `build.json` |
| [Build](Build.java) | 只提供当前逻辑端、本次来源可见的入口声明。查键只读内存，结果包含路径与参数 |
| [BuildModule](../../../backend/BuildModule.java) | 后端模块自行选择键，使用已有授权读取能力取得所需文件，按业务需要决定是否构建文件网 |
| [Cache](../../cache/Cache.java) | 复用后端提供的来源及烘焙器，按版本合并读取与计算。普通文件与网状文件都可使用 |
| [RenderCache](../../cache/RenderCache.java) | 为需要渲染的成品提供候选、版本确认、放弃与释放。GuiVM 管理渲染层，层消费成品 |

## 后端主动查询

已通过 `@BackendMethod` 登记的模块按需实现 `BuildModule`。宿主在现有模块初始化完成、相应来源可用后调用 `CompletionStage<Void> build(Build build, Cache cache)`。这个回调与已有的指令共用模块实例。后端可以一次查多个模块键，也可以直接跳过当前来源。它的注册名不决定可读取哪个键。

```java
Optional<DataObject> pages = build.read("gui");
Optional<BuildEntry> page = build.read("gui", "drone");
Optional<BuildEntry> icon = build.read("texture", "icons");
```

- `read(moduleKey)` 返回本端可见的同模块入口表。按字面键名读取，点号不拆段。表中每个值都规范为只读的 `{path, params}` 对象。遍历时使用 `DataObject.values()`。
- `read(moduleKey, entryKey)` 直接返回 [BuildEntry](BuildEntry.java)。`path()` 是已确定来源的完整文件键，`params()` 是该入口自己的读取参数。两种读法看到相同版本和相同范围。
- 不提供传入逻辑端、账号、包键或原始分区名的重载。查询不存在的项、只在对端存在的项或尝试把 `server_build` 等顶层保留字段作为模块键时统一得到 `Optional.empty()`。不会返回对端字段、空壳条目或关于私有路径的错误。
- 入口键保留大小写。空白、路径、冒号和单独的点段属于无效键。失效视图拒绝继续读取。文件键本身不授予读取权限，实际访问仍需复核原绑定。

## 一份配置与两种写法

入口值可以直接写路径，或使用 `{"path":"…","params":{…}}`。省略 `params` 表示空对象。参数由后端自行解释。参数内同名的 `side`、`path` 或 `import` 等业务字段不会覆盖宿主身份、改写入口或产生文件依赖。读取参数不等于打开界面时的业务初值。

本地 `config/command_system/build.json` 使用已登记的完整文件键。项目和已选包的同名键彼此独立。

```json
{
  "client_build": {
    "gui": {
      "selector": "CustomGuiSetting:gui.json",
      "test": {
        "path": "CustomGuiSetting:demo/inventory.json",
        "params": { "theme": "compact" }
      }
    }
  },
  "server_build": {
    "lua": { "main": "shared:scripts/project.lua" }
  }
}
```

目录包、ZIP 和资源包都以同一个包根解析相对路径。`technology`、`texture` 和 `settings` 已有分发声明，具体科技树、图片解码与设置业务留给各自的后端。

```json
{
  "manifest": { "name": "示例控制包" },
  "common_build": {
    "technology": { "main": "technology/tree.json" }
  },
  "client_build": {
    "gui": { "drone": "technology/panel.json" },
    "texture": {
      "icons": {
        "path": "technology/icons.png",
        "params": { "tileSize": 16, "filter": "nearest" }
      }
    }
  },
  "server_build": {
    "lua": { "main": "technology/rules.lua" },
    "settings": { "main": "technology/settings.json" }
  }
}
```

| 后端查询 | 客户端 | 服务端 |
|---|---|---|
| `read("gui", "drone")` | `controlPack:technology/panel.json`，参数为空 | 空 |
| `read("texture", "icons")` | `controlPack:technology/icons.png`，参数含 `tileSize` 和 `filter` | 空 |
| `read("settings", "main")` | 空 | `controlPack:technology/settings.json`，参数为空 |
| `read("lua", "main")` | 空 | `controlPack:technology/rules.lua`，参数为空 |
| `read("technology", "main")` | `controlPack:technology/tree.json` | 同一文件键，各自处理 |
| `read("server_build")` | 空 | 空 |

## 分端与作用域

- 宿主在构建前绑定逻辑端、项目或当前包、账号代次与配置版本。`Build.Scope` 只描述来源。单机游戏的客户端和集成服各自使用自己的视图，不能通过物理进程类型或当前线程推断。
- 每个视图只合并 `common_build` 和本端分区，保留声明顺序。任意分区都可省略。两个专属分区可以分别使用相同的模块键和入口键。公共和本端重复声明同一项时拒绝发布。仅有对端条目的模块在本端不可见。
- 注册桥按逻辑端和键选版。[RegisterBuild](RegisterBuild.java) 仅描述入口范围和选包条件。`COMMON` 在两端独立选版，公共入口需满足两端的声明。注册名与后端选择哪些键读取是两件事。未登记项不能扩大分发范围或补足资格。
- `manifest` 由清单和预览业务使用，不经 `Build.read` 公开总表。包内路径不拼接端目录。禁止绝对路径、指定其他来源、目录越界、链接、归档跳转、配置原件或预览根。缺项不回退到其他包、另一端或项目配置。选包与授权见[选包协议](../../../sub_system/control_pack/selection/README.md)。

<a id="visibility"></a>

## 直接读文件与使用文件网

1. **普通配置。** 设置后端主动查 `settings/main`，用已有获准来源读取 JSON。即使正文中恰有 `import` 字段，也只按本模块的数据处理。
2. **单个资源。** 纹理后端查 `texture/icons`，按读取参数解码图片。可调用 `cache.bake(source, baker)` 取得静态成品，全程无需文件网节点。
3. **网状依赖。** GUI 后端查 `gui/drone`，拿到入口描述后自行调用 [FileWeb](../../../sub_system/file_web/FileWeb.java) 的 `retainRoot`。让文件网通过已有来源读取入口及其依赖，无需先把主文件再读一遍。相对引用从声明文件所在目录出发。后台刷新用 `read`，结束时按原标记配对 `releaseRoot`。Lua 等后端可按需采用同一路径。

后端决定本次是否构图。服务端另行核对**最多允许分发哪些文件**，客户端不能通过选择构图扩大权限。

- 默认每项只核准入口自身。确有依赖的声明通过 `@RegisterBuild(imports = true)` 允许分发方核验文件内部的 import。此声明不会让 Build、数据库或 Cache 自动构图。公共入口只有双端均允许才可展开。仅凭 JSON 后缀或参数中的路径字符串不能推断依赖。
- 标记为可导入的格式沿用 [ImportReader](../../../sub_system/file_web/WebNodeFactory.java) 和同一套导入语法。服务端进行分发核验时不实例化客户端渲染工厂、页面或脚本。无法验证的引用不能扩大公开清单。
- 同一入口展开出的包内依赖继承入口的端。公共入口及其获准依赖可供两端使用，公共图不能包含显式专属入口。非公共文件跨端引用时拒绝发布。逐跳检查原始来源和授权，不能经外部共享文件、缓存或目录名绕行。
- 列包时只核对清单和入口条目。正式选包时生成[公开版本表](../../../sub_system/control_pack/transfer/ControlPackTransfer.java)，只发送公共、客户端入口及其公开参数和获准文件版本。未选包、未知项、服务端私有字段和私有指纹不下发。实际读取、订阅、缓存复用和展示副本均使用同一份授权范围。

## 渲染缓存与更新

后端提交自己的来源和烘焙器，缓存的输入版本须覆盖真实文件身份、参与计算的参数和实际依赖。改变图片采样参数应重新生成对应成品，不能污染同一文件的其他参数组合。普通设置文件不需要进入渲染缓存。

- GUI 后端准备只读 `GuiConfig` 和已编译的资源。`RenderCache.Provider.open` 绑定已准备的逻辑入口。`read()` 异步取得候选，帧间发布前调用 `markCleanIfCurrent`，失败调用 `discard`。关闭只归还本次视图的持有。详见 [GuiVM 装配](../../../gui_vm/config/README.md)。
- 后端实际查询过的键发生变化时，重新安排相关后端的构建。读整组时还关注本组合法入口的增删，空查询要能在该键首次可用时恢复。对端专属变化不能通过通知泄露给本端。后台版本过期、撤权或换包时停止旧交付。失败只保留仍获授权的旧画面。
- 数据库现有 `readFile`、数据句柄、授权、`Cache.read`、`Cache.bake` 和自动烘焙入口保持原契约。缓存进度继续统计真正执行的烘焙任务。构建不新建 Lua 核心，不改变每个逻辑端多个工作线程执行调用帧的规则。

## 更新与兼容

新客户端在缺少项目配置时安装默认 `selector`。已有配置（包括空对象）不会被覆盖，需要保留选包页时可把上面示例的 `client_build.gui.selector` 合入自己的文件。旧自定义包需把清单放进 `manifest`，把页面与按键按 [GUI 配置](../../../gui_vm/config/README.md) 组织。不要求移动现有文件，只要入口和引用能从本包根解析即可。

修改项目配置或已发现的自定义包配置时，宿主后台校验新表。入口变化按查询记录重新构建，配置出错时保留原来仍获授权的内容。包清单、选包资格变动或数据包重载会更新目录和授权。新增包使用启动扫描或游戏内数据包重载。

## 回归检查

- 后端注册名与读取键不同，同一模块只取自己需要的两个键，业务构建不触发第三个未使用文件的读取。
- 对端键、缺失键和分区名的查询结果一致。单机、独立服与客户端分别核对原始键、公共项、参数隔离和绑定失效。
- 普通 JSON、图片只读一次且不创建文件网节点。GUI 主文件和多级导入热改能更新，跨端私有依赖不能交付。
- 界面换源时旧画面保持到候选准备完成。只改读取参数可以重烘，只改宿主初值不污染共享缓存。
